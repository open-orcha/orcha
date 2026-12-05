"""Rebuild the portal screens from source during ``orcha update`` (source installs only).

A packaged, Homebrew or desktop-app install ships a ready bundle (``static/dist``) and
has no screen source, so this step does nothing there and never looks for Node.

On a source install the screens are built into ``static/dist-local``. Git ignores that
folder and no package includes it, so the checkout stays clean. Each build gets its own
folder there (``static/dist-local/<build>/``, served at ``/assets/dist-local/<build>/``)
and is never changed afterwards. One stamp file, ``static/dist-local/.orcha-build.json``,
names the build in use. The portal serves that build only while the stamp says it was
made on top of the bundle shipped in ``static/dist`` right now
(``portal_backend/static_pages.py``).

A new build is put in place complete, under a name no page has used, and then the stamp
is replaced in one step. So a half-written build is never served and there is no moment
without a working one. The builds before it stay for a while, because a page that is
still open keeps loading files from the build it started with. Any failure leaves the
stamp and the earlier builds alone and lets the update go on.

Every project that runs from one checkout shares that folder. So the whole step holds
one lock per checkout (``static/dist-local/.orcha-build.lock``): a second ``orcha update``
that starts meanwhile waits, then finds the screens already built.

``npm`` never runs on its own. A small guard process (``cli_portal_build_guard.py``) starts
it, holds the same lock, and stops ``npm`` and everything ``npm`` started when this update
ends in any way. So the lock is free only when nothing of this update still works in the
checkout.
"""
# ruff: noqa: BLE001, PLW1510

from __future__ import annotations

import contextlib
import datetime
import fcntl
import hashlib
import json
import os
import pathlib
import re
import secrets
import shutil
import subprocess
import sys
import time
from collections.abc import Callable, Iterator
from typing import Any

LOCAL_DIST = "dist-local"
STAMP_NAME = ".orcha-build.json"
LOCK_NAME = ".orcha-build.lock"
LOCAL_BASE = f"/assets/{LOCAL_DIST}/"
# Earlier builds kept next to the one in use, so open pages can still load their files.
KEPT_BUILDS = 2
SKIP_ENV = "ORCHA_UPDATE_NO_BUILD"
OUT_DIR_ENV = "ORCHA_PORTAL_OUT_DIR"
BASE_ENV = "ORCHA_PORTAL_BASE"
# Bump when the way the bundle is built changes, so every existing local build is redone.
BUILD_FORMAT = "2"
STEP_TIMEOUT_SECONDS = 1800
# How long the guard may take to stop a command and everything the command started.
GUARD_STOP_SECONDS = 30
_GUARD = pathlib.Path(__file__).with_name("cli_portal_build_guard.py")
# How long an update waits for another update that is building the same checkout.
LOCK_WAIT_SECONDS = 600
_LOCK_POLL_SECONDS = 0.2
_PRUNED_DIRS = frozenset({"node_modules", ".vite", "coverage", "dist"})
_IGNORED_FILES = frozenset({".DS_Store"})
_BUILD_NAME = re.compile(r"^[A-Za-z0-9][A-Za-z0-9_-]{0,63}$")
_KEPT = "The portal keeps showing the screens it had before."
_RETRY = "then run `orcha update` again."


def portal_dir(source: pathlib.Path) -> pathlib.Path:
    """Return the portal template folder inside an orcha-cli checkout."""
    return source / "orcha_cli" / "templates" / "portal"


def source_hash(frontend: pathlib.Path) -> str:
    """Hash every screen source file (installed packages and caches left out)."""
    digest = hashlib.sha256(f"orcha-portal-build\0{BUILD_FORMAT}\0{LOCAL_BASE}\0".encode())
    for root, dirs, files in os.walk(frontend):
        dirs[:] = sorted(name for name in dirs if name not in _PRUNED_DIRS)
        for name in sorted(files):
            path = pathlib.Path(root) / name
            if name in _IGNORED_FILES or name.endswith(".tsbuildinfo"):
                continue
            if path.is_symlink() or not path.is_file():
                continue
            digest.update(path.relative_to(frontend).as_posix().encode())
            digest.update(b"\0")
            digest.update(path.read_bytes())
            digest.update(b"\0")
    return digest.hexdigest()


def file_sha256(path: pathlib.Path) -> str | None:
    """Return the SHA-256 of a file, or None when it cannot be read."""
    try:
        return hashlib.sha256(path.read_bytes()).hexdigest()
    except OSError:
        return None


def asset_base(name: str) -> str:
    """Return the URL prefix the files of one local build are served under."""
    return f"{LOCAL_BASE}{name}/"


def _is_build_name(name: object) -> bool:
    return isinstance(name, str) and _BUILD_NAME.match(name) is not None


def read_stamp(local: pathlib.Path) -> dict[str, Any] | None:
    """Return the stamp when it names a complete build folder, or None."""
    try:
        stamp = json.loads((local / STAMP_NAME).read_text(encoding="utf-8"))
    except (OSError, ValueError):
        return None
    if not isinstance(stamp, dict) or not _is_build_name(stamp.get("build")):
        return None
    if not (local / stamp["build"] / "index.html").is_file():
        return None
    return stamp


def kept_builds(stamp: dict[str, Any] | None) -> list[str]:
    """Return the earlier builds a stamp keeps, newest first."""
    kept = stamp.get("kept") if stamp else None
    return [name for name in kept if _is_build_name(name)] if isinstance(kept, list) else []


def write_stamp(local: pathlib.Path, stamp: dict[str, Any]) -> None:
    """Replace the stamp file in one step (temp file, then replace)."""
    temp = local / f"{STAMP_NAME}.tmp-{os.getpid()}"
    temp.write_text(json.dumps(stamp, indent=2) + "\n", encoding="utf-8")
    os.replace(temp, local / STAMP_NAME)


def _now() -> str:
    return datetime.datetime.now(datetime.timezone.utc).isoformat(timespec="seconds")


def packages_current(frontend: pathlib.Path) -> bool:
    """True when ``node_modules`` holds every package ``package-lock.json`` asks for.

    npm records what it installed in ``node_modules/.package-lock.json``. A lock file
    that changed after the last install (a pulled update added a package) shows up as a
    missing entry or another version. Optional packages are per platform and may be absent.
    """
    try:
        wanted = json.loads((frontend / "package-lock.json").read_text(encoding="utf-8"))
        installed = json.loads(
            (frontend / "node_modules" / ".package-lock.json").read_text(encoding="utf-8")
        )
    except (OSError, ValueError):
        return False
    wanted_packages = wanted.get("packages") if isinstance(wanted, dict) else None
    have = installed.get("packages") if isinstance(installed, dict) else None
    if not isinstance(wanted_packages, dict) or not isinstance(have, dict):
        return False
    for key, entry in wanted_packages.items():
        if not key or not isinstance(entry, dict) or entry.get("link"):
            continue
        found = have.get(key)
        if found is None:
            if entry.get("optional"):
                continue
            return False
        if not isinstance(found, dict) or found.get("version") != entry.get("version"):
            return False
    return True


class _BuildBusy(Exception):
    """Another update still held the build lock when the wait ran out."""


@contextlib.contextmanager
def build_lock(local: pathlib.Path) -> Iterator[int]:
    """Hold the one build lock of a checkout; wait while another update holds it.

    Gives the open lock handle, to hand to the guard of every command (``_guarded``).

    Two updates that ran at the same time would build, switch the stamp and remove old
    builds on top of each other. The operating system frees the lock when the last
    process that holds the handle ends, however it ends: this update, or the guard of a
    command that is still being stopped. So a crashed update never blocks the next one,
    and the next one never starts while a command of the crashed one still runs.
    The lock file itself is never deleted: a new file would be a second, separate lock.
    """
    local.mkdir(parents=True, exist_ok=True)
    handle = os.open(local / LOCK_NAME, os.O_CREAT | os.O_RDWR, 0o644)
    try:
        deadline = time.monotonic() + LOCK_WAIT_SECONDS
        told = False
        while True:
            try:
                fcntl.flock(handle, fcntl.LOCK_EX | fcntl.LOCK_NB)
                break
            except BlockingIOError:
                if time.monotonic() >= deadline:
                    raise _BuildBusy from None
            if not told:
                print(
                    "[orcha] another `orcha update` is building the portal screens of this"
                    " checkout — waiting for it to finish ...",
                    flush=True,
                )
                told = True
            time.sleep(_LOCK_POLL_SECONDS)
        yield handle
    finally:
        os.close(handle)  # frees the lock once no guard holds the handle either


def _warn(reason: str, fix: str) -> None:
    print(
        f"[orcha] warn: the portal screens were NOT rebuilt: {reason} {_KEPT} {fix}",
        file=sys.stderr,
    )


def _guarded(command: list[str], cwd: pathlib.Path, env: dict[str, str] | None, lock: int) -> int:
    """Run one command under the guard and return its exit code.

    The guard (``cli_portal_build_guard.py``) gets the lock handle and a pipe that this
    process keeps open. The pipe ends when this process closes it or ends in any way,
    ``kill -9`` included. The guard then stops the command and everything the command
    started, and only after that lets go of the lock.
    """
    guard = subprocess.Popen(
        [sys.executable, "-I", str(_GUARD), str(lock), *command],
        cwd=str(cwd),
        env=env,
        stdin=subprocess.PIPE,
        start_new_session=True,  # a signal sent to this update's group must not end the guard
        pass_fds=(lock,),
    )
    try:
        return guard.wait(timeout=STEP_TIMEOUT_SECONDS)
    finally:
        # Also on a time limit or Ctrl-C: end the pipe, then wait until the guard has
        # stopped everything. Nothing of the command runs on after this function returns.
        with contextlib.suppress(OSError):
            guard.stdin.close()
        try:
            guard.wait(timeout=GUARD_STOP_SECONDS)
        except subprocess.TimeoutExpired:
            guard.kill()
            guard.wait()


def _run(
    command: list[str], cwd: pathlib.Path, lock: int, env: dict[str, str] | None = None
) -> bool:
    # Flush first: when the output goes to a file or a pipe, Python holds its own lines back
    # and the command's output would appear ahead of the lines that announce it.
    print(f"        $ {' '.join(command)}", flush=True)
    try:
        return _guarded(command, cwd, env, lock) == 0
    except (OSError, subprocess.SubprocessError) as exc:
        print(f"[orcha] warn: `{' '.join(command)}` did not finish ({exc})", file=sys.stderr)
        return False


def _remove_leftovers(static: pathlib.Path) -> None:
    """Delete half-built folders an interrupted earlier run left behind.

    Only temporary build folders: the portal never served a file from one. The caller
    holds the build lock, so none of them belongs to an update that is still running.
    A finished build is removed in one place only, ``_prune``, after a newer one is in use.
    """
    for leftover in static.glob(f"{LOCAL_DIST}.tmp-*"):
        shutil.rmtree(leftover, ignore_errors=True)


def _prune(local: pathlib.Path) -> None:
    """Remove everything in the local folder that the stamp on disk does not name.

    What to keep is read from the stamp file at this moment, never from a value read
    earlier. So the build in use is never removed, whatever happened in between, and
    nothing is removed while no valid stamp exists.
    """
    stamp = read_stamp(local)
    if stamp is None:
        return
    keep = {stamp["build"], *kept_builds(stamp), STAMP_NAME, LOCK_NAME}
    try:
        children = list(local.iterdir())
    except OSError:
        return
    for child in children:
        if child.name in keep:
            continue
        if child.is_dir() and not child.is_symlink():
            shutil.rmtree(child, ignore_errors=True)
        else:
            try:
                child.unlink()
            except OSError:
                pass


def _publish(built: pathlib.Path, local: pathlib.Path, stamp: dict[str, Any]) -> None:
    """Put a finished build next to the earlier ones, then point the portal at it.

    The caller holds the build lock. The earlier builds to keep are read from the stamp
    on disk here, not passed in: a value read before the build started can be out of date.

    Nothing that is being served is moved or deleted before the stamp names the new
    build: the folder gets a new name and the stamp is replaced in one step. A run
    that stops anywhere before that step leaves the earlier stamp and its builds as
    they were. Only after the switch are the builds that fell out of the kept list
    removed.
    """
    name = stamp["build"]
    previous = read_stamp(local)
    earlier = [previous["build"], *kept_builds(previous)] if previous else []
    kept = [
        old
        for old in dict.fromkeys(earlier)
        if old != name and (local / old / "index.html").is_file()
    ]
    stamp = {**stamp, "kept": kept[:KEPT_BUILDS]}
    local.mkdir(exist_ok=True)
    target = local / name
    built.rename(target)
    try:
        write_stamp(local, stamp)
    except Exception:
        # The stamp was not replaced, so no page was ever sent to this folder. (A run
        # that is interrupted here leaves the folder; the next good build removes it.)
        shutil.rmtree(target, ignore_errors=True)
        raise
    _prune(local)


def _build(npm: str, frontend: pathlib.Path, out_dir: pathlib.Path, base: str, lock: int) -> bool:
    shutil.rmtree(out_dir, ignore_errors=True)
    env = {**os.environ, OUT_DIR_ENV: str(out_dir), BASE_ENV: base}
    built = _run([npm, "run", "build"], frontend, lock, env)
    return built and (out_dir / "index.html").is_file()


def _install_and_build(
    npm: str, frontend: pathlib.Path, out_dir: pathlib.Path, base: str, lock: int
) -> bool:
    """Install packages when needed, then build. Warn and return False on failure."""
    install_failed = (
        "installing the screen packages failed (`npm ci`, see the output above).",
        f"Fix the problem (it needs a network connection), {_RETRY}",
    )
    installed = False
    if not packages_current(frontend):
        print("[orcha] installing the screen packages (they changed since the last install) ...")
        if not _run([npm, "ci"], frontend, lock):
            _warn(*install_failed)
            return False
        installed = True
    print("[orcha] building the portal screens from source ...")
    if _build(npm, frontend, out_dir, base, lock):
        return True
    if not installed:
        # The package check is a comparison of two lock files; a damaged install passes it.
        print("[orcha] the build failed — reinstalling the screen packages and trying once more ...")
        if not _run([npm, "ci"], frontend, lock):
            _warn(*install_failed)
            return False
        if _build(npm, frontend, out_dir, base, lock):
            return True
    _warn(
        "the build failed (see the output above).",
        f"Fix the error in the screen source, {_RETRY}",
    )
    return False


def build_for_update(
    args: Any,
    *,
    source_root: Callable[[], pathlib.Path | None],
    which: Callable[[str], str | None] = shutil.which,
) -> str:
    """Bring the local portal bundle up to date with the screen source.

    Returns ``not_applicable``, ``skipped``, ``current``, ``built`` or ``failed``. Never
    raises and never stops the update.
    """
    if os.environ.get("ORCHA_SIDECAR") == "1":
        return "not_applicable"
    source = source_root()
    if source is None:
        return "not_applicable"
    portal = portal_dir(source)
    frontend = portal / "frontend"
    if not (frontend / "package.json").is_file():
        return "not_applicable"
    by_flag = getattr(args, "no_build", False)
    if by_flag or os.environ.get(SKIP_ENV) == "1":
        reason = "--no-build" if by_flag else f"{SKIP_ENV}=1"
        print(f"[orcha] skipping the portal screens build ({reason}).")
        return "skipped"
    try:
        return _bring_up_to_date(portal, frontend, which)
    except Exception as exc:
        _warn(f"an unexpected error stopped the build ({exc}).", f"Fix it, {_RETRY}")
        return "failed"


def _bring_up_to_date(
    portal: pathlib.Path, frontend: pathlib.Path, which: Callable[[str], str | None]
) -> str:
    static = portal / "static"
    try:
        # Everything from reading the stamp to removing old builds is one turn.
        with build_lock(static / LOCAL_DIST) as lock:
            return _bring_up_to_date_locked(static, frontend, which, lock)
    except _BuildBusy:
        _warn(
            "another `orcha update` is still building them for this checkout.",
            f"Wait for it to finish, {_RETRY}",
        )
        return "failed"


def _bring_up_to_date_locked(
    static: pathlib.Path, frontend: pathlib.Path, which: Callable[[str], str | None], lock: int
) -> str:
    local = static / LOCAL_DIST
    wanted = source_hash(frontend)
    base = file_sha256(static / "dist" / "index.html")
    stamp = read_stamp(local)
    if stamp is not None and stamp.get("source_sha256") == wanted:
        if stamp.get("base_index_sha256") != base:
            # A pull brought another shipped bundle; this build is from the same source.
            write_stamp(local, {**stamp, "base_index_sha256": base})
        print("[orcha] ✓ portal screens already match the source — no rebuild needed.")
        return "current"
    npm = which("npm")
    if not npm or not which("node"):
        _warn(
            "Node.js and npm are not installed, or not on your PATH.",
            f"Install Node.js (https://nodejs.org), {_RETRY}",
        )
        return "failed"
    _remove_leftovers(static)
    # The name is new on every build, so no page has ever loaded a file from it.
    name = f"{wanted[:8]}-{secrets.token_hex(4)}"
    out_dir = static / f"{LOCAL_DIST}.tmp-{os.getpid()}"
    try:
        if not _install_and_build(npm, frontend, out_dir, asset_base(name), lock):
            return "failed"
        new_stamp = {
            "build": name,
            "source_sha256": wanted,
            "base_index_sha256": base,
            "built_at": _now(),
        }
        _publish(out_dir, local, new_stamp)
    finally:
        shutil.rmtree(out_dir, ignore_errors=True)
    print("[orcha] ✓ portal screens rebuilt from source — reload the portal page to see them.")
    return "built"
