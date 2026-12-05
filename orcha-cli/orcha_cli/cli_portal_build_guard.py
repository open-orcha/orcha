"""Run one package or build command for ``orcha update`` and never let it outlive the update.

``cli_portal_build`` starts this file as a separate process for every ``npm`` command:

    python -I cli_portal_build_guard.py <lock handle> <command> [<argument> ...]

Why a process of its own: the update can end at any moment (Ctrl-C, a closed terminal,
``kill -9``). ``npm`` and the programs it starts would then go on changing the checkout
(``npm ci`` deletes and refills ``node_modules``) while the next ``orcha update`` already
builds from it.

The guard stops that in two ways:

* Its standard input is a pipe the update keeps open and never writes to. The pipe ends
  when the update closes it (time limit, Ctrl-C) or when the update process ends in any
  way. The guard then stops the command and everything the command started: a polite stop
  first, a forced one after ``GRACE_SECONDS``.
* It holds the build lock of the checkout (the handle it was started with) until no
  process of the command is left. So the next update gets the lock only after that.

The command runs in a session of its own, so "everything the command started" is one
process group. This file uses the standard library only and imports nothing from Orcha.
"""

from __future__ import annotations

import os
import select
import signal
import subprocess
import sys
import time

GRACE_SECONDS = 3.0  # between the polite stop and the forced one
SWEEP_SECONDS = 10.0  # how long to wait for the last process of the command to be gone
_POLL_SECONDS = 0.1
_STOPPED_EXIT_CODE = 143  # what a shell reports for a command ended by a stop signal

_stop_asked = False


def _ask_stop(*_: object) -> None:
    global _stop_asked
    _stop_asked = True


def _signal_group(group: int, sig: int) -> None:
    try:
        os.killpg(group, sig)
    except OSError:
        pass  # nobody is left in the group


def _group_empty(group: int) -> bool:
    try:
        os.killpg(group, 0)
    except ProcessLookupError:
        return True
    except OSError:
        return False
    return False


def _update_gone() -> bool:
    """True when the pipe from the update has ended. Waits up to one poll interval."""
    try:
        readable, _, _ = select.select([0], [], [], _POLL_SECONDS)
        return bool(readable) and os.read(0, 1) == b""
    except (OSError, ValueError):
        return True


def main(argv: list[str]) -> int:
    lock_handle, command = int(argv[1]), argv[2:]
    for sig in (signal.SIGTERM, signal.SIGINT, signal.SIGHUP):
        signal.signal(sig, _ask_stop)
    try:
        # The command also gets the lock handle: it keeps the lock even without this guard.
        child = subprocess.Popen(
            command, stdin=subprocess.DEVNULL, start_new_session=True, pass_fds=(lock_handle,)
        )
    except OSError as exc:
        print(f"[orcha] warn: `{' '.join(command)}` could not start ({exc})", file=sys.stderr)
        return 127
    group = child.pid  # a new session: the command leads a process group of its own
    stopped_at: float | None = None
    forced = False
    while child.poll() is None:
        if stopped_at is None:
            if _stop_asked or _update_gone():
                _signal_group(group, signal.SIGTERM)
                stopped_at = time.monotonic()
            continue
        if not forced and time.monotonic() - stopped_at >= GRACE_SECONDS:
            _signal_group(group, signal.SIGKILL)
            forced = True
        time.sleep(_POLL_SECONDS / 2)
    # The command has ended. Nothing it started may go on working in the checkout.
    _signal_group(group, signal.SIGKILL)
    deadline = time.monotonic() + SWEEP_SECONDS
    while not _group_empty(group) and time.monotonic() < deadline:
        time.sleep(_POLL_SECONDS / 2)
    if stopped_at is not None:
        return _STOPPED_EXIT_CODE
    return child.returncode if child.returncode >= 0 else 128 - child.returncode


if __name__ == "__main__":
    sys.exit(main(sys.argv))
