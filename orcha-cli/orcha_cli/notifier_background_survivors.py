"""GH #421: find and report background commands a worker left in its process group.

A worker runs in its own session (start_new_session=True, pgid == worker pid). A command
the worker put in the background by itself (Claude "run in background", a Codex background
terminal, ``&`` or ``nohup``) stays in that group. Orcha does not supervise it: no saved
result, no wake when it ends, and the group is stopped with the worker. ``orcha job start``
supervisors use their own session (job_executor / job_supervisor start_new_session=True), so
they are never in the worker's group and are never reported here.

Some runtimes start their shells in a NEW session (Claude Code's Bash tool does), so a
background command can also escape the worker's group. The reaper therefore keeps a
periodic snapshot of the live worker's descendant tree (``snapshot``); after the worker
exits, snapshot entries that still run with the same executable name are reported too.
The tree walk skips ``orcha job`` supervisor subtrees.

This module only finds, stops and reports those stray processes. It never posts raw command
lines (they can hold secrets); a task note names the executables only.
"""

from __future__ import annotations

import os
import signal
import subprocess
import time
import uuid

CAUSE = "background_command_stopped_with_worker"
# One waking note per task in this window; later notes are quiet system notices.
WAKE_WINDOW_SECS = 6 * 3600
_MAX_NAMES = 5
_last_wake: dict = {}


def _ps_rows():
    try:
        out = subprocess.run(
            ["ps", "-A", "-o", "pid=,pgid=,comm="],
            capture_output=True, text=True, timeout=5,
        ).stdout
    except (OSError, subprocess.SubprocessError):
        return []
    rows = []
    for line in out.splitlines():
        parts = line.split(None, 2)
        if len(parts) < 3:
            continue
        try:
            rows.append((int(parts[0]), int(parts[1]), parts[2].strip()))
        except ValueError:
            continue
    return rows


SNAPSHOT_EVERY_SECS = 20
_SUPERVISOR_MARKERS = ("orcha_cli.job_supervisor", "orcha_cli.job_executor")


def _tree_rows():
    """``[(pid, ppid, args)]`` for every process; args are matched locally, never posted."""
    try:
        out = subprocess.run(
            ["ps", "-A", "-o", "pid=,ppid=,args="],
            capture_output=True, text=True, timeout=5,
        ).stdout
    except (OSError, subprocess.SubprocessError):
        return []
    rows = []
    for line in out.splitlines():
        parts = line.split(None, 2)
        if len(parts) < 2:
            continue
        try:
            rows.append((int(parts[0]), int(parts[1]), parts[2].strip() if len(parts) > 2 else ""))
        except ValueError:
            continue
    return rows


def descendants(root, tree_rows=None, name_rows=None):
    """``{pid: executable-name}`` for every live descendant of ``root``.

    The subtree under an ``orcha job`` supervisor is skipped: Orcha supervises it."""
    try:
        root = int(root)
    except (TypeError, ValueError):
        return {}
    tree = _tree_rows() if tree_rows is None else tree_rows
    children: dict = {}
    args_of = {}
    for pid, ppid, args in tree:
        children.setdefault(ppid, []).append(pid)
        args_of[pid] = args
    names_of = {pid: comm for pid, _g, comm in (_ps_rows() if name_rows is None else name_rows)}
    found = {}
    stack = list(children.get(root, []))
    while stack:
        pid = stack.pop()
        if pid in found or pid == root or pid == os.getpid():
            continue
        if any(m in args_of.get(pid, "") for m in _SUPERVISOR_MARKERS):
            continue
        found[pid] = os.path.basename(names_of.get(pid, "")) or "process"
        stack.extend(children.get(pid, []))
    return found


def snapshot(worker, now=None) -> None:
    """Refresh ``worker['bg_snapshot']`` at most every ``SNAPSHOT_EVERY_SECS`` (live worker)."""
    proc = worker.get("proc")
    pid = getattr(proc, "pid", None)
    if not isinstance(proc, subprocess.Popen) or proc.returncode is not None or not pid:
        return
    now = time.time() if now is None else now
    if now - worker.get("bg_snapshot_at", 0) < SNAPSHOT_EVERY_SECS:
        return
    worker["bg_snapshot_at"] = now
    try:
        worker["bg_snapshot"] = descendants(pid)
        proc._orcha_bg_snapshot = worker["bg_snapshot"]  # read by notifier_process._kill_worker
    except Exception:
        pass


def find_known(known, pgid=None, rows=None):
    """Snapshot entries outside group ``pgid`` that still run with the same executable name."""
    if not known:
        return []
    live = {pid: (group, os.path.basename(comm)) for pid, group, comm in (_ps_rows() if rows is None else rows)}
    found = []
    for pid, name in sorted(known.items()):
        row = live.get(int(pid))
        if row is None or row[1] != name or pid == os.getpid():
            continue
        if pgid is not None and row[0] == int(pgid):
            continue  # find() already reports the worker's own group
        found.append({"pid": int(pid), "name": name, "pgid": row[0]})
    return found


def stop_known(found, grace_secs=3.0) -> None:
    """Stop escaped survivors: their own group when they lead it, else the single process."""
    targets = []
    for row in found:
        pid, group = row["pid"], row.get("pgid")
        lead = group == pid and group not in (0, 1, os.getpgid(0))
        targets.append((pid, lead))
    for sig in (signal.SIGTERM, signal.SIGKILL):
        for pid, lead in targets:
            try:
                (os.killpg if lead else os.kill)(pid, sig)
            except (ProcessLookupError, PermissionError, OSError):
                pass
        if sig == signal.SIGTERM:
            deadline = time.time() + grace_secs
            while time.time() < deadline:
                if not any(_alive(pid) for pid, _ in targets):
                    return
                time.sleep(0.2)


def _alive(pid):
    try:
        os.kill(pid, 0)
        return True
    except (ProcessLookupError, PermissionError, OSError):
        return False


def find(pgid, rows=None):
    """Live processes left in the process group of an EXITED worker leader ``pgid``.

    Returns ``[{"pid": int, "name": str}]`` with ``name`` = executable basename only.
    When a process with pid == ``pgid`` is alive, the group is not an orphaned worker
    group (the leader still runs, or the pid was reused by a new group leader), so
    nothing is returned and nothing will be stopped."""
    try:
        pgid = int(pgid)
    except (TypeError, ValueError):
        return []
    if pgid <= 1:
        return []
    found = []
    for pid, group, comm in (_ps_rows() if rows is None else rows):
        if pid == pgid:
            return []
        if group != pgid or pid == os.getpid():
            continue
        found.append({"pid": pid, "name": os.path.basename(comm) or "process"})
    return found


def stop_group(pgid, grace_secs=3.0) -> None:
    """SIGTERM the group, then SIGKILL whatever is left after ``grace_secs``."""
    try:
        os.killpg(int(pgid), signal.SIGTERM)
    except (ProcessLookupError, PermissionError, OSError, TypeError, ValueError):
        return
    deadline = time.time() + grace_secs
    while time.time() < deadline:
        try:
            os.killpg(int(pgid), 0)
        except (ProcessLookupError, PermissionError, OSError):
            return
        time.sleep(0.2)
    try:
        os.killpg(int(pgid), signal.SIGKILL)
    except (ProcessLookupError, PermissionError, OSError):
        pass


def names(found):
    seen = []
    for row in found:
        if row["name"] not in seen:
            seen.append(row["name"])
    shown = ", ".join(f"`{n}`" for n in seen[:_MAX_NAMES])
    return shown + (" and more" if len(seen) > _MAX_NAMES else "")


def kill_reason(found, base=None) -> dict:
    """The run-history label for a run that left stray background commands."""
    reason = dict(base or {})
    reason.setdefault("cause", CAUSE)
    reason["background_commands"] = [row["name"] for row in found][:20]
    return reason


def report(api_base, worker, found, services, *, wake=True, now=None):
    """Post one plain note on the task thread; wake the task at most once per window.

    The note wakes the task (an ordinary NULL-author post reaches every assignee). The next
    worker reads it and runs the command again with ``orcha job start``. Repeats inside
    ``WAKE_WINDOW_SECS`` are quiet system notices, so a worker that keeps doing this cannot
    wake itself in a loop. Returns True when the note was a waking one."""
    task_id = (worker.get("respawn_ctx") or {}).get("task_id")
    if not (task_id and found):
        return False
    now = time.time() if now is None else now
    last = _last_wake.get(str(task_id))
    waking = bool(wake) and (last is None or now - last >= WAKE_WINDOW_SECS)
    text = (
        f"The worker ended while a background command it started itself was still running "
        f"({names(found)}). Orcha did not supervise that command, so it was stopped with the "
        f"worker and no result was saved."
    )
    if waking:
        text += (
            " This note wakes the task one time: check what the command was for, then run it "
            "again with `orcha job start` so that Orcha saves its result and wakes the task when it ends."
        )
        body = {"body": text}
    else:
        body = {
            "body": text + " Run long commands with `orcha job start`.",
            "system_notice": True,
            "system_notice_key": str(uuid.uuid5(uuid.NAMESPACE_URL, f"orcha-bg:{worker.get('run_id')}")),
        }
    response = services._post_json(f"{api_base}/api/tasks/{task_id}/messages", body)
    if waking and response and response.get("message_id"):
        _last_wake[str(task_id)] = now
        return True
    return False
