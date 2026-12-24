"""GH #421: find, stop and report background commands a worker left running.

A command the worker puts in the background by itself (Claude "run in background", a Codex
background terminal, ``&``, ``nohup``, a detached helper) is not supervised by Orcha: no
saved result and no wake when it ends. When the worker ends, such a command is stopped and
the task gets one plain note. The next worker may run it again with ``orcha job start`` only
under the approved rerun rule (one automatic rerun only for a read-only check; ask the task
owner first for any other command; partial work is never a pass).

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
  with no owned member left is never trusted. That holds for the worker's own group too:
  once the worker is gone, its group counts only while an owned member is still in it.

Every signal goes to one process at a time (never a whole group), and only after its pid
and start time were read again just before the signal. When nothing proves ownership, the
process is left alone (fail closed). The reaper scans each live worker every tick, so the
only process Orcha cannot prove is a macOS platform program started after the last scan
of a live worker (in its group or a new session) whose owned relatives are all gone.

``orcha job`` supervisors (and the ``orcha job`` CLI) are skipped with their subtree: Orcha
already supervises them. Programs that other agents share are skipped too, also when a child
carries the owner value, and the exclusion is kept by identity after reparenting: build
daemons (Gradle, Kotlin, git fsmonitor), the Android connection service (``adb`` server) and
emulators, and Orcha's own services (``orcha serve`` with its portal, notifiers and their
workers; the QA browser download). Exclusion markers can change with an ``exec`` that
keeps pid, start time and name, so every cached reading expires after a few seconds and
the markers are read fresh right before every signal. Raw command lines are never posted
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
# The QA browser download is shared by every project and outlives its caller by design.
_ORCHA_SERVICE_MARKERS = ("orcha_cli.qa.browser_setup",)
# `orcha job` is supervised already. The others are Orcha's own services: a worker that ran
# `orcha up` is their first parent, but every agent (and other agents' workers) lives there.
_ORCHA_SKIP_COMMANDS = ("job", "serve", "notifier", "terminal-bridge")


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
# Keyed by pid + start time + executable name. An ``exec`` can keep all three (Python into
# Python), so EVERY reading expires after ``_RECHECK_SECS``, and ``fresh=True`` (used right
# before a signal) skips the cache. The owner value, once seen for a key, stays: it proves
# the lifetime descends from the worker, whatever it execs into later.
_facts: dict = {}
_RECHECK_SECS = 5.0


def _facts_key(row: Proc):
    return (row.pid, row.start, row.name)


def _facts_for(row: Proc, fresh=False):
    key = _facts_key(row)
    now = time.monotonic()
    cached = _facts.get(key)
    if cached is not None and not fresh and now - cached[2] < _RECHECK_SECS:
        return cached[0], cached[1]
    shown = _args_env(row.pid)
    owner, skip = None, False
    if shown is not None:
        argv, env = shown
        prefix = OWNER_ENV + "="
        for entry in env:
            if entry.startswith(prefix):
                owner = entry[len(prefix):]
                break
        skip = _has_marker(argv) or _is_orcha_service(argv) or _is_shared_device_tool(argv)
    if owner is None and cached is not None:
        owner = cached[0]
    _facts[key] = (owner, skip, now)
    return owner, skip


def _has_marker(argv):
    """A marker counts only in an argument without spaces (a module, class or subcommand).
    A Gemini worker's CLI runs as a child with the whole prompt in its arguments, and a prompt
    that only mentions a daemon by name must not protect that child and all it started."""
    markers = _SUPERVISOR_MARKERS + _TOOL_DAEMON_MARKERS + _ORCHA_SERVICE_MARKERS
    return any(m in arg for arg in argv if not any(c.isspace() for c in arg) for m in markers)


def _is_orcha_service(argv):
    for i, arg in enumerate(argv[:-1]):
        if os.path.basename(arg) in ("orcha", "orcha_cli") and argv[i + 1] in _ORCHA_SKIP_COMMANDS:
            return True
    return False


def _is_shared_device_tool(argv):
    """The ``adb`` server, an Android emulator with its network helper and crash reporters
    (these detach from it), or the one ``idb_companion`` per iPhone simulator that every
    ``idb`` user connects to. All agents on this computer share them, whoever started them
    first. Other ``adb`` commands (``adb logcat``) and the ``idb_companion --grpc-port`` of a
    QA session are the worker's own."""
    if not argv:
        return False
    name = os.path.basename(argv[0])
    if name == "adb":
        return "fork-server" in argv or "nodaemon" in argv
    if name == "emulator":
        return any(arg == "-avd" or arg.startswith("@") for arg in argv[1:])
    if name == "crashpad_handler":
        return os.path.basename(os.path.dirname(argv[0])) == "emulator"
    if name == "idb_companion":
        return "--grpc-domain-sock" in argv
    return name.startswith("qemu-system-") or name == "netsimd"


def _same_cli(root_argv, argv):
    """True when a child runs the worker's own command line: the agy bridge starts ``agy`` and
    Gemini CLI starts itself again, each with the worker's arguments (the prompt included)."""
    if not root_argv or not argv:
        return False
    same = 0
    for a, b in zip(reversed(root_argv), reversed(argv)):
        if a != b:
            break
        same += 1
    # the shared end must hold the prompt, the only argument with spaces
    return same >= 3 and any(c.isspace() for arg in root_argv[-same:] for c in arg)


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
        self.owned: dict = {}   # pid -> (start, name)
        self.excluded: dict = {}  # pid -> start: supervised or shared-daemon subtree
        # Every (pid, start) ever excluded. Unlike ``excluded`` (live processes only), this
        # is never pruned, so cleanup still knows a candidate was protected after it exited.
        self.protected: set = set()
        self.groups: set = set()  # pgids with proven continuity
        self._last_rows: dict = {}  # the table of the last refresh/recheck
        # The agent CLI itself when it runs as a child of the worker process (Gemini). It is
        # stopped like the rest, but it is the worker, never "a background command".
        self.runtime: set = set()  # (pid, start)
        self._direct: set = set()  # (pid, start) seen directly under the worker process
        self._root_argv = None

    def _exclude(self, pid, start):
        self.excluded[pid] = start
        self.protected.add((pid, start))
        self.owned.pop(pid, None)

    def exclude_subtree(self, pid, start, rows=None):
        """Exclude ``pid`` and, at once, every descendant already seen under it. Uses the
        tables read earlier (where the parent link is still visible) and a fresh one, so the
        protection holds even when the parent exits and its children are reparented before
        the next scan."""
        self._exclude(pid, start)
        tables = [t for t in (self._last_rows, rows) if t]
        try:
            tables.append(table())
        except Exception:
            pass
        for rows_ in tables:
            top = rows_.get(pid)
            if top is None or top.start != start:
                continue
            children: dict = {}
            for row in rows_.values():
                children.setdefault(row.ppid, []).append(row)
            stack, seen = list(children.get(pid, [])), set()
            while stack:
                row = stack.pop()
                if row.pid in seen or row.pid in (pid, self.root):
                    continue
                seen.add(row.pid)
                self._exclude(row.pid, row.start)
                stack.extend(children.get(row.pid, []))

    def ordered(self):
        """Owned processes, parents before their children (by the last table), so a parent
        found protected at its last check shields its subtree before a child is signalled."""
        rows = self._last_rows

        def depth(pid):
            n, cur = 0, pid
            while n < 512:
                row = rows.get(cur)
                if row is None or row.ppid not in self.owned:
                    break
                n, cur = n + 1, row.ppid
            return n

        return sorted(self.owned.items(), key=lambda item: (depth(item[0]), item[0]))

    def _root_row(self, rows):
        """The worker's own row while it lives; None after it exited."""
        row = rows.get(self.root)
        if row and not row.zombie and self.root_start and row.start == self.root_start:
            return row
        return None

    def refresh(self, rows=None, max_age=0.0):
        rows = _rows(max_age) if rows is None else rows
        self._last_rows = rows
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
        groups = {g for g in self.groups | {self.root}
                  if g in occupied and self._group_ok(g, rows, owned_pgids)}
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
                groups.add(pid)
        self.groups = groups
        self._find_runtime(rows)
        return self

    def _find_runtime(self, rows):
        if self._root_row(rows):
            shown = _args_env(self.root)
            if shown and shown[0]:
                self._root_argv = shown[0]
        owned = {(pid, start) for pid, (start, _n) in self.owned.items()}
        self._direct = (self._direct & owned) | {
            (pid, start) for pid, start in owned if rows[pid].ppid == self.root}
        self.runtime = set()
        if self._root_argv:
            for pid, start in self._direct:
                shown = _args_env(pid)
                if shown and _same_cli(self._root_argv, shown[0]):
                    self.runtime.add((pid, start))

    def recheck(self, rows=None):
        """Read the exclusion markers of every owned process fresh (no cache). A process that
        exec'd into an ``orcha job`` supervisor or a shared daemon is excluded, and the
        next refresh drops it with its subtree."""
        rows = _rows(0) if rows is None else rows
        uid = os.getuid()
        for pid, (start, _n) in list(self.owned.items()):
            row = rows.get(pid)
            if row is not None and row.start == start and row.uid == uid and _facts_for(row, fresh=True)[1]:
                self.exclude_subtree(pid, start, rows)
        return rows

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
                self._exclude(p, rows[p].start)
        return verdict

    def _group_ok(self, pgid, rows, owned_pgids):
        """True when a group's id provably never changed hands: its leader is still the same
        owned lifetime (or the live worker), or an owned process is still a member (a group
        id cannot be reused while it has members). The worker's own group gets no other
        proof: once the worker is reaped its pid can be reused, so a leaderless group with
        no owned member left may be a stranger's, and is left alone."""
        leader = rows.get(pgid)
        if leader is not None:
            expected = self.root_start if pgid == self.root else self.owned.get(pgid, (None,))[0]
            if expected and leader.start == expected:
                return True
            if not leader.zombie:
                return False  # a different process now leads this id
        return pgid in owned_pgids

    def live(self):
        """What the worker left running, without the agent CLI itself (``runtime``)."""
        return [{"pid": pid, "name": name} for pid, (start, name) in sorted(self.owned.items())
                if (pid, start) not in self.runtime]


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


def _signal_verified(pid, start, sig, own=None):
    """Signal ONE process, only when pid + start time still name the owned lifetime and
    its exclusion markers, read fresh just now, do not mark it as supervised or shared."""
    row = process(pid)
    if row is None or row.zombie or row.start != start:
        return False
    if row.uid == os.getuid() and _facts_for(row, fresh=True)[1]:
        if own is not None:
            # Its already-seen children are protected now, before any other signal, even
            # if this parent exits before the next scan.
            own.exclude_subtree(pid, start)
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
            own.refresh(own.recheck())
            if not own.owned:
                return []
            newly_excluded = False
            for pid, (start, _n) in own.ordered():
                if (pid, start) not in sent and pid in own.owned:
                    sent.add((pid, start))
                    before = len(own.excluded)
                    _signal_verified(pid, start, sig, own)
                    if len(own.excluded) > before:
                        # A process turned out to be supervised or shared just now. Its
                        # children are protected too: refresh drops the whole subtree
                        # before any other process gets a signal.
                        newly_excluded = True
                        break
            if newly_excluded:
                continue
            if time.monotonic() >= deadline:
                break
            time.sleep(poll_secs)
    own.refresh()
    return own.live()


def cleanup(own, found, **kwargs):
    """Stop the owned processes and say what really happened to ``found``.

    Returns ``(acted, still_running)``. ``acted`` leaves out every candidate that the
    fresh checks inside ``stop()`` reclassified as supervised or shared: Orcha sent it no
    signal and it is still running under its supervisor, so it must not be reported as
    stopped (and no one must be told to run it again)."""
    starts = {pid: start for pid, (start, _n) in own.owned.items()}
    still_running = stop(own, **kwargs)
    # ``own.protected`` keeps exclusions of processes that exited meanwhile too.
    acted = [
        row for row in found
        if not (row["pid"] in starts and (row["pid"], starts[row["pid"]]) in own.protected)
    ]
    return acted, still_running


def _end_runtime(own, grace_secs=3.0, kill_secs=3.0, poll_secs=0.05):
    """Stop the agent CLI that outlived its parent process (``runtime``) before anything is
    listed, so the helpers it keeps alive (MCP servers) can end with it."""
    for sig, secs in ((signal.SIGTERM, grace_secs), (signal.SIGKILL, kill_secs)):
        left = [(pid, start) for pid, start in own.runtime
                if _signal_verified(pid, start, sig, own)]
        deadline = time.monotonic() + secs
        while left and time.monotonic() < deadline:
            time.sleep(poll_secs)
            rows = {pid: process(pid) for pid, _start in left}
            left = [(pid, start) for pid, start in left
                    if rows[pid] and not rows[pid].zombie and rows[pid].start == start]
        if not left:
            return


def sweep(own, settle_secs=2.0, **kwargs):
    """Find what outlived the worker, stop it, and say what really happened.

    Returns ``(found, still_running)``: ``found`` lists what cleanup acted on (or, when it
    could not act, what is still running); ``still_running`` what is still running after
    the stop. Candidates are collected BEFORE any signal, so a stopped command is still
    reported after it has gone. Re-checked after ``settle_secs`` so helpers the runtime is
    still shutting down (for example MCP servers) are not reported."""
    if own is None:
        return [], []
    _end_runtime(own.refresh())
    found = own.refresh().live()
    if found and settle_secs:
        time.sleep(settle_secs)
        found = own.refresh().live()
    if not found:
        # Nothing to report, but an agent CLI that lost its parent process still has to end.
        left = stop(own, **kwargs) if own.owned else []
        return left, left
    acted, still_running = cleanup(own, found, **kwargs)
    if not acted and not still_running:
        return [], []  # every candidate was protected: nothing was stopped, nothing to say
    return acted or still_running, still_running


def take_cleanup(proc, returned=None):
    """Cleanup evidence ``(found, still_running)`` that ``notifier_process._kill_worker`` left
    for the path that finalizes this run (review round 11). Every finalization path reads it
    through here: a forced stop (watchdog, human stop, lost authority, checkpoint) uses it
    directly, and the later ordinary-exit sweep reads what an earlier kill already stopped,
    which it cannot rediscover.

    Review round 12: reading does not consume it. It stays available until a run-history
    write that carries it is acknowledged (``saved``), so a finalizer that fails to save
    (the API was briefly down) leaves it for the next pass."""
    try:
        if getattr(proc, "_orcha_bg_cleanup_saved", False) is True:
            return [], []
        result = returned if returned else getattr(proc, "_orcha_bg_cleanup", None)
        if not result:
            return [], []
        return list(result[0] or []), list(result[1] or [])
    except Exception:
        return [], []


def saved(worker, proc):
    """Record that run history now holds this worker's cleanup evidence (review round 12).
    Later finalizers then report only what they find themselves. The task-thread note is
    tracked apart from this (review round 13): an undelivered note stays in the outbox."""
    try:
        proc._orcha_bg_cleanup_saved = True
    except Exception:
        pass
    worker.pop("bg_pending_reason", None)
    worker.pop("bg_pending_status", None)
    _outbox.pop(("history", str(worker.get("run_id"))), None)


# ---- pending writes (review round 13) ------------------------------------------------------
#
# A run-history write or a task-thread note that carries background-command evidence and
# failed (the API was briefly down) is kept here, apart from the worker record, so it is
# retried after the worker is retired or replaced. ``flush`` runs on every reaper pass.
# History and note are separate entries: one succeeding never drops the other. The outbox
# lives in the notifier process; a notifier restart loses it (the run then keeps the
# history the server already has).

_outbox: dict = {}
OUTBOX_MAX_AGE_SECS = 6 * 3600.0


def retain_history(api_base, worker, services, status, exit_code, diff, kill_reason):
    """Keep a failed run-history write for retry when it carries background-command
    evidence. Call it only from a finalizer that retires or replaces the worker; a
    finalizer that keeps the worker leaves the retry to the next exit pass."""
    run_id = worker.get("run_id")
    if not (run_id and kill_reason and "background_commands" in str(kill_reason)):
        return False
    now = time.time()
    _outbox[("history", str(run_id))] = {
        "kind": "history", "api_base": api_base, "services": services, "created": now,
        "run_id": run_id, "status": status, "exit_code": exit_code,
        "log_path": worker.get("log_path"), "diff": diff, "kill_reason": kill_reason,
    }
    return True


def _retain_note(api_base, services, task_id, body, key, waking=False, window=None):
    now = time.time()
    _outbox[("note", key)] = {
        "kind": "note", "api_base": api_base, "services": services, "created": now,
        "url": f"{api_base}/api/tasks/{task_id}/messages", "body": body,
        "task_id": str(task_id), "waking": bool(waking), "window": window,
    }


def _acknowledged(response):
    return bool(response and (response.get("message_id") or response.get("suppressed")))


def _woke_nobody(response):
    """True only when the server says so (a task that waits for a check, or has no agent). A
    repeated or older reply does not carry the count, and then the wake may have happened."""
    return bool(response) and response.get("notified") == 0


def _close_window(task_id, opened):
    """Give the task its wake back, unless a different note opened the window meanwhile."""
    if opened is not None and _last_wake.get(task_id) == opened:
        del _last_wake[task_id]


def flush(services, now=None):
    """Retry, on every reaper pass, the pending history and note writes queued by this
    notifier (``services``). An entry goes once the server acknowledges it, or after
    ``OUTBOX_MAX_AGE_SECS``."""
    now = time.time() if now is None else now
    for key, item in list(_outbox.items()):
        if item.get("services") is not services:
            continue
        if now - item["created"] > OUTBOX_MAX_AGE_SECS:
            _outbox.pop(key, None)
            continue
        try:
            if item["kind"] == "history":
                done = services._finish_run(
                    item["api_base"], item["run_id"], item["status"], item["exit_code"],
                    item["log_path"], item["diff"], kill_reason=item["kill_reason"])
            else:
                response = services._post_json(item["url"], item["body"])
                done = _acknowledged(response)
                if done and item.get("waking") and _woke_nobody(response):
                    _close_window(item["task_id"], item.get("window"))
                elif done and item.get("waking") and response.get("message_id"):
                    # Review round 14: a late delivery may have woken the task just now, so
                    # the wake window runs from here (never shorter than one already open).
                    task = item["task_id"]
                    _last_wake[task] = max(_last_wake.get(task, now), now)
        except Exception:
            done = False
        if done:
            _outbox.pop(key, None)


def merge(earlier, later):
    """Join the evidence of an earlier kill with a later exit sweep (review round 11).

    ``found`` keeps every command either one acted on. ``still_running`` is the later sweep's
    answer, plus any command the earlier kill could not stop that is still alive (a command
    that may still run is never reported as stopped)."""
    (found_a, left_a), (found_b, left_b) = earlier, later
    found, seen = [], set()
    for row in list(found_a) + list(found_b):
        if row["pid"] not in seen:
            seen.add(row["pid"])
            found.append(row)
    still, seen = list(left_b), {row["pid"] for row in left_b}
    for row in left_a:
        alive = process(row["pid"])
        if row["pid"] not in seen and alive is not None and not alive.zombie:
            seen.add(row["pid"])
            still.append(row)
    return found, still


def forced_stop(api_base, worker, proc, services, reason, returned=None, status="killed"):
    """Carry cleanup evidence through a forced stop (review round 11): the watchdog, a human
    stop, lost authority and checkpoints. Returns the run-history ``reason`` with its own
    cause kept and the background-command fields added. A task-bound worker also gets a
    QUIET note with the same recovery advice: a forced stop keeps its own restart policy, so
    the note never wakes the task (a human stop never restarts it; the watchdog and
    checkpoints keep their rollover limits).

    Review round 12: the caller calls ``saved`` only after its run-history write succeeds.
    Until then the evidence stays pending, and ``worker["bg_pending_reason"]`` keeps this
    stop's own cause for a later finalizer. ``report`` marks commands reported only when
    the note is acknowledged; the quiet note has a stable key, so a retry is idempotent.

    Review round 13: ``worker["bg_pending_status"]`` keeps this stop's run status too, so a
    later exit pass finalizes it as this stop (never as an unexpected Codex failure)."""
    found, still_running = take_cleanup(proc, returned)
    if not found:
        return reason
    worker["bg_pending_reason"] = dict(reason or {})
    worker["bg_pending_status"] = status
    if worker.get("task_bound", bool(worker.get("task_worktree"))):
        try:
            report(api_base, worker, found, services, wake=False, still_running=still_running)
        except Exception:
            pass
    return kill_reason(found, reason, still_running)


# ---- report ------------------------------------------------------------------------------

def names(found):
    seen = []
    for row in found:
        if row["name"] not in seen:
            seen.append(row["name"])
    shown = ", ".join(f"`{n}`" for n in seen[:_MAX_NAMES])
    return shown + (" and more" if len(seen) > _MAX_NAMES else "")


def _pid_set(rows):
    return {row["pid"] for row in rows or ()}


def _pids(rows):
    shown = ", ".join(f"process {r['pid']} (`{r['name']}`)" for r in rows[:_MAX_NAMES])
    return shown + (" and more" if len(rows) > _MAX_NAMES else "")


def kill_reason(found, base=None, still_running=None) -> dict:
    """The run-history label for a run that left stray background commands."""
    reason = dict(base or {})
    reason.setdefault("cause", CAUSE)
    reason["background_commands"] = [row["name"] for row in found][:20]
    if still_running:
        reason["background_commands_still_running"] = [r["name"] for r in still_running][:20]
    return reason


# The rerun rule Kedar approved on the GH #421 plan (same rule as job_outcome_options).
RERUN_RULE = (
    "Run it again with `orcha job start` automatically one time only when it is a read-only "
    "check (tests, build, lint) and the cause is understood. For any other command, ask the "
    "task owner before any rerun. Partial work never counts as a pass."
)


def report(api_base, worker, found, services, *, wake=True, now=None, still_running=None):
    """Post one plain note on the task thread; wake the task at most once per window.

    The note wakes the task (an ordinary NULL-author post reaches every assignee). When
    cleanup stopped the command, the next worker may run it again with ``orcha job start`` only
    under ``RERUN_RULE``: the stop does not undo work the command already did. When
    a command is ``still_running``, no managed record fences it, so the note never tells
    anyone to start it again: the next worker must first confirm it has ended. Repeats inside
    ``WAKE_WINDOW_SECS`` are quiet system notices, so a worker that keeps doing this cannot
    wake itself in a loop. Returns True when the note woke the task."""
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
    if still_running:
        # Review round 6: the survivor is unsupervised, so nothing would stop a second launch
        # from running beside it (two writers or builds on the same files).
        advice = (
            f" Do not start it again while it runs. First check {_pids(still_running)} and "
            "wait for it to end, or ask a person to stop it. Only after you confirm it has "
            "ended, apply the rerun rule. " + RERUN_RULE
        )
    else:
        # Review round 7: stopping the command does not undo what it already did, and no
        # saved result or managed record proves a replay is safe, so the same rule applies.
        advice = (
            " It may have done part of its work before it was stopped. Check what the command "
            "was for, then apply the rerun rule. " + RERUN_RULE
        )
    key = str(uuid.uuid5(uuid.NAMESPACE_URL, "orcha-bg:{}:{}:{}{}".format(
        worker.get("run_id"), sorted(_pid_set(found)), sorted(_pid_set(still_running)),
        ":wake" if waking else "")))
    if waking:
        body = {
            "body": (text + " This note wakes the task one time, unless the work already "
                     "waits for a check." + advice),
            # Review round 14: one key per run and command set, as for the quiet note. A retry
            # after a lost reply returns the first message and wakes nobody again.
            "wake_notice_key": key,
        }
    else:
        body = {
            # Review round 11: a quiet note keeps the same recovery restrictions.
            "body": text + advice,
            "system_notice": True,
            # Review round 12: one key per run and command set. A retry of the same note
            # after a lost reply is deduplicated; a changed command set is a new note.
            "system_notice_key": key,
        }
    if waking:
        # Review round 14: the window starts with the attempt. A waking note whose reply was
        # lost may already have woken the task, and the outbox may deliver it later; either
        # way, other notes for this task inside the window are quiet.
        _last_wake[str(task_id)] = now
    response = services._post_json(f"{api_base}/api/tasks/{task_id}/messages", body)
    acknowledged = _acknowledged(response)
    if waking and _woke_nobody(response):
        # Review round 16: nobody was woken, so the next note may still wake the task.
        _close_window(str(task_id), now)
    if not acknowledged:
        # Review round 13: an undelivered note goes to the outbox, which retries the same
        # note (same body, same key) after this worker is retired or replaced, and
        # whether or not run history was saved meanwhile.
        _retain_note(api_base, services, task_id, body, key, waking=waking,
                     window=now if waking else None)
    # Review round 12/13: commands count as reported once the server acknowledged the note
    # (or deliberately suppressed it on a closed task), or once the outbox owns its retry.
    worker["bg_reported_pids"] = sorted(
        set(worker.get("bg_reported_pids") or ()) | _pid_set(found))
    return bool(waking and response and response.get("message_id")
                and not _woke_nobody(response))
