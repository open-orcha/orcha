"""GH #421: background commands a worker starts by itself, waiting exits, outcome options.

Covers the approved plan steps:
1/2. At worker exit, a background command left in the worker's process group is found,
     stopped, labelled in run history and reported with ONE waking task note.
3.   Headless Claude workers cannot use Bash run_in_background (Codex: guidance text).
4.   An exit after `orcha job yield` is labelled "waiting for command", not a kill.
5.   A saved-result wake names the outcome type and its options.
"""

import argparse
import json
import os
import signal
import subprocess
import sys
import time
import uuid

import pytest

from orcha_cli import __main__ as cli
from orcha_cli import notifier_background_survivors as bg
from orcha_cli import notifier_reaper_completion as comp
from orcha_cli.job_guidance import startup_guidance
from orcha_cli.job_outcome_options import completion_guidance
from orcha_cli.notifier_wake_prompts import build_wake_prompt


@pytest.fixture(autouse=True)
def _fresh_wake_window():
    bg._last_wake.clear()
    bg._outbox.clear()
    yield
    bg._last_wake.clear()
    bg._outbox.clear()


def _alive(pid):
    try:
        os.kill(pid, 0)
    except ProcessLookupError:
        return False
    # a zombie child of this test still answers kill(0); ask ps
    out = subprocess.run(["ps", "-o", "stat=", "-p", str(pid)], capture_output=True, text=True).stdout
    return bool(out.strip()) and not out.strip().startswith("Z")


def _worker_that_backgrounds(seconds=30, worker=None):
    """A fake worker: own session (like a real one), starts `sleep` with `&`, is scanned once
    while it lives (like a reaper tick), then exits. ``worker`` gets the tracked ownership."""
    proc = subprocess.Popen(
        ["/bin/sh", "-c", f"sleep {seconds} >/dev/null 2>&1 & echo $!; read x; exit 0"],
        stdin=subprocess.PIPE, stdout=subprocess.PIPE, text=True, start_new_session=True,
    )
    child = int(proc.stdout.readline().strip())
    worker = {} if worker is None else worker
    worker["proc"] = proc
    assert child in bg.track(worker, max_age=0).owned
    proc.stdin.close()
    proc.wait(timeout=10)
    proc.stdout.close()
    return proc, child


# ---- step 1: ownership and stopping ---------------------------------------------------------

def _row(pid, ppid, pgid, start="1.000001", name="sleep", uid=None, zombie=False):
    return bg.Proc(pid, ppid, pgid, start, os.getuid() if uid is None else uid, name, zombie)


@pytest.fixture
def no_facts(monkeypatch):
    """Synthetic rows: no owner value and no supervisor in argv unless a test says so."""
    facts = {}
    monkeypatch.setattr(bg, "_facts_for", lambda row, fresh=False: facts.get(row.pid, (None, False)))
    return facts


def _kill(pid):
    try:
        os.kill(pid, signal.SIGKILL)
    except (ProcessLookupError, TypeError):
        pass


def _wait_gone(pid, secs=6):
    deadline = time.time() + secs
    while _alive(pid) and time.time() < deadline:
        time.sleep(0.1)
    return not _alive(pid)


def test_descendants_are_owned_and_kept_after_reparenting(no_facts):
    own = bg.Ownership(10, None, root_start="5.0")
    rows = {10: _row(10, 1, 10, "5.0", "claude"), 11: _row(11, 10, 11, "6.0", "zsh"),
            12: _row(12, 11, 11, "7.0", "sleep"), 20: _row(20, 1, 20, "1.0", "unrelated")}
    own.refresh(rows)
    assert own.live() == [{"pid": 11, "name": "zsh"}, {"pid": 12, "name": "sleep"}]
    # the shell exits, sleep is reparented to launchd, the worker exits: still owned
    rows = {12: _row(12, 1, 11, "7.0", "sleep"), 20: _row(20, 1, 20, "1.0", "unrelated")}
    assert own.refresh(rows).live() == [{"pid": 12, "name": "sleep"}]


def test_reused_pid_with_the_same_name_is_never_owned_or_signalled(no_facts, monkeypatch):
    """PID + executable name is no proof: the start time must match the owned lifetime."""
    own = bg.Ownership(10, None, root_start=None)
    own.owned = {500: ("7.000001", "python3")}
    own.groups = {500}
    replacement = {500: _row(500, 1, 500, "9.000002", "python3"),
                   501: _row(501, 500, 500, "9.5", "python3")}
    assert own.refresh(replacement).live() == []
    assert own.groups == set()  # its group is a new group of the replacement, not ours
    sent = []
    monkeypatch.setattr(bg.os, "kill", lambda pid, sig: sent.append((pid, sig)))
    monkeypatch.setattr(bg.os, "killpg", lambda *a: pytest.fail("never signal a whole group"))
    monkeypatch.setattr(bg, "_rows", lambda max_age: replacement)
    assert bg.stop(own, grace_secs=0.2, kill_secs=0.2, poll_secs=0.05) == []
    assert sent == []


def test_replacement_during_the_grace_period_gets_no_sigkill(no_facts, monkeypatch):
    own = bg.Ownership(10, None)
    own.owned = {500: ("7.0", "python3")}
    tables = iter([{500: _row(500, 1, 500, "7.0", "python3")}]
                  + [{500: _row(500, 1, 500, "8.0", "python3")}] * 100)
    current = {}

    def rows(max_age):
        current.clear()
        current.update(next(tables))
        return current

    monkeypatch.setattr(bg, "_rows", rows)
    monkeypatch.setattr(bg, "process", lambda pid: current.get(pid))
    sent = []
    monkeypatch.setattr(bg.os, "kill", lambda pid, sig: sent.append((pid, sig)))
    assert bg.stop(own, grace_secs=0.2, kill_secs=0.2, poll_secs=0.05) == []
    assert sent == [(500, signal.SIGTERM)]  # the reused pid 500 never gets SIGKILL


def test_orcha_job_supervisor_subtrees_and_other_users_are_skipped(no_facts):
    no_facts[13] = (None, True)
    own = bg.Ownership(10, None, root_start="5.0")
    rows = {10: _row(10, 1, 10, "5.0", "claude"), 11: _row(11, 10, 11, "6.0", "zsh"),
            13: _row(13, 10, 13, "6.1", "python3"), 14: _row(14, 13, 14, "6.2", "pytest"),
            15: _row(15, 10, 15, "6.3", "sudo", uid=0)}
    assert own.refresh(rows).live() == [{"pid": 11, "name": "zsh"}]


def test_owner_value_proves_a_process_started_between_scans(no_facts):
    no_facts[30] = ("abc", False)
    no_facts[31] = ("other-worker", False)
    own = bg.Ownership(10, "abc", root_start=None)  # worker already gone, never scanned
    rows = {30: _row(30, 1, 30, "8.0", "node"), 31: _row(31, 1, 31, "8.1", "node")}
    assert own.refresh(rows).live() == [{"pid": 30, "name": "node"}]


def test_reused_worker_pid_is_not_a_root(no_facts):
    """After the worker was reaped, another process may get its pid: not ours, nor its group."""
    own = bg.Ownership(10, None, root_start=None)
    rows = {10: _row(10, 1, 10, "9.0", "bash"), 11: _row(11, 10, 10, "9.1", "sleep")}
    assert own.refresh(rows).live() == []


def test_leaderless_reused_group_never_inherits_authority(no_facts, monkeypatch):
    """Review round 2: owned group 500 emptied, its id was reused by a new leader that
    exited leaving child 501. Nothing proves continuity, so 501 is never signalled."""
    own = bg.Ownership(10, None, root_start="5.0")
    own.owned = {500: ("7.0", "python3")}
    own.groups = {500}
    reused = {501: _row(501, 1, 500, "9.0", "python3")}
    monkeypatch.setattr(bg, "_rows", lambda max_age: reused)
    monkeypatch.setattr(bg, "process", lambda pid: reused.get(pid))
    sent = []
    monkeypatch.setattr(bg.os, "kill", lambda pid, sig: sent.append((pid, sig)))
    assert bg.stop(own, grace_secs=0.2, kill_secs=0.2, poll_secs=0.05) == []
    assert sent == [] and own.groups == set()


def test_group_with_an_owned_member_keeps_authority_without_its_leader(no_facts):
    own = bg.Ownership(10, None, root_start="5.0")
    own.owned = {502: ("7.5", "sleep")}
    own.groups = {500}
    rows = {502: _row(502, 1, 500, "7.5", "sleep"), 503: _row(503, 1, 500, "9.0", "sleep")}
    assert [r["pid"] for r in own.refresh(rows).live()] == [502, 503]


def test_worker_group_without_leader_or_owned_member_is_never_trusted(no_facts, monkeypatch):
    """Review round 3: worker/group 500 started at 5 and was reaped at 10; its pid was reused
    and the replacement leader left child 501 (started at 50) before cleanup looked. Nothing
    owned is left in group 500, so 501 is never signalled, whenever cleanup looks."""
    own = bg.Ownership(500, None, root_start="5.0")
    rows = {501: _row(501, 1, 500, "50.0", "python3")}
    monkeypatch.setattr(bg, "_rows", lambda max_age: rows)
    monkeypatch.setattr(bg, "table", lambda: rows)
    monkeypatch.setattr(bg, "process", lambda pid: rows.get(pid))
    sent = []
    monkeypatch.setattr(bg.os, "kill", lambda pid, sig: sent.append((pid, sig)))
    assert bg.stop(own, grace_secs=0.2, kill_secs=0.2, poll_secs=0.05) == []
    assert sent == [] and own.live() == []
    # while the worker lives, its group is its own; an owned member keeps it after exit
    rows = {500: _row(500, 1, 500, "5.0", "claude"), 502: _row(502, 500, 500, "6.0", "sleep"),
            503: _row(503, 1, 500, "7.0", "sleep")}
    own = bg.Ownership(500, None, root_start="5.0")
    assert [r["pid"] for r in own.refresh(rows).live()] == [502, 503]
    del rows[500]
    rows[504] = _row(504, 1, 500, "8.0", "sleep")
    assert [r["pid"] for r in own.refresh(rows).live()] == [502, 503, 504]


def test_shared_daemon_children_are_skipped_even_with_the_owner_value(no_facts):
    """Review round 2: the daemon's children inherit the owner value; they stay excluded,
    also after the daemon exits and they are reparented."""
    no_facts.update({40: ("abc", True), 41: ("abc", False), 42: ("abc", False)})
    own = bg.Ownership(10, "abc", root_start="5.0")
    rows = {10: _row(10, 1, 10, "5.0", "claude"), 40: _row(40, 1, 40, "6.0", "java"),
            41: _row(41, 40, 40, "6.5", "python3"), 42: _row(42, 10, 42, "6.6", "node")}
    assert own.refresh(rows).live() == [{"pid": 42, "name": "node"}]
    del rows[40]
    rows[41] = _row(41, 1, 40, "6.5", "python3")
    assert own.refresh(rows).live() == [{"pid": 42, "name": "node"}]


def test_exclusion_is_read_fresh_before_signals_after_a_same_name_exec(monkeypatch):
    """Review round 3: an owned Python helper (owner value readable, no marker) execs Python
    as an orcha job supervisor. Pid, start and name stay; the cached reading said "not
    excluded". The fresh reading before the signal must exclude it and its child."""
    rows = {60: _row(60, 1, 60, "3.0", "python3"), 61: _row(61, 60, 60, "3.5", "python3")}
    shown = {60: (["python3", "helper.py"], [f"{bg.OWNER_ENV}=abc"]),
             61: (["python3", "child.py"], [f"{bg.OWNER_ENV}=abc"])}
    monkeypatch.setattr(bg, "_args_env", lambda pid: shown.get(pid))
    monkeypatch.setattr(bg, "_rows", lambda max_age: rows)
    monkeypatch.setattr(bg, "table", lambda: rows)
    monkeypatch.setattr(bg, "process", lambda pid: rows.get(pid))
    bg._facts.clear()
    own = bg.Ownership(10, "abc", root_start="1.0")
    assert sorted(own.refresh(rows).owned) == [60, 61]
    assert bg._facts_for(rows[60]) == ("abc", False)  # cached, still inside the window
    shown[60] = (["python3", "-m", "orcha_cli.job_supervisor"], [f"{bg.OWNER_ENV}=abc"])
    assert bg._facts_for(rows[60]) == ("abc", False)  # the cache has not expired yet
    assert bg._facts_for(rows[60], fresh=True) == ("abc", True)
    shown[60] = (["python3", "helper.py"], [f"{bg.OWNER_ENV}=abc"])
    bg._facts.clear()
    own = bg.Ownership(10, "abc", root_start="1.0")
    own.refresh(rows)
    shown[60] = (["python3", "-m", "orcha_cli.job_supervisor"], [f"{bg.OWNER_ENV}=abc"])
    sent = []
    monkeypatch.setattr(bg.os, "kill", lambda pid, sig: sent.append((pid, sig)))
    assert bg.stop(own, grace_secs=0.2, kill_secs=0.2, poll_secs=0.05) == []
    assert sent == [] and own.excluded == {60: "3.0", 61: "3.5"}


def test_every_cached_reading_expires(monkeypatch):
    """Also a reading with an owner value: exec can keep pid, start and name."""
    shown = {"value": ([], [f"{bg.OWNER_ENV}=abc"])}
    monkeypatch.setattr(bg, "_args_env", lambda pid: shown["value"])
    bg._facts.clear()
    row = _row(62, 1, 62, "3.0", "python3")
    assert bg._facts_for(row) == ("abc", False)
    shown["value"] = (["x", "org.gradle.launcher.daemon"], [])  # env not shown any more
    monkeypatch.setattr(bg, "_RECHECK_SECS", 0.0)
    assert bg._facts_for(row) == ("abc", True)  # owner value kept, exclusion read again


@pytest.mark.skipif(not (sys.platform == "darwin" or sys.platform.startswith("linux")),
                    reason="process table needs macOS or Linux")
def test_real_python_that_execs_into_a_supervisor_is_never_signalled():
    """Review round 3 probe with a real process: owned Python execs Python whose argv carries
    the supervisor marker (simulated; no managed job runs). stop() must leave it alone."""
    owner = bg.new_owner_value()
    code = ("import os,sys;sys.stdin.readline();"
            "os.execv(sys.executable,[sys.executable,'-c','import time; time.sleep(30)',"
            "'-m','orcha_cli.'+'job_supervisor'])")  # marker only after the exec
    proc = subprocess.Popen([sys.executable, "-c", code], stdin=subprocess.PIPE, text=True,
                            env={**os.environ, bg.OWNER_ENV: owner}, start_new_session=True)
    try:
        time.sleep(0.3)
        bg._facts.clear()
        own = bg.Ownership(999999, owner, root_start=None)
        assert proc.pid in own.refresh().owned
        first = bg.process(proc.pid)
        proc.stdin.write("\n")
        proc.stdin.flush()
        deadline = time.time() + 5
        while time.time() < deadline and bg._args_env(proc.pid) and \
                "orcha_cli.job_supervisor" not in " ".join(bg._args_env(proc.pid)[0]):
            time.sleep(0.05)
        now = bg.process(proc.pid)
        assert (now.start, now.name) == (first.start, first.name)  # same key after exec
        assert bg.stop(own, grace_secs=0.3, kill_secs=0.3, poll_secs=0.05) == []
        assert proc.poll() is None and proc.pid in own.excluded
    finally:
        proc.kill()
        proc.wait()


def test_facts_are_read_again_after_exec_and_negative_readings_retry(monkeypatch):
    shown = {"value": None}
    monkeypatch.setattr(bg, "_args_env", lambda pid: shown["value"])
    bg._facts.clear()
    sh = _row(70, 1, 70, "3.0", "sh")
    assert bg._facts_for(sh) == (None, False)  # hidden environment (macOS platform shell)
    shown["value"] = (["python3"], [f"{bg.OWNER_ENV}=abc"])
    py = _row(70, 1, 70, "3.0", "python3.11")  # same lifetime after exec: new name
    assert bg._facts_for(py) == ("abc", False)
    shown["value"] = (["node"], [f"{bg.OWNER_ENV}=abc"])  # exec keeps the name
    node = _row(71, 1, 71, "4.0", "node")
    shown_before, shown["value"] = shown["value"], None
    assert bg._facts_for(node) == (None, False)
    shown["value"] = shown_before
    monkeypatch.setattr(bg, "_RECHECK_SECS", 0.0)
    assert bg._facts_for(node) == ("abc", False)


@pytest.mark.skipif(not (sys.platform == "darwin" or sys.platform.startswith("linux")),
                    reason="process table needs macOS or Linux")
def test_real_shell_that_execs_python_is_owned_by_the_owner_value():
    """Review round 2 probe: a detached shell is scanned (env hidden on macOS), then execs
    Python with the owner value readable. The next scan owns it."""
    owner = bg.new_owner_value()
    env = {**os.environ, bg.OWNER_ENV: owner}
    proc = subprocess.Popen(
        ["/bin/sh", "-c", f'read x; exec "{sys.executable}" -c "import time; time.sleep(30)"'],
        stdin=subprocess.PIPE, env=env, start_new_session=True, text=True)
    try:
        time.sleep(0.3)
        own = bg.Ownership(999999, owner, root_start=None)
        own.refresh()
        first = bg.process(proc.pid)
        proc.stdin.write("\n")
        proc.stdin.flush()
        deadline = time.time() + 5
        while time.time() < deadline and bg.process(proc.pid).name == first.name:
            time.sleep(0.05)
        assert bg.process(proc.pid).start == first.start  # same lifetime, new image
        assert proc.pid in own.refresh().owned
    finally:
        proc.kill()
        proc.wait()


def test_real_argv_and_owner_value_are_read_for_skips():
    """Reads argv/env of a real process: owner value found; supervisor/daemon/CLI skipped."""
    owner = bg.new_owner_value()
    env = {**os.environ, bg.OWNER_ENV: owner}
    procs = [subprocess.Popen([sys.executable, "-c", "import time; time.sleep(30)", *extra], env=env)
             for extra in ([], ["org.gradle.launcher.daemon"], ["-m", "orcha_cli.job_supervisor"])]
    try:
        time.sleep(0.3)
        facts = [bg._facts_for(bg.process(p.pid)) for p in procs]
        assert facts == [(owner, False), (owner, True), (owner, True)]
        assert bg._is_orcha_service(["/x/python", "/x/bin/orcha", "job", "--task", "t", "wait"])
        assert not bg._is_orcha_service(["/x/bin/orcha", "jobs"])
    finally:
        for p in procs:
            p.kill()
            p.wait()


def test_native_background_command_outlives_its_worker_and_is_stopped():
    """The gap the plan names: `&` in a worker survives the worker's own exit, in its group."""
    worker = {}
    proc, child = _worker_that_backgrounds(worker=worker)
    try:
        assert proc.returncode == 0 and _alive(child)
        found, still = comp._stray_background(proc, settle_secs=0.1, known=worker["bg_owner"])
        assert [r["pid"] for r in found] == [child] and still == []
        assert _wait_gone(child)
    finally:
        _kill(child)


_HELPER = ("import subprocess,sys;"
           "p=subprocess.Popen(sys.argv[1:],start_new_session=True,"
           "stdout=subprocess.DEVNULL,stderr=subprocess.DEVNULL);print(p.pid,flush=True)")


def test_command_kept_after_its_helper_exits_and_stopped_at_worker_exit():
    """Reviewer case: helper starts `sleep` in a new session, scan sees it, helper exits,
    the next scan must still own it, and the worker exit stops it."""
    helper = _HELPER + ";sys.stdin.readline()"  # stays until told to exit
    code = ("import subprocess,sys;"
            f"h=subprocess.Popen([sys.executable,'-c',{helper!r},'sleep','60'],"
            "stdin=subprocess.PIPE,stdout=subprocess.PIPE,text=True);"
            "print(h.stdout.readline().strip(),flush=True);sys.stdin.readline();"
            "h.stdin.close();h.wait();print('helper-gone',flush=True);sys.stdin.readline()")
    proc = subprocess.Popen([sys.executable, "-c", code], stdin=subprocess.PIPE,
                            stdout=subprocess.PIPE, text=True, start_new_session=True)
    child = int(proc.stdout.readline().strip())
    try:
        worker = {"proc": proc}
        own = bg.track(worker, max_age=0)
        assert child in own.owned
        proc.stdin.write("\n")
        proc.stdin.flush()
        assert proc.stdout.readline().strip() == "helper-gone"  # sleep is reparented now
        own = bg.track(worker, max_age=0)
        assert child in own.owned and bg.process(child).ppid != proc.pid
        proc.stdin.close()
        proc.wait(timeout=10)
        proc.stdout.close()
        found, still = comp._stray_background(proc, settle_secs=0.1, known=worker["bg_owner"])
        assert [(r["pid"], r["name"]) for r in found] == [(child, "sleep")] and still == []
        assert _wait_gone(child)
    finally:
        _kill(child)


def test_command_started_and_left_between_scans_is_found_by_owner_value():
    """Reviewer case: launched after the last scan and orphaned before the next one."""
    owner = bg.new_owner_value()
    sleeper = [sys.executable, "-c", "import time; time.sleep(60)"]  # env visible to the owner
    code = ("import subprocess,sys;"
            f"h=subprocess.run([sys.executable,'-c',{_HELPER!r}]+{sleeper!r},capture_output=True,text=True);"
            "print(h.stdout.strip(),flush=True)")
    proc = subprocess.Popen([sys.executable, "-c", code], stdout=subprocess.PIPE, text=True,
                            start_new_session=True, env={**os.environ, bg.OWNER_ENV: owner})
    proc._orcha_bg_owner = owner
    child = int(proc.stdout.readline().strip())
    try:
        proc.wait(timeout=10)
        proc.stdout.close()
        assert _alive(child)
        found, still = comp._stray_background(proc, settle_secs=0.1)  # no scan ever ran
        assert [r["pid"] for r in found] == [child] and still == []
        assert _wait_gone(child)
    finally:
        _kill(child)


def test_unrecorded_child_that_ignores_sigterm_is_killed_and_confirmed():
    """Reviewer case: only the group leader is recorded; a child ignores SIGTERM; a waiter
    reaps the leader. Stopping must not report success until the child is gone too."""
    import threading
    code = ("import os,signal,subprocess,sys,time;"
            "c=subprocess.Popen([sys.executable,'-c','import signal,time;"
            "signal.signal(signal.SIGTERM,signal.SIG_IGN);print(1,flush=True);time.sleep(60)'],"
            "stdout=subprocess.PIPE,text=True);c.stdout.readline();"
            "print(c.pid,flush=True);time.sleep(60)")
    leader = subprocess.Popen([sys.executable, "-c", code], stdout=subprocess.PIPE, text=True,
                              start_new_session=True)
    child = int(leader.stdout.readline().strip())
    threading.Thread(target=leader.wait, daemon=True).start()
    try:
        row = bg.process(leader.pid)
        own = bg.Ownership(999999, None)
        own.owned = {leader.pid: (row.start, row.name)}
        t0 = time.monotonic()
        assert bg.stop(own, grace_secs=0.5, kill_secs=3.0) == []
        assert time.monotonic() - t0 >= 0.5  # it waited for the SIGTERM-ignoring child
        assert _wait_gone(child, secs=2)
    finally:
        _kill(child)
        _kill(leader.pid)
        leader.stdout.close()


def test_stop_reports_what_it_could_not_stop(monkeypatch, no_facts):
    own = bg.Ownership(10, None)
    own.owned = {500: ("7.0", "stubborn")}
    rows = {500: _row(500, 1, 500, "7.0", "stubborn")}
    monkeypatch.setattr(bg, "_rows", lambda max_age: rows)
    monkeypatch.setattr(bg, "process", lambda pid: rows.get(pid))
    monkeypatch.setattr(bg.os, "kill", lambda pid, sig: None)  # signals have no effect
    assert bg.stop(own, grace_secs=0.1, kill_secs=0.1, poll_secs=0.05) == [{"pid": 500, "name": "stubborn"}]


def test_kill_worker_also_stops_a_command_in_its_own_session():
    """Stop / rollover / watchdog kills signal the worker group; an escaped command must die too."""
    from orcha_cli.notifier_process import _kill_worker
    code = ("import subprocess,sys,time;"
            "p=subprocess.Popen(['sleep','30'],start_new_session=True);"
            "print(p.pid,flush=True);time.sleep(60)")
    proc = subprocess.Popen([sys.executable, "-c", code], stdout=subprocess.PIPE, text=True,
                            start_new_session=True)
    child = int(proc.stdout.readline().strip())
    try:
        bg.track({"proc": proc}, max_age=0)
        _kill_worker(proc, graceful=True, grace_secs=2)
        proc.stdout.close()
        assert proc.returncode is not None and _wait_gone(child)
    finally:
        _kill(child)


@pytest.mark.parametrize("detached", [False, True])
def test_kill_worker_lists_a_command_in_the_worker_group_before_it_dies(detached):
    """Review round 10: a tracked command in the worker's OWN process group (a plain
    ``cmd &``) is listed as stopped, like one in its own session, not lost to the group kill.
    A helper that ends with the worker (stdin closes, like an MCP server) is not reported."""
    from orcha_cli.notifier_process import _kill_worker
    code = ("import subprocess,sys;"
            f"p=subprocess.Popen(['/bin/sleep','60'],start_new_session={detached!r});"
            "h=subprocess.Popen([sys.executable,'-c','import sys;sys.stdin.read()'],"
            "stdin=subprocess.PIPE);"
            "print(p.pid,h.pid,flush=True);sys.stdin.read()")
    proc = subprocess.Popen([sys.executable, "-c", code], stdin=subprocess.PIPE,
                            stdout=subprocess.PIPE, text=True, start_new_session=True)
    child, helper = (int(x) for x in proc.stdout.readline().split())
    try:
        own = bg.track({"proc": proc}, max_age=0)
        assert child in own.owned and helper in own.owned
        assert (os.getpgid(child) == proc.pid) is not detached
        found, still = _kill_worker(proc, graceful=True, grace_secs=2)
        assert proc.returncode is not None and _wait_gone(child) and _wait_gone(helper)
        assert [row["pid"] for row in found] == [child] and still == []
        assert proc._orcha_bg_cleanup == (found, still)
    finally:
        for pid in (child, helper):
            _kill(pid)
        proc.stdin.close()
        proc.stdout.close()


# ---- steps 1/2 wired into the ordinary exit path ------------------------------------------

class _Services:
    RUNTIME_CODEX = "codex"

    def __init__(self, waiting=False):
        self.finished = []
        self.posts = []
        self.waiting = waiting

    def __getattr__(self, name):
        return lambda *a, **k: None

    @staticmethod
    def _normalize_runtime(r):
        return "claude"

    def _finish_run(self, *args, **kwargs):
        self.finished.append((args, kwargs))
        return True

    @staticmethod
    def _capture_diff(*a, **k):
        return ""

    @staticmethod
    def _safe_teardown_worktree(*a, **k):
        return "noop"

    def _post_json(self, url, body, *a, **k):
        self.posts.append((url, body))
        return {"message_id": "m1"}

    def _get_json(self, url, *a, **k):
        return {"waiting": self.waiting} if url.endswith("/job-wait") else None


def _worker(proc):
    return {"proc": proc, "run_id": "r1", "task_bound": True, "task_worktree": False,
            "respawn_ctx": {"task_id": "t1"}, "base_cwd": "/nope", "agent_id": "a1"}


def _notes(services):
    return [body for url, body in services.posts if url.endswith("/api/tasks/t1/messages")]


def test_exit_with_background_command_is_labelled_stopped_and_wakes_once(monkeypatch):
    monkeypatch.setattr(comp.notifier_deliverables, "collect_for_worker", lambda *a, **k: None)
    worker = _worker(None)
    proc, child = _worker_that_backgrounds(worker=worker)
    try:
        services = _Services()
        comp.handle_exited("http://x", "a1", worker, {}, {}, {}, 0, True, services)
        (args, kwargs), = services.finished
        assert args[2] == "exited"
        reason = json.loads(kwargs["kill_reason"])
        assert reason["cause"] == bg.CAUSE == "background_command_stopped_with_worker"
        assert reason["background_commands"] == ["sleep"]
        note, = _notes(services)
        assert "system_notice" not in note            # an ordinary post wakes the assignee
        assert "`sleep`" in note["body"] and "orcha job start" in note["body"]
        assert "sleep 30" not in note["body"]         # never the raw command line
        deadline = time.time() + 5
        while _alive(child) and time.time() < deadline:
            time.sleep(0.1)
        assert not _alive(child)                      # unsupervised survivor stopped

        # a second occurrence on the same task inside the window is a quiet notice, no wake
        worker2 = _worker(None)
        proc2, child2 = _worker_that_backgrounds(worker=worker2)
        services2 = _Services()
        comp.handle_exited("http://x", "a1", worker2, {}, {}, {}, 0, True, services2)
        note2, = _notes(services2)
        assert note2["system_notice"] is True and note2["system_notice_key"]
    finally:
        for pid in (child, locals().get("child2")):
            if pid:
                try:
                    os.kill(pid, signal.SIGKILL)
                except ProcessLookupError:
                    pass


def test_wake_window_reopens_after_the_window():
    services = _Services()
    found = [{"pid": 9, "name": "sleep"}]
    worker = _worker(None)
    assert bg.report("http://x", worker, found, services, now=1000.0) is True
    assert bg.report("http://x", worker, found, services, now=1000.0 + 60) is False
    assert bg.report("http://x", worker, found, services, now=1000.0 + bg.WAKE_WINDOW_SECS) is True


def test_clean_exit_has_no_label_and_no_note(monkeypatch):
    monkeypatch.setattr(comp.notifier_deliverables, "collect_for_worker", lambda *a, **k: None)
    proc = subprocess.Popen(["/bin/sh", "-c", "exit 0"], start_new_session=True)
    proc.wait(timeout=10)
    services = _Services()
    comp.handle_exited("http://x", "a1", _worker(proc), {}, {}, {}, 0, True, services)
    (args, kwargs), = services.finished
    assert "kill_reason" not in kwargs
    assert _notes(services) == []


def test_fake_process_objects_are_never_inspected(monkeypatch):
    """Only a real reaped Popen leader is a root; a stand-in pid is never scanned or signalled."""
    monkeypatch.setattr(bg, "table", lambda: pytest.fail("must not scan"))

    class Proc:
        returncode = 0
        pid = os.getpid()

    assert comp._stray_background(Proc()) == ([], [])
    assert bg.track({"proc": Proc()}) is None


def test_exit_that_could_not_stop_a_command_says_so(monkeypatch):
    monkeypatch.setattr(comp.notifier_deliverables, "collect_for_worker", lambda *a, **k: None)
    monkeypatch.setattr(comp, "_stray_background", lambda proc, known=None: (
        [{"pid": 9, "name": "sleep"}], [{"pid": 9, "name": "sleep"}]))
    proc = subprocess.Popen(["/bin/sh", "-c", "exit 0"], start_new_session=True)
    proc.wait(timeout=10)
    services = _Services()
    comp.handle_exited("http://x", "a1", _worker(proc), {}, {}, {}, 0, True, services)
    (args, kwargs), = services.finished
    reason = json.loads(kwargs["kill_reason"])
    assert reason["background_commands_still_running"] == ["sleep"]
    note, = _notes(services)
    assert "still running" in note["body"] and "was stopped" not in note["body"]
    assert "Do not start it again while it runs" in note["body"]
    assert "process 9 (`sleep`)" in note["body"]


def test_exit_with_unstoppable_command_never_tells_the_successor_to_rerun_it(monkeypatch):
    """Review round 6: the full exit path with default settle and stop timing. Synthetic
    rows; SIGTERM and SIGKILL both raise PermissionError. The command stays owned and still
    running, so the waking note must say to confirm it ended first, never "run it again"
    as the next step. No unrelated process is signalled."""
    monkeypatch.setattr(comp.notifier_deliverables, "collect_for_worker", lambda *a, **k: None)
    rows = {500: _row(500, 1, 500, "7.0", "python3"), 600: _row(600, 1, 600, "2.0", "unrelated")}
    sent = []

    def kill(pid, sig):
        sent.append((pid, sig))
        raise PermissionError(1, "Operation not permitted")

    monkeypatch.setattr(bg, "_facts_for", lambda row, fresh=False: (None, False))
    monkeypatch.setattr(bg, "_rows", lambda max_age=0.0: dict(rows))
    monkeypatch.setattr(bg, "table", lambda: dict(rows))
    monkeypatch.setattr(bg, "process", lambda pid: rows.get(pid))
    monkeypatch.setattr(bg.os, "kill", kill)
    proc = _reaped()
    own = bg.Ownership(proc.pid, None, root_start="1.0")
    own.owned = {500: ("7.0", "python3")}
    worker = _worker(proc)
    worker["bg_owner"] = own
    services = _Services()
    comp.handle_exited("http://x", "a1", worker, {}, {}, {}, 0, True, services)
    assert sent == [(500, signal.SIGTERM), (500, signal.SIGKILL)]
    assert 500 in own.owned
    (args, kwargs), = services.finished
    reason = json.loads(kwargs["kill_reason"])
    assert reason["background_commands_still_running"] == ["python3"]
    note, = _notes(services)
    body = note["body"]
    assert "system_notice" not in note                      # it still wakes the task once
    assert "is still running" in body and "was stopped" not in body
    assert "Do not start it again while it runs" in body
    assert "process 500 (`python3`)" in body
    # a rerun is mentioned only after the confirmation step, never as the next action
    assert "Check what the command was for, then run it again" not in body
    assert body.index("confirm it has ended") < body.index("orcha job start")
    assert "unrelated" not in body

    # a repeat inside the wake window is quiet, and still says not to start it again
    services2 = _Services()
    assert bg.report("http://x", worker, [{"pid": 500, "name": "python3"}], services2,
                     still_running=[{"pid": 500, "name": "python3"}]) is False
    quiet, = _notes(services2)
    assert quiet["system_notice"] is True
    assert "Do not start it again while it runs" in quiet["body"]


@pytest.mark.parametrize("runtime", ["claude", "codex", "gemini"])
def test_exit_with_stopped_command_applies_the_approved_rerun_rule(monkeypatch, runtime):
    """Review round 7: the full exit path with default settle and stop timing. Synthetic
    rows; SIGTERM ends the owned command. Stopping it does not undo what it already did, so
    the waking note must give the approved rerun rule (one automatic rerun only for a
    read-only check, owner first for any other command, partial work never a pass), never
    an unconditional "run it again". Same note for Claude and Codex workers."""
    monkeypatch.setattr(comp.notifier_deliverables, "collect_for_worker", lambda *a, **k: None)
    rows = {500: _row(500, 1, 500, "7.0", "python3"), 600: _row(600, 1, 600, "2.0", "unrelated")}
    sent = []

    def kill(pid, sig):
        sent.append((pid, sig))
        rows.pop(pid, None)

    monkeypatch.setattr(bg, "_facts_for", lambda row, fresh=False: (None, False))
    monkeypatch.setattr(bg, "_rows", lambda max_age=0.0: dict(rows))
    monkeypatch.setattr(bg, "table", lambda: dict(rows))
    monkeypatch.setattr(bg, "process", lambda pid: rows.get(pid))
    monkeypatch.setattr(bg.os, "kill", kill)

    class Services(_Services):
        @staticmethod
        def _normalize_runtime(r):
            return r

        @staticmethod
        def _codex_exit_status(log_path, returncode):
            return "exited"

    proc = _reaped()
    own = bg.Ownership(proc.pid, None, root_start="1.0")
    own.owned = {500: ("7.0", "python3")}
    worker = _worker(proc)
    worker["respawn_ctx"]["model_runtime"] = runtime
    worker["bg_owner"] = own
    services = Services()
    comp.handle_exited("http://x", "a1", worker, {}, {}, {}, 0, True, services)
    assert sent == [(500, signal.SIGTERM)]
    (args, kwargs), = services.finished
    reason = json.loads(kwargs["kill_reason"])
    assert reason["background_commands"] == ["python3"]
    assert "background_commands_still_running" not in reason
    note, = _notes(services)
    body = note["body"]
    assert "system_notice" not in note                      # it still wakes the task once
    assert "was stopped" in body and "`python3`" in body
    assert "then run it again with `orcha job start` so" not in body
    assert bg.RERUN_RULE in body
    assert "one time only when it is a read-only check" in body
    assert "ask the task owner before any rerun" in body
    assert "Partial work never counts as a pass" in body
    assert "unrelated" not in body


@pytest.mark.parametrize("status", ["failed", "rate_limited"])
@pytest.mark.parametrize("stoppable", [True, False])
@pytest.mark.parametrize("runtime", ["codex", "gemini"])
def test_failed_codex_exit_keeps_background_evidence_and_advice(monkeypatch, status, stoppable,
                                                               runtime):
    """Review round 8: a task-bound Codex exit classified failed or rate_limited returns
    through the failure drain. The real drain_task_failure keeps its own cause and cooldown,
    and the background commands cleanup found stay in run history and on the task thread,
    with the same recovery advice as an ordinary exit (stopped or still running)."""
    from orcha_cli import notifier_gemini_events
    from orcha_cli import notifier_worker_results as results

    monkeypatch.setattr(notifier_gemini_events, "exit_status", lambda log, rc: status)

    monkeypatch.setattr(comp.notifier_deliverables, "collect_for_worker", lambda *a, **k: None)
    rows = {500: _row(500, 1, 500, "7.0", "python3"), 600: _row(600, 1, 600, "2.0", "unrelated")}
    sent = []

    def kill(pid, sig):
        sent.append((pid, sig))
        if not stoppable:
            raise PermissionError(1, "Operation not permitted")
        rows.pop(pid, None)

    monkeypatch.setattr(bg, "_facts_for", lambda row, fresh=False: (None, False))
    monkeypatch.setattr(bg, "_rows", lambda max_age=0.0: dict(rows))
    monkeypatch.setattr(bg, "table", lambda: dict(rows))
    monkeypatch.setattr(bg, "process", lambda pid: rows.get(pid))
    monkeypatch.setattr(bg.os, "kill", kill)
    bg._last_wake.pop("t1", None)

    class Services(_Services):
        FAILED_DRAIN_MAX = 3
        RATE_LIMIT_DEFAULT_BACKOFF_SECS = 60.0

        def __init__(self):
            super().__init__()
            self.saved_notes = []

        @staticmethod
        def _normalize_runtime(r):
            return runtime

        @staticmethod
        def _codex_exit_status(log_path, returncode):
            return status

        @staticmethod
        def _parse_rate_limit_reset(log_path):
            return 120.0

        def _record_task_saved_ref(self, api_base, worker, saved_ref, human):
            self.saved_notes.append(human)

        def _drain_task_failure(self, api_base, worker, aid, task_id, status, returncode, diff,
                                *, w_lane, **kwargs):
            results.drain_task_failure(api_base, worker, aid, task_id, status, returncode, diff,
                                       lane=w_lane, services=self, **kwargs)

    proc = _reaped()
    own = bg.Ownership(proc.pid, None, root_start="1.0")
    own.owned = {500: ("7.0", "python3")}
    worker = _worker(proc)
    worker["respawn_ctx"]["model_runtime"] = runtime
    worker["bg_owner"] = own
    services = Services()
    holds = {}
    comp.handle_exited("http://x", "a1", worker, {}, {}, holds, 1000.0, True, services)

    (args, kwargs), = services.finished
    assert args[2] == status                                 # the failure status is kept
    reason = json.loads(kwargs["kill_reason"])
    assert reason["cause"] == status
    assert reason["background_commands"] == ["python3"]
    assert ("rate limit" in services.saved_notes[0]) == (status == "rate_limited")
    if status == "rate_limited":
        assert holds["a1"] == 1000.0 + 120.0                 # the cooldown is kept
    else:
        assert "a1" not in holds
    kinds = [body.get("kind") for url, body in services.posts if url.endswith("/wake-ack")]
    assert kinds == ["worker_rate_limited" if status == "rate_limited" else "worker_drain_failed"]

    note, = _notes(services)
    body = note["body"]
    assert "system_notice" not in note                       # it wakes the task once
    assert "`python3`" in body and "unrelated" not in body
    assert bg.RERUN_RULE in body
    if stoppable:
        assert sent == [(500, signal.SIGTERM)]
        assert "background_commands_still_running" not in reason
        assert "was stopped" in body
    else:
        assert sent == [(500, signal.SIGTERM), (500, signal.SIGKILL)]
        assert reason["background_commands_still_running"] == ["python3"]
        assert "is still running" in body and "was stopped" not in body
        assert "Do not start it again while it runs" in body
        assert "process 500 (`python3`)" in body
        assert body.index("confirm it has ended") < body.index("orcha job start")


@pytest.mark.parametrize("outcome", ["completed", "failed"])
@pytest.mark.parametrize("stoppable", [True, False])
def test_lingering_worker_reap_keeps_background_evidence_and_advice(monkeypatch, outcome, stoppable):
    """Review round 9: a worker that printed its final result but did not exit is reaped by
    handle_terminal_result through the real _kill_worker. Cleanup's evidence (stopped, or
    still running when signals are denied) reaches run history and the task thread, for a
    successful result and for a failed one (real drain_task_failure), and the worker's own
    status, wake-ack kind and retirement are unchanged."""
    import functools

    from orcha_cli import notifier_process
    from orcha_cli import notifier_reaper_watchdog as watchdog
    from orcha_cli import notifier_worker_results as results

    rows = {500: _row(500, 1, 500, "7.0", "python3"), 600: _row(600, 1, 600, "2.0", "unrelated")}
    sent = []
    real_kill = os.kill

    def kill(pid, sig):
        if pid not in rows and pid != 600:
            return real_kill(pid, sig)   # the real worker process (Popen.wait/kill)
        sent.append((pid, sig))
        if not stoppable:
            raise PermissionError(1, "Operation not permitted")
        rows.pop(pid, None)

    monkeypatch.setattr(bg, "_facts_for", lambda row, fresh=False: (None, False))
    monkeypatch.setattr(bg, "_rows", lambda max_age=0.0: dict(rows))
    monkeypatch.setattr(bg, "table", lambda: dict(rows))
    monkeypatch.setattr(bg, "process", lambda pid: rows.get(pid))
    monkeypatch.setattr(bg.os, "kill", kill)
    monkeypatch.setattr(bg, "sweep", functools.partial(
        bg.sweep, settle_secs=0.05, grace_secs=0.3, kill_secs=0.3))
    bg._last_wake.pop("t1", None)

    class Services(_Services):
        GRACEFUL_EXIT_SECS = 10.0
        FAILED_DRAIN_MAX = 3
        _kill_worker = staticmethod(notifier_process._kill_worker)

        def __init__(self):
            super().__init__()
            self.saved_notes = []

        @staticmethod
        def _terminal_status(log_path, runtime=None):
            return "success" if outcome == "completed" else "error"

        @staticmethod
        def _codex_exit_status(log_path, returncode):
            return "exited" if outcome == "completed" else "failed"

        def _record_task_saved_ref(self, api_base, worker, saved_ref, human):
            self.saved_notes.append(human)

        def _drain_task_failure(self, api_base, worker, aid, task_id, status, returncode, diff,
                                *, w_lane, **kwargs):
            results.drain_task_failure(api_base, worker, aid, task_id, status, returncode, diff,
                                       lane=w_lane, services=self, **kwargs)

    # A real worker that lingers after its result (own session, like a real one).
    proc = subprocess.Popen(["/bin/sh", "-c", "read x"], stdin=subprocess.PIPE,
                            start_new_session=True)
    try:
        own = bg.Ownership(proc.pid, None, root_start="1.0")
        own.owned = {500: ("7.0", "python3")}
        proc._orcha_bg_ownership = own
        worker = _worker(proc)
        worker.update(bg_owner=own, result_seen_ts=1.0)
        worker["respawn_ctx"]["model_runtime"] = "codex"
        services = Services()
        assert watchdog.handle_terminal_result(
            "http://x", "a1", worker, {}, {}, {}, 1000.0, True, "codex", services)
        assert proc.poll() is not None                        # the lingering worker is gone
    finally:
        if proc.poll() is None:
            proc.kill()
            proc.wait(timeout=5)
        if proc.stdin:
            proc.stdin.close()

    assert proc._orcha_bg_cleanup is not None                 # evidence, not an empty guess
    (args, kwargs), = services.finished
    reason = json.loads(kwargs["kill_reason"])
    assert reason["background_commands"] == ["python3"]
    kinds = [body.get("kind") for url, body in services.posts if url.endswith("/wake-ack")]
    if outcome == "completed":
        assert args[2] == "exited" and args[3] == 0           # the worker's own status is kept
        assert reason["cause"] == bg.CAUSE
        assert kinds == ["worker_completed_reaped"]
    else:
        assert args[2] == "failed" and reason["cause"] == "failed"
        assert kinds == ["worker_drain_failed"]
        assert services.saved_notes

    note, = _notes(services)
    body = note["body"]
    assert "system_notice" not in note                       # it wakes the task once
    assert "`python3`" in body and "unrelated" not in body
    assert bg.RERUN_RULE in body
    assert all(pid == 500 for pid, _sig in sent)             # only the owned command
    if stoppable:
        assert sent == [(500, signal.SIGTERM)]
        assert "background_commands_still_running" not in reason
        assert "was stopped" in body
    else:
        assert sent == [(500, signal.SIGTERM), (500, signal.SIGKILL)]
        assert reason["background_commands_still_running"] == ["python3"]
        assert "is still running" in body and "was stopped" not in body
        assert "Do not start it again while it runs" in body
        assert body.index("confirm it has ended") < body.index("orcha job start")


@pytest.mark.parametrize("path", ["watchdog", "authority_loss", "human_stop", "checkpoint_wait",
                                  "workflow_checkpoint"])
@pytest.mark.parametrize("survives", [False, True])
def test_every_forced_stop_keeps_cleanup_evidence(monkeypatch, path, survives):
    """Review round 11: the watchdog, a human stop, lost authority and both checkpoint paths
    keep what cleanup stopped (or could not stop) in run history, beside their own cause, and
    post a QUIET note with the same recovery advice (a forced stop keeps its own restart
    policy). Real worker and command processes, real ownership scans and the real
    _kill_worker; only API bookkeeping and, for survivors, the child signal permission are
    substituted."""
    from orcha_cli import notifier_checkpoint as checkpoint
    from orcha_cli import notifier_process
    from orcha_cli import notifier_reaper_watchdog as watchdog
    from orcha_cli import notifier_workflow_checkpoint as workflow_checkpoint

    code = ("import subprocess,sys;p=subprocess.Popen(['/bin/sleep','120'],"
            f"start_new_session={survives!r});print(p.pid,flush=True);sys.stdin.read()")
    proc = subprocess.Popen([sys.executable, "-c", code], stdin=subprocess.PIPE,
                            stdout=subprocess.PIPE, text=True, start_new_session=True)
    child = int(proc.stdout.readline())

    class Services(_Services):
        HARD_CAP_RESPAWN_MAX = 3
        _kill_worker = staticmethod(notifier_process._kill_worker)
        _last_event_type = staticmethod(lambda path: "tool_start")

    real_kill = os.kill

    def kill(pid, sig):
        if pid == child and survives:
            raise PermissionError(1, "Operation not permitted")
        return real_kill(pid, sig)

    try:
        worker = _worker(proc)
        worker["last_progress_ts"] = 1.0
        if path == "workflow_checkpoint":
            worker["workflow"] = True
        assert child in bg.track(worker, max_age=0).owned
        services = Services(waiting=path == "checkpoint_wait")
        bg._last_wake.clear()
        monkeypatch.setattr(os, "kill", kill)
        if path == "watchdog":
            watchdog.kill_stalled("http://x", "a1", worker, {}, 30, 100, True, False, False,
                                  "codex", services)
            cause = "stalled"
        elif path in ("human_stop", "authority_loss"):
            cause = "human_stop" if path == "human_stop" else "managed_authority_lost"
            comp.stop_worker("http://x", "a1", worker, {}, True, services, cause=cause)
        else:
            monkeypatch.setattr(comp.notifier_deliverables, "collect_for_worker",
                                lambda *a, **k: None)
            checkpoint.checkpoint_and_respawn("http://x", "a1", worker, {}, True, services)
            comp.handle_exited("http://x", "a1", worker, {}, {}, {}, 100, True, services)
            cause = "managed_checkpoint" if path == "workflow_checkpoint" else bg.CAUSE
        assert proc.returncode is not None
        row = bg.process(child)
        assert bool(row is not None and not row.zombie) == survives

        (args, kwargs), = services.finished                  # finalized exactly once
        reason = json.loads(kwargs["kill_reason"])
        assert reason["cause"] == cause                      # the path's own cause is kept
        assert reason["background_commands"] == ["sleep"]
        notes = _notes(services)
        assert len(notes) == 1                               # reported once, never twice
        note = notes[0]
        assert note["system_notice"] is True                 # quiet: no restart from the note
        if survives:
            assert reason["background_commands_still_running"] == ["sleep"]
            assert "Do not start it again while it runs" in note["body"]
            assert "was stopped" not in note["body"]
        else:
            assert "background_commands_still_running" not in reason
            assert bg.RERUN_RULE in note["body"]
    finally:
        monkeypatch.setattr(os, "kill", real_kill)
        if proc.poll() is None:
            os.killpg(proc.pid, signal.SIGKILL)
            proc.wait(timeout=5)
        _kill(child)
        proc.stdin.close()
        proc.stdout.close()


@pytest.mark.parametrize("survives", [False, True])
def test_checkpoint_evidence_survives_a_failed_history_write(monkeypatch, survives):
    """Review round 12: when the API is briefly down during a workflow checkpoint, neither
    the run-history write nor the quiet note lands. The cleanup evidence stays pending, so
    the next exit pass saves it under the checkpoint's own cause and delivers the quiet note
    once. Real worker and command processes, real ownership scans and the real
    _kill_worker."""
    from orcha_cli import notifier_checkpoint as checkpoint
    from orcha_cli import notifier_process

    code = ("import subprocess,sys;p=subprocess.Popen(['/bin/sleep','120'],"
            f"start_new_session={survives!r});print(p.pid,flush=True);sys.stdin.read()")
    proc = subprocess.Popen([sys.executable, "-c", code], stdin=subprocess.PIPE,
                            stdout=subprocess.PIPE, text=True, start_new_session=True)
    child = int(proc.stdout.readline())

    class Services(_Services):
        HARD_CAP_RESPAWN_MAX = 3
        _kill_worker = staticmethod(notifier_process._kill_worker)
        offline = True
        delivered = []

        def _finish_run(self, *args, **kwargs):
            self.finished.append((args, kwargs))
            return not self.offline

        def _post_json(self, url, body, *a, **k):
            self.posts.append((url, body))
            if self.offline:
                return None
            self.delivered.append(body)
            return {"message_id": "m1"}

    real_kill = os.kill

    def kill(pid, sig):
        if pid == child and survives:
            raise PermissionError(1, "Operation not permitted")
        return real_kill(pid, sig)

    try:
        worker = _worker(proc)
        worker["workflow"] = True
        assert child in bg.track(worker, max_age=0).owned
        services = Services()
        Services.delivered = []
        bg._last_wake.clear()
        monkeypatch.setattr(os, "kill", kill)
        monkeypatch.setattr(comp.notifier_deliverables, "collect_for_worker",
                            lambda *a, **k: None)
        checkpoint.checkpoint_and_respawn("http://x", "a1", worker, {}, True, services)
        assert proc.returncode is not None
        assert not worker.get("workflow_checkpoint_finished")
        # Review round 13: the failed note is owned by the outbox, which retries it.
        assert [k[0] for k in bg._outbox] == ["note"]
        services.offline = False
        comp.handle_exited("http://x", "a1", worker, {}, {}, {}, 100, True, services)
        bg.flush(services)
        assert not bg._outbox

        (_a1, failed), (_a2, kept) = services.finished
        reason = json.loads(kept["kill_reason"])
        assert reason["cause"] == "managed_checkpoint"       # the stop's own cause is kept
        assert reason["background_commands"] == ["sleep"]
        if survives:
            assert reason["background_commands_still_running"] == ["sleep"]
        else:
            assert "background_commands_still_running" not in reason
        notes = [b for b in services.delivered if "system_notice" in b or "body" in b]
        notes = [b for b in notes if "background command" in b.get("body", "")]
        assert len(notes) == 1 and notes[0]["system_notice"] is True
        assert child in worker["bg_reported_pids"]
        assert bg.take_cleanup(proc) == ([], [])              # saved now
    finally:
        monkeypatch.setattr(os, "kill", real_kill)
        if proc.poll() is None:
            os.killpg(proc.pid, signal.SIGKILL)
            proc.wait(timeout=5)
        _kill(child)
        proc.stdin.close()
        proc.stdout.close()


def test_exit_sweep_joins_earlier_kill_evidence(monkeypatch):
    """Review round 11: the exit sweep keeps what an earlier kill stopped, keeps a command
    the earlier kill could not stop while it is alive, and reads that evidence only once."""
    alive = {7: _row(7, 1, 7, "1.0", "python3")}
    monkeypatch.setattr(bg, "process", lambda pid: alive.get(pid))
    stopped, left = {"pid": 5, "name": "sleep"}, {"pid": 7, "name": "python3"}
    gone = {"pid": 8, "name": "node"}
    found, still = bg.merge(([stopped, left, gone], [left, gone]), ([], []))
    assert found == [stopped, left, gone] and still == [left]

    class P:
        _orcha_bg_cleanup = ([stopped], [])
    proc = P()
    assert bg.take_cleanup(proc) == ([stopped], [])
    # Review round 12: reading does not consume it; only a saved run history does.
    assert bg.take_cleanup(proc) == ([stopped], [])
    worker = {"bg_pending_reason": {"cause": "managed_checkpoint"}}
    bg.saved(worker, proc)
    assert bg.take_cleanup(proc) == ([], [])                 # never saved twice
    assert "bg_pending_reason" not in worker
    assert proc._orcha_bg_cleanup == ([stopped], [])         # the evidence itself stays


@pytest.mark.parametrize("response, delivered", [
    (None, False), ({"message_id": None}, False), ({"message_id": "m1"}, True),
    ({"message_id": "m1", "deduplicated": True}, True),
    ({"message_id": None, "suppressed": True}, True)])
@pytest.mark.parametrize("wake", [False, True])
def test_an_unacknowledged_note_is_retried_until_acknowledged(response, delivered, wake):
    """Review rounds 12-13: a note counts as delivered only on an acknowledged (or
    deliberately suppressed) reply. Otherwise the outbox keeps the exact same note (same
    body, same quiet key: the server deduplicates a retry whose first reply was lost) and
    retries it until it is acknowledged, independent of the worker record. A changed command
    set is a new note."""
    class S:
        def __init__(self):
            self.posts, self.reply = [], response

        def _post_json(self, url, body):
            self.posts.append(body)
            return self.reply
    services, worker = S(), _worker(None)
    found = [{"pid": 5, "name": "sleep"}]
    bg.report("http://x", worker, found, services, wake=wake)
    assert worker["bg_reported_pids"] == [5]                # delivered, or owned by the outbox
    assert bool(bg._outbox) != delivered
    if not wake:
        bg.report("http://x", worker, found, services, wake=False)
        bg.report("http://x", worker, found + [{"pid": 6, "name": "node"}], services, wake=False)
        first, again, other = (b["system_notice_key"] for b in services.posts)
        assert first == again and other != first
    if delivered:
        return
    sent = list(services.posts)
    bg.flush(object())                                      # another notifier never sends it
    assert services.posts == sent
    bg.flush(services)                                      # still down: kept for next pass
    assert len(bg._outbox) == (1 if wake else 2)
    retried = services.posts[len(sent):]
    services.reply = {"message_id": "m2"}
    bg.flush(services)
    assert not bg._outbox                                   # acknowledged: gone
    assert services.posts[len(sent) + len(retried):] == retried
    assert retried == [sent[0]] + ([sent[2]] if not wake else [])   # the same notes
    bg.flush(services)
    assert len(services.posts) == len(sent) + 2 * len(retried)     # never sent again
    bg._outbox[("note", "old")] = {"kind": "note", "services": services, "created": 0.0,
                                   "url": "u", "body": {}, "api_base": "http://x"}
    bg.flush(services)
    assert not bg._outbox                                   # expired entries are dropped


def test_kill_worker_reports_unknown_cleanup_as_unknown(monkeypatch):
    """Review round 9: when cleanup itself fails, _kill_worker never returns an empty
    (= success-looking) result: it returns what is still running, or None."""
    from orcha_cli import notifier_process

    rows = {500: _row(500, 1, 500, "7.0", "python3")}
    monkeypatch.setattr(bg, "_facts_for", lambda row, fresh=False: (None, False))
    monkeypatch.setattr(bg, "_rows", lambda max_age=0.0: dict(rows))
    monkeypatch.setattr(bg, "table", lambda: dict(rows))
    monkeypatch.setattr(bg, "process", lambda pid: rows.get(pid))

    def broken(*a, **k):
        raise RuntimeError("boom")

    monkeypatch.setattr(bg, "sweep", broken)
    proc = _reaped()
    own = bg.Ownership(proc.pid, None, root_start="1.0")
    own.owned = {500: ("7.0", "python3")}
    proc._orcha_bg_ownership = own
    found, still = notifier_process._kill_worker(proc, graceful=True)
    assert found == still == [{"pid": 500, "name": "python3"}]
    rows.clear()
    proc2 = _reaped()
    own2 = bg.Ownership(proc2.pid, None, root_start="1.0")
    own2.owned = {500: ("7.0", "python3")}
    proc2._orcha_bg_ownership = own2
    assert notifier_process._kill_worker(proc2, graceful=True) is None
    assert notifier_process._kill_worker(_reaped(), graceful=True) is None  # never tracked


def _late_supervisor(monkeypatch, rows, late_pid, late_after, on_kill=None, on_mark=None):
    """Synthetic table where ``late_pid`` reads as a supervisor only from its
    ``late_after``-th fresh reading on (an exec between two fresh checks). Every table read
    is a copy, like a real scan. Signals are recorded, never sent; a signalled process
    leaves the table. ``on_mark`` runs once, right after the first marked reading;
    ``on_kill(pid)`` runs after each signal."""
    fresh_reads, sent = {"n": 0}, []

    def facts(row, fresh=False):
        if row.pid == late_pid and fresh:
            fresh_reads["n"] += 1
            marked = fresh_reads["n"] >= late_after
            if marked and on_mark and fresh_reads["n"] == late_after:
                on_mark()
            return (None, marked)
        return (None, False)

    def kill(pid, sig):
        sent.append((pid, sig))
        rows.pop(pid, None)
        if on_kill:
            on_kill(pid)

    monkeypatch.setattr(bg, "_facts_for", facts)
    monkeypatch.setattr(bg, "_rows", lambda max_age=0.0: dict(rows))
    monkeypatch.setattr(bg, "table", lambda: dict(rows))
    monkeypatch.setattr(bg, "process", lambda pid: rows.get(pid))
    monkeypatch.setattr(bg.os, "kill", kill)
    return sent


def test_child_of_a_parent_excluded_at_its_last_check_gets_no_signal(monkeypatch):
    """Review round 4: parent 60 precedes child 61. Both are unmarked at the round-wide
    recheck; 60 execs a supervisor before its own last check. 61 must get no signal."""
    rows = {60: _row(60, 1, 60, "3.0", "python3"), 61: _row(61, 60, 60, "3.5", "python3")}
    sent = _late_supervisor(monkeypatch, rows, late_pid=60, late_after=2)
    own = bg.Ownership(10, None, root_start="1.0")
    own.owned = {60: ("3.0", "python3"), 61: ("3.5", "python3")}  # parent first
    assert bg.stop(own, grace_secs=0.2, kill_secs=0.2, poll_secs=0.05) == []
    assert sent == []
    assert own.excluded == {60: "3.0", 61: "3.5"}


@pytest.mark.parametrize("parent_first", [True, False])
def test_child_stays_protected_when_its_excluded_parent_exits_before_the_next_scan(
        monkeypatch, parent_first):
    """Review round 5: the parent's last check finds a supervisor; before the next table
    read the parent exits and child 61 is reparented to 1. 61 must still get no signal,
    whichever order the owned map lists them in. Repeated three times."""
    for _ in range(3):
        rows = {60: _row(60, 1, 60, "3.0", "python3"), 61: _row(61, 60, 60, "3.5", "python3")}

        def parent_exits(rows=rows):
            rows.pop(60, None)
            rows[61] = _row(61, 1, 60, "3.5", "python3")

        sent = _late_supervisor(monkeypatch, rows, late_pid=60, late_after=2, on_mark=parent_exits)
        own = bg.Ownership(10, None, root_start="1.0")
        pair = [(60, ("3.0", "python3")), (61, ("3.5", "python3"))]
        own.owned = dict(pair if parent_first else pair[::-1])
        assert bg.stop(own) == []
        assert sent == []
        assert (61, "3.5") in own.protected and own.excluded.get(61) == "3.5"


def test_protected_candidate_that_exits_during_cleanup_is_not_reported(monkeypatch):
    """Review round 5: 60 is protected at its fresh check; while cleanup stops 70, 60 exits
    on its own. Only 70 is reported stopped; the waking note does not name 60."""
    rows = {60: _row(60, 1, 60, "3.0", "python3"), 70: _row(70, 1, 70, "4.0", "sleep")}
    sent = _late_supervisor(monkeypatch, rows, late_pid=60, late_after=1,
                            on_kill=lambda pid: rows.pop(60, None))
    proc = _reaped()
    own = bg.Ownership(proc.pid, None, root_start="1.0")
    own.owned = {60: ("3.0", "python3"), 70: ("4.0", "sleep")}
    found, still = comp._stray_background(proc, settle_secs=0.0, known=own)
    assert sent == [(70, signal.SIGTERM)]
    assert 60 not in own.excluded  # pruned: it exited
    assert found == [{"pid": 70, "name": "sleep"}] and still == []
    services = _Services()
    assert bg.report("http://x", _worker(proc), found, services, now=1000.0) is True
    note, = _notes(services)
    assert "`sleep`" in note["body"] and "python3" not in note["body"]


def _reaped():
    proc = subprocess.Popen(["/bin/sh", "-c", "exit 0"], start_new_session=True)
    proc.wait(timeout=10)
    return proc


def test_candidates_protected_during_cleanup_are_not_reported_stopped(monkeypatch):
    """Review round 4: both pre-stop scans count 60 and 61 (cached readings), then the
    fresh check in stop() excludes them. No signal, no label, no waking note."""
    monkeypatch.setattr(comp.notifier_deliverables, "collect_for_worker", lambda *a, **k: None)
    rows = {60: _row(60, 1, 60, "3.0", "python3"), 61: _row(61, 60, 60, "3.5", "python3")}
    sent = _late_supervisor(monkeypatch, rows, late_pid=60, late_after=1)
    proc = _reaped()
    own = bg.Ownership(proc.pid, None, root_start="1.0")
    own.owned = {60: ("3.0", "python3"), 61: ("3.5", "python3")}
    worker = _worker(proc)
    worker["bg_owner"] = own
    monkeypatch.setattr(comp.time, "sleep", lambda s: None)
    services = _Services()
    comp.handle_exited("http://x", "a1", worker, {}, {}, {}, 0, True, services)
    assert sent == []
    (args, kwargs), = services.finished
    assert "kill_reason" not in kwargs
    assert _notes(services) == []


def test_mixed_cleanup_reports_only_what_was_stopped(monkeypatch):
    """One protected candidate (60) and one really stopped (70): only 70 is reported."""
    rows = {60: _row(60, 1, 60, "3.0", "python3"), 70: _row(70, 1, 70, "4.0", "sleep")}
    sent = _late_supervisor(monkeypatch, rows, late_pid=60, late_after=1)
    proc = _reaped()
    own = bg.Ownership(proc.pid, None, root_start="1.0")
    own.owned = {60: ("3.0", "python3"), 70: ("4.0", "sleep")}
    found, still = comp._stray_background(proc, settle_secs=0.0, known=own)
    assert sent == [(70, signal.SIGTERM)]
    assert found == [{"pid": 70, "name": "sleep"}] and still == []
    worker = _worker(proc)
    services = _Services()
    assert bg.report("http://x", worker, found, services, now=1000.0) is True
    note, = _notes(services)
    assert "`sleep`" in note["body"] and "python3" not in note["body"]


# ---- step 4: waiting exit ------------------------------------------------------------------

def test_exit_after_yield_is_labelled_waiting_for_command(monkeypatch):
    monkeypatch.setattr(comp.notifier_deliverables, "collect_for_worker", lambda *a, **k: None)
    proc = subprocess.Popen(["/bin/sh", "-c", "exit 0"], start_new_session=True)
    proc.wait(timeout=10)
    services = _Services(waiting=True)
    comp.handle_exited("http://x", "a1", _worker(proc), {}, {}, {}, 0, True, services)
    (args, kwargs), = services.finished
    assert args[2] == "exited"
    assert json.loads(kwargs["kill_reason"])["cause"] == "waiting_for_command"


@pytest.mark.parametrize("task_id", ["79bf003f-d337-4e5e-90f7-e0b7c8c0923f"])
def test_guidance_tells_both_runtimes_to_yield_and_not_background(tmp_path, task_id):
    text = startup_guidance(str(tmp_path), task_id)
    assert "Never start a long command in the background yourself" in text
    assert "Codex" in text and "run_in_background" in text
    assert f"orcha job --task {task_id} yield" in text
    assert "waiting for command" in text


# ---- step 3: Claude hook -------------------------------------------------------------------

def _guard(monkeypatch, capsys, tool_input, *, headless="1", conversation=None):
    monkeypatch.setenv("ORCHA_HEADLESS_WORKER", headless) if headless else monkeypatch.delenv(
        "ORCHA_HEADLESS_WORKER", raising=False)
    if conversation:
        monkeypatch.setenv("ORCHA_CONVERSATION_WORKER", conversation)
    else:
        monkeypatch.delenv("ORCHA_CONVERSATION_WORKER", raising=False)
    monkeypatch.setattr(cli, "_read_hook_stdin", lambda: {"tool_name": "Bash", "tool_input": tool_input})
    cli.cmd_conv_guard(argparse.Namespace())
    out = capsys.readouterr().out
    return json.loads(out)["hookSpecificOutput"] if out else None


def test_headless_worker_cannot_run_bash_in_background(monkeypatch, capsys):
    hook = _guard(monkeypatch, capsys, {"command": "pytest -q", "run_in_background": True})
    assert hook["permissionDecision"] == "deny"
    assert "orcha job" in hook["permissionDecisionReason"]


@pytest.mark.parametrize("tool_input,headless", [
    ({"command": "pytest -q"}, "1"),                                              # foreground
    ({"command": "orcha job --task t start --key k -- make", "run_in_background": True}, "1"),
    ({"command": "pytest -q", "run_in_background": True}, None),                  # a person's session
])
def test_background_guard_allows(monkeypatch, capsys, tool_input, headless):
    assert _guard(monkeypatch, capsys, tool_input, headless=headless) is None


def test_conversation_rules_still_apply_with_headless_set(monkeypatch, capsys):
    monkeypatch.setenv("ORCHA_HEADLESS_WORKER", "1")
    monkeypatch.setenv("ORCHA_CONVERSATION_WORKER", "1")
    monkeypatch.setattr(cli, "_read_hook_stdin", lambda: {
        "tool_name": "Write", "tool_input": {"file_path": "/repo/x.py"}})
    cli.cmd_conv_guard(argparse.Namespace())
    hook = json.loads(capsys.readouterr().out)["hookSpecificOutput"]
    assert "conversation embodiment" in hook["permissionDecisionReason"]


# ---- step 5: outcome options in the wake message -------------------------------------------

@pytest.mark.parametrize("state,expect", [
    ("completed", "pytest --lf"),
    ("interrupted", "never as a pass"),
    ("exhausted", "longer --max-seconds"),
    ("unknown", "new correction key"),
    (None, "orcha job status"),
])
def test_completion_guidance_names_outcome_and_options(state, expect):
    text = completion_guidance({"job_id": "j1", "outcome_state": state, "outcome_attempt": 1})
    assert "Command j1 ended" in text and expect in text
    assert "A partial result never counts as a pass." in text
    assert "read-only check" in text
    if state:
        assert f"outcome '{state}'" in text


def test_wake_prompt_carries_options_only_for_a_saved_result():
    plain = build_wake_prompt({"alias": "X", "pending_events": 1})
    assert "[saved command result]" not in plain
    woken = build_wake_prompt({"alias": "X", "completion": {
        "job_id": "j1", "outcome_state": "exhausted", "outcome_attempt": 3}})
    assert "[saved command result] Command j1 ended with outcome 'exhausted'." in woken
    assert "wake attempt 3 of 3" in woken
    assert woken.startswith(plain.split("[orcha wake]")[0][:200])  # stable cached prefix


def _worker_with_command(survives):
    code = ("import subprocess,sys;p=subprocess.Popen(['/bin/sleep','120'],"
            f"start_new_session={survives!r});print(p.pid,flush=True);sys.stdin.read()")
    proc = subprocess.Popen([sys.executable, "-c", code], stdin=subprocess.PIPE,
                            stdout=subprocess.PIPE, text=True, start_new_session=True)
    return proc, int(proc.stdout.readline())


def _end(proc, child):
    if proc.poll() is None:
        os.killpg(proc.pid, signal.SIGKILL)
        proc.wait(timeout=5)
    _kill(child)
    proc.stdin.close()
    proc.stdout.close()


class _Outage(_Services):
    """API bookkeeping whose history and note writes can fail independently."""
    HARD_CAP_RESPAWN_MAX = 3
    _last_event_type = staticmethod(lambda path: "tool_start")

    def __init__(self, history_down=True, notes_down=True, **kw):
        super().__init__(**kw)
        from orcha_cli import notifier_process
        self._kill_worker = notifier_process._kill_worker
        self.history_down, self.notes_down = history_down, notes_down
        self.delivered, self.drains = [], []

    def _finish_run(self, *args, **kwargs):
        self.finished.append((args, kwargs))
        return not self.history_down

    def _post_json(self, url, body, *a, **k):
        self.posts.append((url, body))
        if "/messages" in url:
            if self.notes_down:
                return None
            self.delivered.append(body)
        return {"message_id": "m1"}

    def _drain_task_failure(self, *args, **kwargs):
        self.drains.append((args, kwargs))


def _bg_notes(bodies):
    return [b for b in bodies if "background command" in b.get("body", "")]


@pytest.mark.parametrize("survives", [False, True])
def test_note_is_retried_after_history_was_saved(monkeypatch, survives):
    """Review round 13 (1): a workflow checkpoint saves run history but its note POST fails.
    The note stays pending in the outbox (saving history does not drop it), the later exit
    pass adds nothing, and the next reaper pass delivers the same quiet note once. Real
    worker and command processes, real ownership scans and the real _kill_worker."""
    from orcha_cli import notifier_checkpoint as checkpoint
    proc, child = _worker_with_command(survives)
    real_kill = os.kill

    def kill(pid, sig):
        if pid == child and survives:
            raise PermissionError(1, "Operation not permitted")
        return real_kill(pid, sig)
    try:
        worker = _worker(proc)
        worker["workflow"] = True
        assert child in bg.track(worker, max_age=0).owned
        services = _Outage(history_down=False, notes_down=True)
        monkeypatch.setattr(os, "kill", kill)
        monkeypatch.setattr(comp.notifier_deliverables, "collect_for_worker",
                            lambda *a, **k: None)
        checkpoint.checkpoint_and_respawn("http://x", "a1", worker, {}, True, services)
        assert worker.get("workflow_checkpoint_finished")
        (_a, kept), = services.finished
        assert json.loads(kept["kill_reason"])["cause"] == "managed_checkpoint"
        services.notes_down = False
        comp.handle_exited("http://x", "a1", worker, {}, {}, {}, 100, True, services)
        assert _bg_notes(services.delivered) == []
        bg.flush(services)
        notes = _bg_notes(services.delivered)
        assert len(notes) == 1 and notes[0]["system_notice"] is True
        assert ("Do not start it again while it runs" in notes[0]["body"]) == survives
        assert not bg._outbox
    finally:
        monkeypatch.setattr(os, "kill", real_kill)
        _end(proc, child)


@pytest.mark.parametrize("path", ["human_stop", "authority_loss", "watchdog"])
@pytest.mark.parametrize("survives", [False, True])
def test_pending_writes_outlive_a_retired_worker(monkeypatch, path, survives):
    """Review round 13 (2): a human stop, lost authority and the watchdog retire the worker
    even when the API is down. The history and the quiet note stay in the outbox, so the
    next reaper pass saves both under the stop's own cause, once. The note stays quiet (it
    never restarts the task). Real processes, ownership scans, signals and retirement."""
    from orcha_cli import notifier_reaper_watchdog as watchdog
    from orcha_cli.notifier_worktree_facade import _retire_headless
    proc, child = _worker_with_command(survives)
    real_kill = os.kill

    def kill(pid, sig):
        if pid == child and survives:
            raise PermissionError(1, "Operation not permitted")
        return real_kill(pid, sig)
    try:
        worker = _worker(proc)
        worker["last_progress_ts"] = 1.0
        live = {"a1": worker}
        assert child in bg.track(worker, max_age=0).owned
        services = _Outage()
        services._retire_headless = lambda api, lw, aid: lw.pop(aid, None)
        monkeypatch.setattr(os, "kill", kill)
        if path == "watchdog":
            watchdog.kill_stalled("http://x", "a1", worker, live, 30, 100, True, False, False,
                                  "codex", services)
            cause = "stalled"
        else:
            cause = "human_stop" if path == "human_stop" else "managed_authority_lost"
            comp.stop_worker("http://x", "a1", worker, live, True, services, cause=cause)
        assert live == {}                                    # retired despite the outage
        assert sorted(k[0] for k in bg._outbox) == ["history", "note"]
        services.history_down = services.notes_down = False
        bg.flush(services)
        assert not bg._outbox
        (_a1, failed), (_a2, kept) = services.finished
        assert failed == kept                                # the same history, retried
        reason = json.loads(kept["kill_reason"])
        assert reason["cause"] == cause
        assert reason["background_commands"] == ["sleep"]
        assert ("background_commands_still_running" in reason) == survives
        notes = _bg_notes(services.delivered)
        assert len(notes) == 1 and notes[0]["system_notice"] is True
        bg.flush(services)
        assert len(services.finished) == 2 and len(_bg_notes(services.delivered)) == 1
        assert _retire_headless is not None
    finally:
        monkeypatch.setattr(os, "kill", real_kill)
        _end(proc, child)


@pytest.mark.parametrize("runtime", ["codex", "claude", "gemini"])
def test_pending_checkpoint_keeps_its_cause_on_a_codex_retry(monkeypatch, runtime):
    """Review round 13 (3): a workflow checkpoint stops a Codex worker and its history write
    fails. The next exit pass finalizes it as the checkpoint (status killed, cause
    managed_checkpoint, quiet note), never as an unexpected Codex failure (no failure drain,
    no failure note). Real worker and command processes and the real _kill_worker."""
    from orcha_cli import notifier_checkpoint as checkpoint
    proc, child = _worker_with_command(False)
    try:
        worker = _worker(proc)
        worker["workflow"] = True
        worker["respawn_ctx"]["model_runtime"] = runtime
        assert child in bg.track(worker, max_age=0).owned
        services = _Outage(history_down=True, notes_down=False)
        services._normalize_runtime = lambda r: r
        services._codex_exit_status = lambda log, rc: "failed"   # a signal exit, no result
        monkeypatch.setattr(comp.notifier_deliverables, "collect_for_worker",
                            lambda *a, **k: None)
        checkpoint.checkpoint_and_respawn("http://x", "a1", worker, {}, True, services)
        assert not worker.get("workflow_checkpoint_finished")
        services.history_down = False
        comp.handle_exited("http://x", "a1", worker, {}, {}, {}, 100, True, services)
        assert services.drains == []                         # never the failure drain
        (_a1, _f), (args, kept) = services.finished
        assert args[2] == "killed"
        reason = json.loads(kept["kill_reason"])
        assert reason["cause"] == "managed_checkpoint"
        assert reason["background_commands"] == ["sleep"]
        notes = _bg_notes(services.delivered)
        assert len(notes) == 1 and notes[0]["system_notice"] is True
        assert "bg_pending_status" not in worker and "bg_pending_reason" not in worker
    finally:
        _end(proc, child)


# ---- review round 14 -----------------------------------------------------------------------

@pytest.mark.parametrize("status, lingering", [
    ("failed", False), ("rate_limited", False), ("failed", True)])
def test_failed_codex_exit_retries_its_history_without_a_second_drain(monkeypatch, status,
                                                                     lingering):
    """Review round 14 (3): a task-bound Codex exit classified failed or rate_limited takes
    the real failure drain, which retires the worker. When its run-history write fails, the
    outbox keeps that exact write; the next reaper pass saves it once, and never drains or
    counts the failure again. Covers the ordinary exit and the lingering-worker reap."""
    from orcha_cli import notifier_reaper_watchdog as watchdog
    from orcha_cli import notifier_process
    from orcha_cli import notifier_worker_results as results

    monkeypatch.setattr(comp.notifier_deliverables, "collect_for_worker", lambda *a, **k: None)
    monkeypatch.setattr(results.notifier_managed_jobs, "prepare", lambda *a, **k: None)
    rows = {500: _row(500, 1, 500, "7.0", "python3")}

    real_kill = os.kill

    def kill(pid, sig):
        if pid not in rows:
            return real_kill(pid, sig)   # the real worker process
        rows.pop(pid, None)

    monkeypatch.setattr(bg, "_facts_for", lambda row, fresh=False: (None, False))
    monkeypatch.setattr(bg, "_rows", lambda max_age=0.0: dict(rows))
    monkeypatch.setattr(bg, "table", lambda: dict(rows))
    monkeypatch.setattr(bg, "process", lambda pid: rows.get(pid))
    monkeypatch.setattr(bg.os, "kill", kill)
    real_sweep = bg.sweep
    monkeypatch.setattr(bg, "sweep", lambda own, settle_secs=0.05, **kw: real_sweep(
        own, 0.05, grace_secs=0.3, kill_secs=0.3))

    class Services(_Services):
        FAILED_DRAIN_MAX = 3
        RATE_LIMIT_DEFAULT_BACKOFF_SECS = 60.0
        RUNTIME_CODEX = "codex"
        history_down = True
        drains = 0

        def _finish_run(self, *args, **kwargs):
            self.finished.append((args, kwargs))
            return not self.history_down

        @staticmethod
        def _normalize_runtime(r):
            return "codex"

        @staticmethod
        def _codex_exit_status(log_path, returncode):
            return status

        @staticmethod
        def _parse_rate_limit_reset(log_path):
            return 120.0

        GRACEFUL_EXIT_SECS = 0
        _kill_worker = staticmethod(notifier_process._kill_worker)

        @staticmethod
        def _terminal_status(log_path, runtime=None):
            return "error"

        def _drain_task_failure(self, api_base, worker, aid, task_id, status, returncode, diff,
                                *, w_lane, **kwargs):
            self.drains += 1
            results.drain_task_failure(api_base, worker, aid, task_id, status, returncode, diff,
                                       lane=w_lane, services=self, **kwargs)

    # A lingering worker is still running when it is reaped; an ordinary one has exited.
    proc = (subprocess.Popen(["/bin/sh", "-c", "read x"], stdin=subprocess.PIPE,
                             start_new_session=True) if lingering else _reaped())
    own = bg.Ownership(proc.pid, None, root_start="1.0")
    own.owned = {500: ("7.0", "python3")}
    proc._orcha_bg_ownership = own
    worker = _worker(proc)
    worker["respawn_ctx"]["model_runtime"] = "codex"
    worker["bg_owner"] = own
    services = Services()
    failed_drains, live = {}, {"a1": worker}
    retired = []
    services._retire_headless = lambda api, lw, aid: retired.append(lw.pop(aid, None))
    if lingering:
        worker["result_seen_ts"] = 0.0
        try:
            assert watchdog.handle_terminal_result("http://x", "a1", worker, live,
                                                   failed_drains, {}, 1000.0, True, "codex",
                                                   services)
            assert proc.poll() is not None
        finally:
            if proc.poll() is None:
                proc.kill()
                proc.wait(timeout=5)
            proc.stdin.close()
    else:
        comp.handle_exited("http://x", "a1", worker, live, failed_drains, {}, 1000.0, True,
                           services)
    assert retired and live == {}                            # retired despite the outage
    assert services.drains == 1 and failed_drains == {("a1", "t1"): 1}
    assert [k[0] for k in bg._outbox] == ["history"]
    services.history_down = False
    bg.flush(services)
    bg.flush(services)
    (a1, first), (a2, retried) = services.finished           # the same write, once more
    assert (a1, first) == (a2, retried) and a2[2] == status
    reason = json.loads(retried["kill_reason"])
    assert reason["cause"] == status and reason["background_commands"] == ["python3"]
    assert services.drains == 1 and failed_drains == {("a1", "t1"): 1}
    assert not bg._outbox


class _ApiTransport:
    """The notifier's note transport against the real task-message API. ``losses`` replies
    are lost: ``before`` the request reaches the API, or ``after`` it was committed."""

    def __init__(self, mode="ok", losses=1):
        from fastapi.testclient import TestClient
        from portal_backend.application import app
        self.client, self.mode, self.losses = TestClient(app), mode, losses

    def _post_json(self, url, body):
        drop = self.losses > 0
        self.losses -= int(drop)
        if drop and self.mode == "before":
            return None
        response = self.client.post(url, json=body)
        assert response.status_code == 201, response.text
        return None if drop and self.mode == "after" else response.json()


def _messages_and_wakes(db, tid, aid):
    return (len(db.execute("SELECT id FROM task_messages WHERE task_id=%s", (tid,))),
            len(db.execute("SELECT id FROM agent_events WHERE event_key=%s "
                           "AND event_name='task_message'", (aid,))))


async def _assigned_task(make_agent, make_task):
    aid = (await make_agent("Worker"))["agent_id"]
    tid = (await make_task("Background note target", "done", assignee_alias="Worker"))["id"]
    return aid, tid


def _run(tid):
    return {"run_id": str(uuid.uuid4()), "respawn_ctx": {"task_id": tid}}


@pytest.mark.parametrize("wake", [False, True])
@pytest.mark.parametrize("mode", ["before", "after"])
async def test_a_lost_reply_never_repeats_a_note_or_a_wake(make_agent, make_task, db, wake,
                                                           mode):
    """Review round 14 (1), adapted from the reviewer's probe: two replies are lost, before
    the API or after it committed the note. The waking note carries a server-recognized
    wake_notice_key, so the retries return the first message: one note, and one wake only
    when the note was a waking one."""
    aid, tid = await _assigned_task(make_agent, make_task)
    transport = _ApiTransport(mode, losses=2)
    bg.report("http://test", _run(tid), [{"pid": 500, "name": "sleep"}], transport, wake=wake)
    for _ in range(3):
        bg.flush(transport)
    assert _messages_and_wakes(db, tid, aid) == (1, int(wake))
    assert not bg._outbox


@pytest.mark.parametrize("mode", ["ok", "before"])
async def test_a_delayed_waking_note_keeps_the_wake_window(make_agent, make_task, db, mode):
    """Review round 14 (2): a waking note delivered late by the outbox still opens the wake
    window, so another worker's note for the task right after it is quiet."""
    aid, tid = await _assigned_task(make_agent, make_task)
    transport = _ApiTransport(mode)
    bg.report("http://test", _run(tid), [{"pid": 500, "name": "sleep"}], transport)
    bg.flush(transport)
    bg.report("http://test", _run(tid), [{"pid": 501, "name": "sleep"}], transport)
    assert _messages_and_wakes(db, tid, aid) == (2, 1)


@pytest.mark.parametrize("queued", [1, 2])
async def test_notes_queued_in_an_outage_wake_the_task_once(make_agent, make_task, db, queued):
    """Review round 14 (2): notes queued for one task during an outage are delivered in one
    flush and wake the task once; the first keeps its identity, later ones are quiet."""
    aid, tid = await _assigned_task(make_agent, make_task)
    transport = _ApiTransport("before", losses=queued)
    for n in range(queued):
        bg.report("http://test", _run(tid), [{"pid": 500 + n, "name": "sleep"}], transport)
    bg.flush(transport)
    assert _messages_and_wakes(db, tid, aid) == (queued, 1)


async def test_wake_notice_key_contract(client, make_agent, make_task, db):
    """Review round 14 (1): the key is in the generated contract; it needs an anonymous waking
    note without attachments, and one key never stands for different content."""
    schema = (await client.get("/openapi.json")).json()
    field = schema["components"]["schemas"]["TaskMessage"]["properties"]["wake_notice_key"]
    assert any(part.get("format") == "uuid" for part in field["anyOf"])
    aid, tid = await _assigned_task(make_agent, make_task)
    url = f"/api/tasks/{tid}/messages"
    body = {"body": "A background command was stopped.", "wake_notice_key": str(uuid.uuid4())}
    first = await client.post(url, json=body)
    again = await client.post(url, json=body)
    assert first.status_code == 201 and again.json()["deduplicated"]
    assert again.json()["message_id"] == first.json()["message_id"]
    assert _messages_and_wakes(db, tid, aid) == (1, 1)
    assert (await client.post(url, json={**body, "body": "Changed"})).status_code == 409
    assert (await client.post(url, json={**body, "system_notice": True})).status_code == 422
    assert (await client.post(url, json={**body, "author_agent_id": aid})).status_code == 422


@pytest.mark.parametrize("status,wakes", [
    ("in_progress", 1), ("needs_verification", 0), ("completed", 0), ("cancelled", 0)])
async def test_waking_note_never_starts_an_agent_on_handed_over_work(
        client, make_agent, make_task, db, status, wakes):
    """Main's Send to QA holds a finished task at needs_verification while QA tests it. A note
    about a leftover command is saved then, but it starts no agent."""
    aid, tid = await _assigned_task(make_agent, make_task)
    db.execute("UPDATE tasks SET status=%s, result=%s WHERE id=%s",
               (status, json.dumps({"by_agent_id": aid, "result": "done"}), tid))
    bg.report("http://test", _run(tid), [{"pid": 500, "name": "sleep"}], _ApiTransport())
    assert _messages_and_wakes(db, tid, aid) == (1, wakes)


@pytest.mark.parametrize("mode", ["ok", "before"])
async def test_a_note_that_wakes_nobody_does_not_use_the_wake(make_agent, make_task, db, mode):
    """Review round 16 (3): a note on a handed-over task wakes nobody. When a person sends the
    task back, the next note must still wake it, also when the first came from the outbox."""
    aid, tid = await _assigned_task(make_agent, make_task)
    db.execute("UPDATE tasks SET status='needs_verification', result=%s WHERE id=%s",
               (json.dumps({"by_agent_id": aid, "result": "done"}), tid))
    transport = _ApiTransport(mode)
    assert not bg.report("http://test", _run(tid), [{"pid": 500, "name": "sleep"}], transport)
    bg.flush(transport)
    assert _messages_and_wakes(db, tid, aid) == (1, 0)
    db.execute("UPDATE tasks SET status='in_progress' WHERE id=%s", (tid,))
    assert bg.report("http://test", _run(tid), [{"pid": 501, "name": "pytest"}], transport)
    bg.report("http://test", _run(tid), [{"pid": 502, "name": "pytest"}], transport)
    assert _messages_and_wakes(db, tid, aid) == (3, 1)


# ---- risks from newer main: shared device tools, Orcha's own services, Gemini workers -------

@pytest.mark.parametrize("argv,shared", [
    (["adb", "-L", "tcp:5037", "fork-server", "server", "--reply-fd", "4"], True),
    (["/sdk/platform-tools/adb", "nodaemon", "server"], True),
    (["adb", "logcat"], False),
    (["/sdk/emulator/emulator", "-avd", "Pixel_7"], True),
    (["/sdk/emulator/emulator", "@Pixel_7"], True),
    (["./emulator", "rom.bin"], False),
    (["/sdk/emulator/qemu/darwin-aarch64/qemu-system-aarch64-headless", "-avd", "Pixel_7"], True),
    (["/sdk/emulator/netsimd", "--host-dns=192.0.2.1"], True),
    (["/sdk/emulator/crashpad_handler", "--no-rate-limit"], True),
    (["/app/Frameworks/crashpad_handler", "--no-rate-limit"], False),
    (["/opt/homebrew/bin/idb_companion", "--udid", "U", "--grpc-domain-sock",
      "/tmp/idb/U_companion.sock"], True),
    (["idb_companion", "--udid", "U", "--grpc-port", "10882"], False),
    (["python3", "-m", "orcha_cli", "serve", "--project-dir", "/p"], True),
    (["python3", "/bin/orcha", "notifier", "--quiet"], True),
    (["python3", "/bin/orcha", "terminal-bridge", "--quiet"], True),
    (["python3", "-m", "orcha_cli.qa.browser_setup", "run"], True),
    (["python3", "-m", "orcha_cli", "portal"], False),
    (["python3", "-m", "pytest", "tests"], False),
    (["agy", "-p", "how do org.gradle.launcher.daemon and orcha_cli.job_supervisor work?"], False),
    (["java", "-cp", "x.jar", "org.gradle.launcher.daemon.bootstrap.GradleDaemon", "8.9"], True),
])
def test_shared_programs_are_left_running(monkeypatch, argv, shared):
    monkeypatch.setattr(bg, "_args_env", lambda pid: (argv, [f"{bg.OWNER_ENV}=abc"]))
    bg._facts.clear()
    assert bg._facts_for(_row(70, 1, 70, "3.0", "x")) == ("abc", shared)
    own = bg.Ownership(10, "abc", root_start="1.0")
    assert bool(own.refresh({70: _row(70, 1, 70, "3.0", "x")}).live()) is not shared


def test_shared_device_service_with_its_children_survives_the_worker():
    """Real processes: a stand-in for an emulator (by argv) that the worker started, with a
    child of its own, lives on; the worker's plain command beside it is stopped."""
    from orcha_cli.notifier_process import _kill_worker
    fake = "qemu-system-aarch64-headless"
    inner = "/bin/sleep 60 >/dev/null & echo $!; wait"
    code = ("import subprocess,sys;"
            f"e=subprocess.Popen([{fake!r},'-c',{inner!r}],executable='/bin/bash',"
            "stdout=subprocess.PIPE,text=True,start_new_session=True);"
            "c=e.stdout.readline().strip();"
            "p=subprocess.Popen(['/bin/sleep','60'],start_new_session=True);"
            "print(e.pid,c,p.pid,flush=True);sys.stdin.read()")
    owner = bg.new_owner_value()
    proc = subprocess.Popen([sys.executable, "-c", code], stdin=subprocess.PIPE,
                            stdout=subprocess.PIPE, text=True, start_new_session=True,
                            env={**os.environ, bg.OWNER_ENV: owner})
    proc._orcha_bg_owner = owner
    emulator, child, plain = (int(x) for x in proc.stdout.readline().split())
    try:
        bg._facts.clear()
        bg.track({"proc": proc}, max_age=0)
        found, still = _kill_worker(proc, graceful=True, grace_secs=2)
        assert [r["pid"] for r in found] == [plain] and still == []
        assert _wait_gone(plain) and _alive(emulator) and _alive(child)
    finally:
        for pid in (emulator, child, plain):
            _kill(pid)
        proc.stdin.close()
        proc.stdout.close()


@pytest.mark.parametrize("with_command", [False, True])
def test_gemini_cli_child_is_the_worker_not_a_background_command(tmp_path, with_command):
    """The agy bridge (real) starts the CLI as its child. When that child ignores the stop
    signal, the bridge is killed first and the child is left alone: it is stopped, and only a
    command it started itself is reported."""
    from orcha_cli import agy_bridge
    from orcha_cli.notifier_process import _kill_worker
    pids = tmp_path / "pids"
    cli_file = tmp_path / "agy"
    cli_file.write_text(
        f"#!{sys.executable}\n"
        "import os,pathlib,signal,subprocess,time\n"
        "signal.signal(signal.SIGTERM, signal.SIG_IGN)\n"
        f"c = subprocess.Popen(['/bin/sleep','60'], start_new_session=True).pid if {with_command} else 0\n"
        f"t = pathlib.Path({str(pids)!r} + '.new')\n"
        "t.write_text(f'{os.getpid()} {c}')\n"
        f"t.rename({str(pids)!r})\n"
        "time.sleep(60)\n")
    cli_file.chmod(0o755)
    owner = bg.new_owner_value()
    # the prompt names a shared daemon: that must not protect the CLI or what it started
    argv = [sys.executable, "-I", agy_bridge.__file__, "--", str(cli_file), "-p",
            "Fix how org.gradle.launcher.daemon starts", "--output-format", "stream-json"]
    proc = subprocess.Popen(argv, stdout=subprocess.DEVNULL, start_new_session=True,
                            env={**os.environ, bg.OWNER_ENV: owner})
    proc._orcha_bg_owner = owner
    child = command = None
    try:
        deadline = time.time() + 10
        while not pids.exists() and time.time() < deadline:
            time.sleep(0.05)
        child, command = (int(x) for x in pids.read_text().split())
        bg._facts.clear()
        own = bg.track({"proc": proc}, max_age=0)
        assert child in own.owned and child not in [r["pid"] for r in own.live()]
        found, still = _kill_worker(proc, graceful=True, grace_secs=0.5)
        assert [r["pid"] for r in found] == ([command] if with_command else []) and still == []
        assert _wait_gone(child) and (not command or _wait_gone(command))
    finally:
        for pid in (child, command):
            if pid:
                _kill(pid)
        if proc.poll() is None:
            proc.kill()
            proc.wait()


@pytest.mark.parametrize("ending", ["forced", "forced_ignores_sigterm", "bridge_dies"])
def test_helper_of_an_orphaned_gemini_cli_is_not_a_background_command(tmp_path, ending):
    """Review round 16 (2): an MCP server ends when its client closes the pipe. The CLI that
    lost its parent is therefore stopped first, and its helper is not reported."""
    from orcha_cli import agy_bridge
    from orcha_cli import notifier_reaper_completion as completion
    from orcha_cli.notifier_process import _kill_worker
    pids, cli_file = tmp_path / "pids", tmp_path / "agy"
    ignore = "signal.signal(signal.SIGTERM, signal.SIG_IGN)" if "ignores" in ending else ""
    cli_file.write_text(
        f"#!{sys.executable}\n"
        "import os,pathlib,signal,subprocess,sys,time\n"
        f"{ignore}\n"
        "h = subprocess.Popen([sys.executable,'-c','import sys; sys.stdin.read()'],"
        " stdin=subprocess.PIPE).pid\n"
        f"t = pathlib.Path({str(pids)!r} + '.new')\n"
        "t.write_text(f'{os.getpid()} {h}')\n"
        f"t.rename({str(pids)!r})\n"
        "time.sleep(60)\n")
    cli_file.chmod(0o755)
    owner = bg.new_owner_value()
    argv = [sys.executable, "-I", agy_bridge.__file__, "--", str(cli_file), "-p",
            "Fix the thing now", "--output-format", "stream-json"]
    proc = subprocess.Popen(argv, stdout=subprocess.DEVNULL, start_new_session=True,
                            env={**os.environ, bg.OWNER_ENV: owner})
    proc._orcha_bg_owner = owner
    child = helper = None
    try:
        deadline = time.time() + 10
        while not pids.exists() and time.time() < deadline:
            time.sleep(0.05)
        child, helper = (int(x) for x in pids.read_text().split())
        bg._facts.clear()
        own = bg.track({"proc": proc}, max_age=0)
        assert child in own.owned and helper in own.owned
        if ending == "bridge_dies":
            proc.kill()
            proc.wait()
            result = completion._stray_background(proc, known=own)
        else:
            result = _kill_worker(proc, graceful=True, grace_secs=0.5)
        assert tuple(result) == ([], [])
        assert _wait_gone(child) and _wait_gone(helper)
    finally:
        for pid in (child, helper):
            if pid:
                _kill(pid)
        if proc.poll() is None:
            proc.kill()
            proc.wait()


def test_same_cli_needs_the_workers_own_arguments():
    root = ["node", "/bin/gemini", "-p", "a long prompt", "-o", "stream-json"]
    again = ["node", "--max-old-space-size=8192", "/bin/gemini", *root[2:]]
    assert bg._same_cli(root, again)
    assert not bg._same_cli(root, ["node", "server.js", "-o", "stream-json"])
    assert not bg._same_cli(root, ["/bin/sh", "-c", "npm test"])
    assert not bg._same_cli(None, again)
