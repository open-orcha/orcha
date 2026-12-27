"""`orcha pair [--on | --off]`: whether paired phones can reach this native project.

Phone access opens a second, encrypted door on the network (portal_backend/phone_door.py).
Only a phone that was paired with a one-time code gets through it. The portal itself stays on
127.0.0.1 in both cases. A running portal changes at once, without a restart; otherwise the
choice is saved for the next `orcha up`. ``--off`` also closes the door when the portal does
not answer, by saving the choice and ending the portal process so that `orcha serve` starts
it again closed.
"""

from __future__ import annotations

import argparse
import json
import os
import pathlib
import signal
import sys
import urllib.error
import urllib.request
from typing import Optional

from . import cli_portal
from .cli_runtime_mode import NATIVE, config_path, detect_runtime, read_config
from .cli_serve import serve_running
from .cli_serve_support import read_state


def _restart_portal(root: pathlib.Path) -> bool:
    """End the supervised portal child so `orcha serve` starts it with the saved setting."""
    if not serve_running(root):
        return False
    pid = (read_state(root).get("children") or {}).get("portal", {}).get("pid")
    if not isinstance(pid, int):
        return False
    try:
        os.kill(pid, signal.SIGTERM)
    except (ProcessLookupError, PermissionError):
        return False
    return True


def _portal(cfg: dict, method: str, path: str, body: Optional[dict] = None) -> tuple[int, dict]:
    """(status, answer) of the running portal; status 0 when it does not answer."""
    url = f"http://localhost:{cfg.get('api_port')}/api/containers/{cfg.get('current_container_id')}/pairing/{path}"
    data = json.dumps(body).encode() if body is not None else None
    request = urllib.request.Request(url, data=data, method=method, headers={"Content-Type": "application/json"})
    try:
        with urllib.request.urlopen(request, timeout=30) as answer:
            return answer.status, json.loads(answer.read() or b"{}")
    except urllib.error.HTTPError as error:
        try:
            return error.code, json.loads(error.read() or b"{}")
        except ValueError:
            return error.code, {}
    except (OSError, ValueError):
        return 0, {}


def _message(answer: dict) -> str:
    detail = answer.get("detail")
    return str(detail.get("message") if isinstance(detail, dict) else detail or "")


def _show(cfg: dict) -> None:
    status, answer = _portal(cfg, "GET", "phones")
    if status != 200:
        print(f"[orcha] phone access: {'on' if cli_portal.phone_access(cfg) else 'off'} (the portal is not running)")
        return
    if answer.get("open"):
        print(f"[orcha] phone access: on, port {answer.get('port')}, paired phones only")
    elif answer.get("enabled"):
        print(f"[orcha] phone access: on, but closed: {answer.get('reason')}")
    else:
        print("[orcha] phone access: off (this computer only)")
    phones = answer.get("phones") or []
    print(f"[orcha] paired phones: {len(phones)}")
    for phone in phones:
        print(f"  {phone.get('label')} ({phone.get('person')}), last used {phone.get('last_used_at') or 'never'}")


def cmd_pair(args: argparse.Namespace) -> None:
    root = pathlib.Path(args.project_dir or pathlib.Path.cwd()).resolve()
    if not config_path(root).exists():
        sys.exit(f"error: no Orcha project in {root} — run `orcha init` first.")
    cfg = read_config(root)
    if detect_runtime(root, cfg) != NATIVE:
        print("[orcha] this project runs on Docker, which phones cannot reach. Move it with "
              "`orcha migrate-runtime` to pair a phone.")
        return
    if not (args.on or args.off):
        return _show(cfg)
    status, answer = _portal(cfg, "PUT", "access", {"enabled": bool(args.on)})
    if status == 200:
        if args.on:
            print(f"[orcha] phone access is on, port {answer.get('port')}. Pair a phone: Settings > "
                  "Devices & pairing, in the portal on this computer.")
            print("[orcha] if macOS asks whether Python may accept incoming connections, choose Allow.")
        else:
            print("[orcha] phone access is off. No device on the network can reach this project.")
        return
    if args.on and status not in (0, 404, 405):
        sys.exit(f"error: phone access did not turn on. {_message(answer)}")
    # The portal is not running, or it is an older one that does not know the route. Save the
    # choice; for "off", also end the running process so that it comes back closed.
    cfg = {**cfg, "bind": "loopback", "phone_access": bool(args.on)}
    if args.on and not cfg.get("phone_port"):
        from .cli_stacks_registry import free_phone_port
        cfg["phone_port"] = free_phone_port()
    cli_portal.write_project_config(root, cfg)
    restarted = _restart_portal(root)
    print(f"[orcha] phone access is {'on' if args.on else 'off'}"
          + ("; the portal is restarting." if restarted else ". Run `orcha up` to apply it."))
