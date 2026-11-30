"""GH #421: find, stop and report background commands a worker left running.

A command the worker puts in the background by itself (Claude "run in background", a Codex
background terminal, ``&``, ``nohup``, a detached helper) is not supervised by Orcha: no
saved result and no wake when it ends. When the worker ends, such a command is stopped and
the task gets one plain note, so the next worker runs it again with ``orcha job start``.

Ownership must be provable before Orcha sends any signal. A process belongs to a worker when
one of these is true:

* Its environment carries the worker's random owner value (``ORCHA_BG_OWNER``). The worker's
  environment is passed down to every descendant, also after reparenting and also when it
  was started between two scans. macOS hides the environment of its own platform programs
  (``/bin/sleep``, ``/bin/zsh`` ...) from other processes, so this proof works there only for
  other programs (python, node, test runners ...); on Linux it works for all.
* It was seen as a descendant of the live worker (or of an owned process) at a scan. Its
  exact identity (pid + start time, microseconds on macOS, clock ticks on Linux) is kept
  after its parent exits, and is dropped as soon as that pid is gone or has another start
  time. A bare pid is never kept or trusted.
* It is in a process group whose id provably never changed hands: the group's leader is
  still the same owned lifetime (or the live worker), or an owned process is still a
  member. A group id cannot be reused while the group has members, so a leaderless group
  with no owned member left is never trusted.

Every signal goes to one process at a time (never a whole group), and only after its pid
and start time were read again just before the signal. When nothing proves ownership, the
process is left alone (fail closed). The reaper scans each live worker every tick, so the
only process Orcha cannot prove is a macOS platform program that a helper starts in a new
session and leaves, with all its helpers gone, inside one scan interval.

``orcha job`` supervisors (and the ``orcha job`` CLI) are skipped with their subtree: Orcha
already supervises them. Shared build daemons (Gradle, Kotlin, git fsmonitor) and their
subtrees are skipped too, also when a child carries the owner value, and the exclusion is
kept by identity after reparenting. Process facts (owner value, markers) are read again
after an ``exec`` and a negative reading is retried. Raw command lines are never posted
(they can hold secrets); the task note names executables only.
"""

from __future__ import annotations

import ctypes
import ctypes.util
import os
import signal
import subprocess
import sys
import time
import uuid
from typing import NamedTuple, Optional

OWNER_ENV = "ORCHA_BG_OWNER"
CAUSE = "background_command_stopped_with_worker"
# One waking note per task in this window; later notes are quiet system notices.
WAKE_WINDOW_SECS = 6 * 3600
_MAX_NAMES = 5
_last_wake: dict = {}
_SUPERVISOR_MARKERS = ("orcha_cli.job_supervisor", "orcha_cli.job_executor")
# Shared build-tool daemons that outlive builds by design; not the worker's command.
_TOOL_DAEMON_MARKERS = ("org.gradle.launcher.daemon", "KotlinCompileDaemon", "fsmonitor--daemon")


def new_owner_value() -> str:
    return uuid.uuid4().hex


class Proc(NamedTuple):
    pid: int
    ppid: int
    pgid: int
    start: str  # exact start time; with pid it names one process lifetime
    uid: int
    name: str
    zombie: bool


# ---- process table (macOS: libproc; Linux: /proc; elsewhere: empty = never signal) ------

class _BsdInfo(ctypes.Structure):
    _fields_ = [
        ("pbi_flags", ctypes.c_uint32), ("pbi_status", ctypes.c_uint32),
        ("pbi_xstatus", ctypes.c_uint32), ("pbi_pid", ctypes.c_uint32),
        ("pbi_ppid", ctypes.c_uint32), ("pbi_uid", ctypes.c_uint32),
        ("pbi_gid", ctypes.c_uint32), ("pbi_ruid", ctypes.c_uint32),
        ("pbi_rgid", ctypes.c_uint32), ("pbi_svuid", ctypes.c_uint32),
        ("pbi_svgid", ctypes.c_uint32), ("rfu_1", ctypes.c_uint32),
        ("pbi_comm", ctypes.c_char * 16), ("pbi_name", ctypes.c_char * 32),
        ("pbi_nfiles", ctypes.c_uint32), ("pbi_pgid", ctypes.c_uint32),
        ("pbi_pjobc", ctypes.c_uint32), ("e_tdev", ctypes.c_uint32),
        ("e_tpgid", ctypes.c_uint32), ("pbi_nice", ctypes.c_int32),
        ("pbi_start_tvsec", ctypes.c_uint64), ("pbi_start_tvusec", ctypes.c_uint64),
    ]


_PROC_PIDTBSDINFO = 3
_SZOMB = 5
_libs: dict = {}


def _darwin_libs():
    if "proc" not in _libs:
        try:
            _libs["proc"] = ctypes.CDLL("/usr/lib/libproc.dylib", use_errno=True)
            _libs["c"] = ctypes.CDLL(ctypes.util.find_library("c"), use_errno=True)
        except OSError:
            _libs["proc"] = _libs["c"] = None
    return _libs["proc"], _libs["c"]


def _darwin_process(pid) -> Optional[Proc]:
    libproc, _ = _darwin_libs()
    if libproc is None:
        return None
    info = _BsdInfo()
    size = libproc.proc_pidinfo(int(pid), _PROC_PIDTBSDINFO, ctypes.c_uint64(0),
                                ctypes.byref(info), ctypes.sizeof(info))
    if size != ctypes.sizeof(info) or info.pbi_pid != int(pid):
        return None
    name = (info.pbi_name or info.pbi_comm).decode("utf-8", "replace")
    return Proc(int(pid), int(info.pbi_ppid), int(info.pbi_pgid),
                f"{info.pbi_start_tvsec}.{info.pbi_start_tvusec:06d}", int(info.pbi_uid),
                name, info.pbi_status == _SZOMB)


def _darwin_pids():
    libproc, _ = _darwin_libs()
    if libproc is None:
        return []
    count = libproc.proc_listallpids(None, 0)
    if count <= 0:
        return []
    buf = (ctypes.c_int * (count + 256))()
    count = libproc.proc_listallpids(buf, ctypes.sizeof(buf))
    return [buf[i] for i in range(max(0, count)) if buf[i] > 0]


def _linux_process(pid) -> Optional[Proc]:
    try:
        raw = open(f"/proc/{int(pid)}/stat").read()
        uid = os.stat(f"/proc/{int(pid)}").st_uid
    except (OSError, ValueError):
        return None
    try:
        name = raw[raw.index("(") + 1: raw.rindex(")")]
        fields = raw[raw.rindex(")") + 1:].split()
        return Proc(int(pid), int(fields[1]), int(fields[2]), fields[19], uid, name,
                    fields[0] in ("Z", "X"))
    except (ValueError, IndexError):
        return None


def process(pid) -> Optional[Proc]:
    """The live row for one pid, read fresh (used right before every signal)."""
    try:
        pid = int(pid)
    except (TypeError, ValueError):
        return None
    if pid <= 1:
        return None
    if sys.platform == "darwin":
        return _darwin_process(pid)
    if sys.platform.startswith("linux"):
        return _linux_process(pid)
    return None


def start_wall(start) -> Optional[float]:
    """A process start time as wall-clock seconds (for ordering against an exit time)."""
    try:
        if sys.platform == "darwin":
            return float(start)
        if sys.platform.startswith("linux"):
            if "btime" not in _libs:
                with open("/proc/stat") as f:
                    _libs["btime"] = next(int(l.split()[1]) for l in f if l.startswith("btime "))
            return _libs["btime"] + float(start) / os.sysconf("SC_CLK_TCK")
    except (OSError, ValueError, StopIteration, TypeError):
        return None
    return None


def table() -> dict:
    """``{pid: Proc}`` for every process this user can see."""
    if sys.platform == "darwin":
        pids = _darwin_pids()
    elif sys.platform.startswith("linux"):
        try:
            pids = [int(p) for p in os.listdir("/proc") if p.isdigit()]
        except OSError:
            pids = []
    else:
        pids = []
    rows = {}
    for pid in pids:
        row = process(pid)
        if row is not None:
            rows[pid] = row
    return rows


def _args_env(pid):
    """``(argv, env)`` of a process, or None when the system does not show them."""
    try:
        if sys.platform.startswith("linux"):
            with open(f"/proc/{int(pid)}/cmdline", "rb") as f:
                argv = f.read().split(b"\0")
            with open(f"/proc/{int(pid)}/environ", "rb") as f:
                env = f.read().split(b"\0")
            return ([a.decode("utf-8", "replace") for a in argv if a],
                    [e.decode("utf-8", "replace") for e in env if e])
        if sys.platform != "darwin":
            return None
        _, libc = _darwin_libs()
        if libc is None:
            return None
        mib = (ctypes.c_int * 3)(1, 49, int(pid))  # CTL_KERN, KERN_PROCARGS2
        size = ctypes.c_size_t(0)
        if libc.sysctl(mib, 3, None, ctypes.byref(size), None, 0) != 0 or size.value < 4:
            return None
        buf = ctypes.create_string_buffer(size.value)
        if libc.sysctl(mib, 3, buf, ctypes.byref(size), None, 0) != 0:
            return None
        raw = buf.raw[:size.value]
        argc = int.from_bytes(raw[:4], sys.byteorder)
        rest = raw[4:]
        end = rest.find(b"\0")  # exec path, then NUL padding
        if end < 0:
            return None
        pos = end
        while pos < len(rest) and rest[pos] == 0:
            pos += 1
        strings = rest[pos:].split(b"\0")
        argv = [s.decode("utf-8", "replace") for s in strings[:argc]]
        env = []
        for s in strings[argc:]:
            if not s:
                break
            env.append(s.decode("utf-8", "replace"))
        return argv, env
    except (OSError, ValueError, OverflowError):
        return None


# Per process image: (owner value or None, is an orcha job supervisor/CLI or shared daemon).
# Keyed by pid + start time + executable name, so an ``exec`` into another program is read
# again. A negative or unreadable reading is retried after ``_RECHECK_SECS`` (an exec can
# keep the name, and macOS shows the environment only once a non-platform program runs).
_facts: dict = {}
_RECHECK_SECS = 5.0


def _facts_key(row: Proc):
    return (row.pid, row.start, row.name)


def _facts_for(row: Proc):
    key = _facts_key(row)
    now = time.monotonic()
    cached = _facts.get(key)
    if cached is not None:
        owner, skip, read_at, complete = cached
        if complete or now - read_at < _RECHECK_SECS:
            return owner, skip
    shown = _args_env(row.pid)
    owner, skip = None, False
    if shown is not None:
        argv, env = shown
        prefix = OWNER_ENV + "="
        for entry in env:
            if entry.startswith(prefix):
                owner = entry[len(prefix):]
                break
        joined = " ".join(argv)
        skip = (any(m in joined for m in _SUPERVISOR_MARKERS + _TOOL_DAEMON_MARKERS)
                or _is_job_cli(argv))
    # Only a reading that found both an owner value and a definite answer is final.
    _facts[key] = (owner, skip, now, shown is not None and (owner is not None or skip))
    return owner, skip


def _is_job_cli(argv):
    for i, arg in enumerate(argv[:-1]):
        if os.path.basename(arg) in ("orcha", "orcha_cli") and argv[i + 1] == "job":
            return True
    return False


_cache = {"at": -1.0, "rows": {}}


def _rows(max_age):
    now = time.monotonic()
    if max_age <= 0 or now - _cache["at"] > max_age:
        _cache["rows"] = table()
        _cache["at"] = now
        live = {_facts_key(r) for r in _cache["rows"].values()}
        for key in [k for k in _facts if k not in live]:
            del _facts[key]
    return _cache["rows"]


# ---- ownership ---------------------------------------------------------------------------

class Ownership:
    """The processes one worker owns, by exact identity, across reparenting."""

    def __init__(self, root, owner_value=None, root_start=None):
        self.root = int(root)
        self.owner_value = owner_value or None
        self.root_start = root_start
        # Wall time when Orcha saw the worker gone. Until then the live worker's row proves
        # its own group; afterwards see _group_ok.
        self.root_ended_at: Optional[float] = None
        self.owned: dict = {}   # pid -> (start, name)
        self.excluded: dict = {}  # pid -> start: supervised or shared-daemon subtree
        self.groups: set = set()  # pgids with proven continuity

    def _root_row(self, rows):
        """The worker's own row while it lives; None after it exited."""
        row = rows.get(self.root)
        if row and not row.zombie and self.root_start and row.start == self.root_start:
            return row
        return None

    def refresh(self, rows=None, max_age=0.0):
        rows = _rows(max_age) if rows is None else rows
        me, uid = os.getpid(), os.getuid()
        for kept in (self.owned, self.excluded):
            for pid, value in list(kept.items()):
                start = value[0] if isinstance(value, tuple) else value
                row = rows.get(pid)
                if row is None or row.zombie or row.start != start:
                    del kept[pid]
        # Groups: only one whose id provably never changed hands keeps its authority.
        owned_pgids = {rows[pid].pgid for pid in self.owned}
        occupied = {r.pgid for r in rows.values() if not r.zombie}
        groups = {}  # pgid -> latest member start (wall time) it proves, None = any
        for g in self.groups | {self.root}:
            if g in occupied:
                ok, bound = self._group_ok(g, rows, owned_pgids)
                if ok:
                    groups[g] = bound
        children: dict = {}
        for row in rows.values():
            children.setdefault(row.ppid, []).append(row.pid)
        stack = list(self.owned)
        if self._root_row(rows):
            stack.extend(children.get(self.root, []))
        for row in rows.values():
            if row.zombie or row.pid in (me, self.root) or row.pid in self.owned:
                continue
            if row.pgid in groups:
                bound = groups[row.pgid]
                started = start_wall(row.start) if bound is not None else None
                if bound is None or (started is not None and started <= bound):
                    stack.append(row.pid)
            elif self.owner_value and row.uid == uid and _facts_for(row)[0] == self.owner_value:
                stack.append(row.pid)
        seen, memo = set(), {}
        while stack:
            pid = stack.pop()
            row = rows.get(pid)
            if pid in seen or row is None or row.zombie or pid in (me, self.root):
                continue
            seen.add(pid)
            # Supervised commands and shared daemons are skipped with their whole subtree,
            # however the process was found (tree, group or owner value).
            if row.uid != uid or self._is_excluded(pid, rows, memo):
                self.owned.pop(pid, None)
                continue
            if pid not in self.owned:
                self.owned[pid] = (row.start, os.path.basename(row.name) or "process")
            stack.extend(children.get(pid, []))
        for pid in self.owned:
            if rows[pid].pgid == pid:
                groups.setdefault(pid, None)
        self.groups = set(groups)
        return self

    def _is_excluded(self, pid, rows, memo):
        """True when the process or an ancestor is an orcha job supervisor/CLI or a shared
        daemon. Every process on that path is remembered by identity, so the exclusion
        holds after reparenting too."""
        me, uid = os.getpid(), os.getuid()
        path, cur, verdict = [], pid, False
        while len(path) < 512:
            if cur in memo:
                verdict = memo[cur]
                break
            row = rows.get(cur)
            if row is None or cur <= 1 or cur in (me, self.root):
                break
            path.append(cur)
            if self.excluded.get(cur) == row.start or (row.uid == uid and _facts_for(row)[1]):
                verdict = True
                break
            cur = row.ppid
        for p in path:
            memo[p] = verdict
            if verdict:
                self.excluded[p] = rows[p].start
        return verdict

    def _group_ok(self, pgid, rows, owned_pgids):
        """``(trusted, bound)`` for a group. A group keeps its authority only with proof that
        its id never changed hands: its leader is still the same owned lifetime (or the live
        worker), or an owned process is still a member (a group id cannot be reused while it
        has members). ``bound`` None means any member counts.

        The worker's own group after the worker is gone and no owned member is left: a
        reused group id needs a new leader started after the old group emptied, so its
        members all start after the worker ended. Members that started no later than the
        moment Orcha saw the worker gone are therefore the worker's; later ones are not."""
        leader = rows.get(pgid)
        if leader is not None:
            expected = self.root_start if pgid == self.root else self.owned.get(pgid, (None,))[0]
            if expected and leader.start == expected:
                return True, None
            if not leader.zombie:
                return False, None  # a different process now leads this id
        if pgid in owned_pgids:
            return True, None
        if pgid == self.root and self.root_ended_at is not None:
            return True, self.root_ended_at
        return False, None

    def live(self):
        return [{"pid": pid, "name": name} for pid, (_s, name) in sorted(self.owned.items())]


def track(worker, max_age=1.0):
    """Reaper tick for a LIVE worker: create (first tick) and refresh its ownership."""
    proc = worker.get("proc")
    pid = getattr(proc, "pid", None)
    # Only a real worker process we started is a root; a stand-in object is never inspected.
    if not isinstance(proc, subprocess.Popen) or not isinstance(pid, int) or proc.returncode is not None:
        return None
    try:
        own = worker.get("bg_owner")
        if own is None:
            row = _rows(max_age).get(pid)
            if row is None or row.zombie:
                return None
            root_start = getattr(proc, "_orcha_bg_root_start", None) or row.start
            if root_start != row.start:
                return None  # the pid is no longer the worker we started
            own = Ownership(pid, getattr(proc, "_orcha_bg_owner", None), root_start)
            worker["bg_owner"] = own
            proc._orcha_bg_ownership = own  # read by notifier_process._kill_worker
        own.refresh(max_age=max_age)
        return own
    except Exception:
        return None


def ownership_for(proc, known=None):
    """The tracked ownership, or a new one after an exit before the first tick."""
    if known is not None:
        return known
    pid = getattr(proc, "pid", None)
    if not isinstance(proc, subprocess.Popen) or not isinstance(pid, int):
        return None
    return Ownership(pid, getattr(proc, "_orcha_bg_owner", None),
                     getattr(proc, "_orcha_bg_root_start", None))


def root_ended(own, at=None):
    """Record when Orcha saw the worker gone (first observation wins)."""
    if own is not None and own.root_ended_at is None:
        own.root_ended_at = time.time() if at is None else at
    return own


def _signal_verified(pid, start, sig):
    """Signal ONE process, only when pid + start time still name the owned lifetime."""
    row = process(pid)
    if row is None or row.zombie or row.start != start:
        return False
    try:
        os.kill(pid, sig)
        return True
    except (ProcessLookupError, PermissionError, OSError):
        return False


def stop(own, grace_secs=3.0, kill_secs=3.0, poll_secs=0.1):
    """SIGTERM every owned process, then SIGKILL what is left. Rescans every round, so a
    child started meanwhile (also one that ignores SIGTERM) is found and stopped too.

    Returns what is STILL running afterwards: empty only when stopping was confirmed."""
    if own is None:
        return []
    for sig, secs in ((signal.SIGTERM, grace_secs), (signal.SIGKILL, kill_secs)):
        deadline = time.monotonic() + secs
        sent = set()
        while True:
            own.refresh()
            if not own.owned:
                return []
            for pid, (start, _n) in list(own.owned.items()):
                if (pid, start) not in sent:
                    sent.add((pid, start))
                    _signal_verified(pid, start, sig)
            if time.monotonic() >= deadline:
                break
            time.sleep(poll_secs)
    own.refresh()
    return own.live()


# ---- report ------------------------------------------------------------------------------

def names(found):
    seen = []
    for row in found:
        if row["name"] not in seen:
            seen.append(row["name"])
    shown = ", ".join(f"`{n}`" for n in seen[:_MAX_NAMES])
    return shown + (" and more" if len(seen) > _MAX_NAMES else "")


def kill_reason(found, base=None, still_running=None) -> dict:
    """The run-history label for a run that left stray background commands."""
    reason = dict(base or {})
    reason.setdefault("cause", CAUSE)
    reason["background_commands"] = [row["name"] for row in found][:20]
    if still_running:
        reason["background_commands_still_running"] = [r["name"] for r in still_running][:20]
    return reason


def report(api_base, worker, found, services, *, wake=True, now=None, still_running=None):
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
    if still_running:
        text = (
            f"The worker ended while a background command it started itself was still running "
            f"({names(found)}). Orcha did not supervise that command and saved no result. "
            f"Orcha tried to stop it, but {names(still_running)} is still running."
        )
    else:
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
