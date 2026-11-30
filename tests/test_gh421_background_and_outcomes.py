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
    yield
    bg._last_wake.clear()


def _alive(pid):
    try:
        os.kill(pid, 0)
    except ProcessLookupError:
        return False
    # a zombie child of this test still answers kill(0); ask ps
    out = subprocess.run(["ps", "-o", "stat=", "-p", str(pid)], capture_output=True, text=True).stdout
    return bool(out.strip()) and not out.strip().startswith("Z")


def _worker_that_backgrounds(seconds=30):
    """A fake worker: own session (like a real one), starts `sleep` with `&`, then exits."""
    proc = subprocess.Popen(
        ["/bin/sh", "-c", f"sleep {seconds} >/dev/null 2>&1 & echo $!"],
        stdout=subprocess.PIPE, text=True, start_new_session=True,
    )
    child = int(proc.stdout.readline().strip())
    proc.wait(timeout=10)
    proc.stdout.close()
    return proc, child


# ---- step 1: detection (pure) -------------------------------------------------------------

def test_find_lists_only_the_exited_leaders_group_by_executable_name():
    rows = [(500, 400, "/bin/sleep"), (501, 400, "/usr/bin/python3"), (600, 600, "/bin/zsh"),
            (700, 1, "launchd")]
    assert bg.find(400, rows=rows) == [{"pid": 500, "name": "sleep"}, {"pid": 501, "name": "python3"}]
    assert bg.names(bg.find(400, rows=rows)) == "`sleep`, `python3`"


def test_find_refuses_a_group_whose_leader_is_alive():
    """Leader alive = still running worker, or a reused pid: never report or stop it."""
    rows = [(400, 400, "/bin/zsh"), (500, 400, "/bin/sleep")]
    assert bg.find(400, rows=rows) == []
    assert bg.find(1, rows=[(5, 1, "x")]) == [] and bg.find(None) == []


def test_native_background_command_outlives_its_worker_unsupervised():
    """The gap the plan names: `&` in a worker survives the worker's own exit, in its group."""
    proc, child = _worker_that_backgrounds()
    try:
        assert proc.returncode == 0
        assert _alive(child)
        assert [r["pid"] for r in bg.find(proc.pid)] == [child]
        bg.stop_group(proc.pid, grace_secs=2)
        deadline = time.time() + 5
        while _alive(child) and time.time() < deadline:
            time.sleep(0.1)
        assert not _alive(child)
        assert bg.find(proc.pid) == []
    finally:
        try:
            os.kill(child, signal.SIGKILL)
        except ProcessLookupError:
            pass


def test_tree_walk_skips_orcha_job_supervisor_subtrees():
    tree = [(10, 1, "claude -p"), (11, 10, "/bin/zsh -c x"), (12, 11, "sleep 300"),
            (13, 10, "python -m orcha_cli.job_supervisor"), (14, 13, "pytest -q"),
            (20, 1, "unrelated")]
    names = [(11, 11, "/bin/zsh"), (12, 11, "/bin/sleep"), (13, 13, "/usr/bin/python3"),
             (14, 14, "/usr/bin/pytest"), (20, 20, "x")]
    assert bg.descendants(10, tree_rows=tree, name_rows=names) == {11: "zsh", 12: "sleep"}


def test_find_known_needs_same_name_and_skips_the_worker_group():
    known = {11: "zsh", 12: "sleep", 13: "sleep"}
    rows = [(11, 11, "/bin/zsh"), (12, 11, "/usr/bin/python3"), (13, 400, "/bin/sleep")]
    # 12 reused by another program; 13 is in the worker group (find() reports it)
    assert bg.find_known(known, pgid=400, rows=rows) == [{"pid": 11, "name": "zsh", "pgid": 11}]
    assert bg.find_known({}, pgid=400, rows=rows) == []


def test_background_command_in_its_own_session_is_found_from_the_snapshot():
    """Claude Code runs its Bash shells in a NEW session: the group check alone misses them."""
    code = ("import subprocess,sys;"
            "p=subprocess.Popen(['sleep','30'],start_new_session=True);"
            "print(p.pid,flush=True);sys.stdin.readline()")
    proc = subprocess.Popen([sys.executable, "-c", code], stdin=subprocess.PIPE,
                            stdout=subprocess.PIPE, text=True, start_new_session=True)
    child = int(proc.stdout.readline().strip())
    try:
        worker = {"proc": proc}
        bg.snapshot(worker, now=1000.0)
        assert worker["bg_snapshot"].get(child) == "sleep"
        proc.stdin.close()
        proc.wait(timeout=10)
        proc.stdout.close()
        assert _alive(child) and bg.find(proc.pid) == []  # escaped the worker group
        found = comp._stray_background(proc, settle_secs=0.1, known=worker["bg_snapshot"])
        assert [(r["pid"], r["name"]) for r in found] == [(child, "sleep")]
        deadline = time.time() + 5
        while _alive(child) and time.time() < deadline:
            time.sleep(0.1)
        assert not _alive(child)
    finally:
        try:
            os.kill(child, signal.SIGKILL)
        except ProcessLookupError:
            pass


def test_kill_worker_also_stops_a_snapshot_command_in_its_own_session():
    """Stop / rollover / watchdog kills signal the worker group; an escaped command must die too."""
    from orcha_cli.notifier_process import _kill_worker
    code = ("import subprocess,sys,time;"
            "p=subprocess.Popen(['sleep','30'],start_new_session=True);"
            "print(p.pid,flush=True);time.sleep(60)")
    proc = subprocess.Popen([sys.executable, "-c", code], stdout=subprocess.PIPE, text=True,
                            start_new_session=True)
    child = int(proc.stdout.readline().strip())
    try:
        bg.snapshot({"proc": proc}, now=1000.0)
        _kill_worker(proc, graceful=True, grace_secs=2)
        proc.stdout.close()
        deadline = time.time() + 6
        while _alive(child) and time.time() < deadline:
            time.sleep(0.1)
        assert proc.returncode is not None and not _alive(child)
    finally:
        try:
            os.kill(child, signal.SIGKILL)
        except ProcessLookupError:
            pass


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
    proc, child = _worker_that_backgrounds()
    try:
        services = _Services()
        comp.handle_exited("http://x", "a1", _worker(proc), {}, {}, {}, 0, True, services)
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
        proc2, child2 = _worker_that_backgrounds()
        services2 = _Services()
        comp.handle_exited("http://x", "a1", _worker(proc2), {}, {}, {}, 0, True, services2)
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
    """Only a real reaped Popen leader owns a group; a stand-in pid is never signalled."""
    monkeypatch.setattr(bg, "find", lambda *a, **k: pytest.fail("must not scan"))

    class Proc:
        returncode = 0
        pid = os.getpid()

    assert comp._stray_background(Proc()) == []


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
