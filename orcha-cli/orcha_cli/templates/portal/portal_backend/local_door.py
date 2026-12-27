"""The local door: the portal as seen by this computer, on 127.0.0.1 only.

Listening on loopback keeps other devices out. Two callers could still come in through the
person's own browser, and this gate stops both: another website (Origin, Sec-Fetch-Site) and
a name that was made to point at 127.0.0.1 (Host, DNS rebinding). Programs on this computer
(CLI, notifier, agents, the Mac app) send neither header and are not affected.
"""

from __future__ import annotations

import json
import os
from typing import Optional

DOOR_SCOPE_KEY = "orcha.door"
# Browsers and the system fix these names to this computer. Every other name can be answered by
# the network it is on, so a fixed Docker name (host.docker.internal) must never be added here.
LOCAL_NAMES = ("localhost", "127.0.0.1", "[::1]")
# An agent in the Docker sandbox uses a random name of its own project (`sandbox_host` in
# orcha.json). Only programs may: a browser always sends Accept-Language, also where it leaves
# out Origin and Sec-Fetch-Site (a GET over plain HTTP).
# This keeps websites and other devices out, not the agent: it runs programs and has the whole
# local API, and a program can write any Host it wants.
BROWSER_HEADERS = (b"accept-language", b"origin", b"referer", b"sec-fetch-site", b"sec-fetch-mode")
SLACK_HOST_ENV = "ORCHA_SLACK_PUBLIC_HOST"
SLACK_PATHS = frozenset({"/api/slack/commands", "/api/slack/interactions"})
VOICE_SUFFIX = "/voice/stream"  # the Mac app dictates from its own file:// page
FRAME_POLICY = b"frame-ancestors 'self'"


def header(scope, name: bytes) -> Optional[str]:
    """The one value of a header; a repeated header is joined, so it can never match."""
    values = [v.decode("latin-1") for k, v in scope.get("headers", []) if k.lower() == name]
    return ",".join(values) if values else None


async def refuse(scope, receive, send, status: int, detail) -> None:
    """The same small answer for HTTP and for a WebSocket that is not open yet."""
    body = json.dumps({"detail": detail}).encode()
    headers = [(b"content-type", b"application/json"), (b"content-length", str(len(body)).encode()),
               (b"cache-control", b"no-store")]
    if scope["type"] == "websocket":
        if "websocket.http.response" in (scope.get("extensions") or {}):
            await send({"type": "websocket.http.response.start", "status": status, "headers": headers})
            await send({"type": "websocket.http.response.body", "body": body})
        else:
            await send({"type": "websocket.close", "code": 4401 if status == 401 else 4403})
        return
    await send({"type": "http.response.start", "status": status, "headers": headers})
    await send({"type": "http.response.body", "body": body})


class LocalDoor:
    def __init__(self, app, port: int, slack_host: Optional[str] = None, sandbox_host: Optional[str] = None):
        self.app = app
        self.sandbox_host = f"{sandbox_host}:{port}".lower() if sandbox_host else None
        self.hosts = frozenset(f"{name}:{port}" for name in LOCAL_NAMES) | (
            frozenset(LOCAL_NAMES) if port == 80 else frozenset())
        self.slack_host = (slack_host if slack_host is not None
                           else os.environ.get(SLACK_HOST_ENV) or "").strip().lower()

    def _sandbox(self, host: str) -> bool:
        return self.sandbox_host is not None and host == self.sandbox_host

    def _refusal(self, scope) -> Optional[str]:
        host = (header(scope, b"host") or "").strip().lower()
        if self.slack_host and host == self.slack_host:
            # A public name that somebody pointed at this computer for Slack. Both routes
            # check Slack's signature; nothing else is reachable under that name.
            if scope["type"] == "http" and scope["method"] == "POST" and scope["path"] in SLACK_PATHS:
                return None
            return "this address is only for Slack"
        if self._sandbox(host):
            if any(header(scope, name) is not None for name in BROWSER_HEADERS):
                return ("this name is only for programs of an agent in the sandbox. A browser opens "
                        "http://localhost; a script leaves out Accept-Language and Sec-Fetch-Mode (use curl)")
            return None
        if host not in self.hosts:
            return "open the portal as http://localhost on this computer"
        origin = header(scope, b"origin")
        if origin is not None and origin.lower() != f"http://{host}":
            voice = scope["type"] == "websocket" and scope["path"].endswith(VOICE_SUFFIX)
            if not (voice and origin == "file://"):
                return "another website may not use this portal"
        site = (header(scope, b"sec-fetch-site") or "none").lower()
        if site not in ("same-origin", "none") and scope["type"] == "http":
            page = (scope["method"] == "GET" and header(scope, b"sec-fetch-mode") == "navigate"
                    and header(scope, b"sec-fetch-dest") == "document")
            if not page:
                return "another website may not use this portal"
        return None

    async def __call__(self, scope, receive, send):
        if scope["type"] not in ("http", "websocket"):
            return await self.app(scope, receive, send)
        reason = self._refusal(scope)
        if reason:
            return await refuse(scope, receive, send, 403, {"reason": "not_local", "message": reason})

        async def framed(message):
            if message["type"] == "http.response.start":
                headers = list(message.get("headers", []))
                if not any(k.lower() == b"content-security-policy" for k, _ in headers):
                    headers.append((b"content-security-policy", FRAME_POLICY))
                headers.append((b"x-frame-options", b"SAMEORIGIN"))
                message = {**message, "headers": headers}
            await send(message)

        # "sandbox" is not "local": pairing codes and the list of phones are for http://localhost
        host = (header(scope, b"host") or "").strip().lower()
        door = "sandbox" if self._sandbox(host) else "local"
        await self.app({**scope, DOOR_SCOPE_KEY: door}, receive, framed)
