"""A safety net below the two doors: no open portal by accident.

`orcha portal` serves the application through the local door and the phone door. Somebody who
starts the application by hand on an open address (``uvicorn main:app --host 0.0.0.0``) goes
around both. This middleware refuses such a request. Two set-ups are meant to listen beyond
loopback and stay as they are: behind the sign-in proxy (ORCHA_TRUST_PROXY_USER=1), and the
Docker image (ORCHA_IN_CONTAINER=1), whose port the compose file publishes on 127.0.0.1.
"""

from __future__ import annotations

import ipaddress
import os

from portal_backend.local_door import DOOR_SCOPE_KEY, refuse


def _reached_from_outside(scope) -> bool:
    server = scope.get("server")
    try:
        address = ipaddress.ip_address(str(server[0]))
    except (TypeError, IndexError, ValueError):
        return False  # a unix socket or a test client, not an address on a network
    mapped = getattr(address, "ipv4_mapped", None)
    return not (mapped or address).is_loopback


class DoorGuard:
    def __init__(self, app):
        self.app = app

    async def __call__(self, scope, receive, send):
        if (scope["type"] in ("http", "websocket") and not scope.get(DOOR_SCOPE_KEY)
                and (os.environ.get("ORCHA_TRUST_PROXY_USER") or "").strip() != "1"
                and (os.environ.get("ORCHA_IN_CONTAINER") or "").strip() != "1"
                and _reached_from_outside(scope)):
            return await refuse(scope, receive, send, 403, {
                "reason": "no_door", "message": "start this portal with `orcha up` or `orcha portal`"})
        await self.app(scope, receive, send)
