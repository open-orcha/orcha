"""Accepts the network connections of the phone door, and limits callers that are not paired.

Both doors share one process. A device that only opens connections could use up the open-file
limit of that process, and the portal on this computer would stop too. uvicorn's own limit
counts requests, not connections, so the accept loop is here:

- a connection that waits for a request to be let through ends after ``WAIT_SECONDS``; the TLS
  handshake counts, and the time between two requests also;
- the number of waiting connections is limited, in total and for each address. When there are
  too many, the one that waited longest ends, so a phone still gets in during a flood;
- a request of a paired phone may take as long as it needs (a live stream). After it, only the
  longer ``SEND_SECONDS`` ends the connection, because the end of the answer may still be on its
  way. At most about 160 KB is: a large answer goes out in pieces. Written at once, all of it
  would wait below TLS, where its size is not visible, and a slow phone would lose the rest.
"""

from __future__ import annotations

import asyncio
import contextlib
import socket
from typing import Optional

CONNECTION_SCOPE_KEY = "orcha.connection"
WAIT_SECONDS = 10.0
MAX_WAITING = 64
MAX_WAITING_PER_ADDRESS = 24  # one iPhone opens up to 18 at once: 3 sessions with 6 each
MAX_CONNECTIONS = 256
SEND_SECONDS = 30.0  # a paired phone that takes nothing of its answer for this long is gone
PIECE = 32 * 1024
WANTED_FILES = 4096


def raise_file_limit() -> int:
    """Allow this process more open files (macOS gives 256). Returns the limit now in force."""
    import resource

    soft, hard = resource.getrlimit(resource.RLIMIT_NOFILE)
    wanted = WANTED_FILES if hard == resource.RLIM_INFINITY else min(WANTED_FILES, hard)
    if soft != resource.RLIM_INFINITY and soft < wanted:
        with contextlib.suppress(OSError, ValueError):
            resource.setrlimit(resource.RLIMIT_NOFILE, (wanted, hard))
            soft = wanted
    return WANTED_FILES if soft == resource.RLIM_INFINITY else soft


class Connection:
    """One accepted connection. The phone door says when a request on it was let through."""

    def __init__(self, listener: "PhoneListener", address: str):
        self._listener, self.address = listener, address
        self.transport: Optional[asyncio.Transport] = None
        self.task: Optional[asyncio.Task] = None
        self.timer: Optional[asyncio.TimerHandle] = None
        self.opening = False
        self.ended = False
        self.paired = False  # carried a request of a paired phone
        self._requests = 0  # of a paired phone; the next one may start before the last one ended

    def admitted(self) -> None:
        self.paired = True
        self._requests += 1
        self._listener.not_waiting(self)

    def answered(self) -> None:
        self._requests -= 1
        self.wait_again()

    def wait_again(self) -> None:
        """A new time limit, unless a request on it is still at work."""
        if not self.ended and not self._requests:
            self._listener.waiting(self)

    async def send(self, send, message) -> None:
        """Send one ASGI message in pieces, each as soon as the phone took the ones before it."""
        body = message.get("body", b"") if message["type"] == "http.response.body" else b""
        more = message.get("more_body", False)
        try:
            for start in range(0, len(body), PIECE):
                last = start + PIECE >= len(body)
                piece = {**message, "body": body[start:start + PIECE], "more_body": more or not last}
                await asyncio.wait_for(send(piece), SEND_SECONDS)
            if not body:
                await asyncio.wait_for(send(message), SEND_SECONDS)
        except asyncio.TimeoutError:
            self.end()

    def end(self) -> None:
        """Close it now, in whatever state it is."""
        self.ended = True
        self._listener.not_waiting(self)
        if self.transport is not None:
            self.transport.abort()
        elif self.opening:
            self.task.cancel()  # still in the TLS handshake

    def lost(self) -> None:
        self.ended = True
        self._listener.not_waiting(self)
        self._listener.connections.discard(self)


def _with_connection(base):
    """uvicorn's HTTP protocol, which also tells the phone door on which connection it runs."""

    class PhoneProtocol(base):
        def __init__(self, connection: Connection, **settings):
            super().__init__(**settings)
            self._phone_connection = connection
            app = self.app

            async def with_connection(scope, receive, send):
                async def in_pieces(message):
                    await connection.send(send, message)

                await app({**scope, CONNECTION_SCOPE_KEY: connection}, receive, in_pieces)

            self.app = with_connection

        def connection_made(self, transport):
            transport.set_write_buffer_limits(high=PIECE)  # so send() waits for a slow phone
            super().connection_made(transport)
            self._phone_connection.transport = transport
            if self._phone_connection.ended:
                transport.abort()

        def connection_lost(self, exc):
            super().connection_lost(exc)
            self._phone_connection.lost()

    return PhoneProtocol


class PhoneListener:
    def __init__(self, sock: socket.socket, server, files: int = WANTED_FILES):
        """``server`` is a started uvicorn.Server without a socket of its own."""
        self._sock, self._server = sock, server
        self._protocol = _with_connection(server.config.http_protocol_class)
        self._limit = max(8, min(MAX_CONNECTIONS, files // 2))
        self._waiting_limit = min(MAX_WAITING, max(4, self._limit // 2))
        self._waiting: dict[Connection, None] = {}  # in the order in which they began to wait
        self.connections: set[Connection] = set()
        self._loop = asyncio.get_running_loop()
        self._task = self._loop.create_task(self._accept())

    async def _accept(self) -> None:
        while True:
            try:
                sock, peer = await self._loop.sock_accept(self._sock)
            except OSError:  # for example no free file; the listener itself stays good
                await asyncio.sleep(0.5)
                continue
            if len(self.connections) >= self._limit:
                if not self._waiting:
                    sock.close()
                    continue
                next(iter(self._waiting)).end()
            connection = Connection(self, str(peer[0]))
            self.connections.add(connection)
            self.waiting(connection)
            connection.task = self._loop.create_task(self._open(connection, sock))

    async def _open(self, connection: Connection, sock: socket.socket) -> None:
        config = self._server.config
        if connection.ended:  # before this first step: end() leaves it to here, so nothing is lost
            sock.close()
            return connection.lost()
        connection.opening = True
        try:
            await self._loop.connect_accepted_socket(
                lambda: self._protocol(connection, config=config, server_state=self._server.server_state,
                                       app_state=self._server.lifespan.state),
                sock, ssl=config.ssl, ssl_handshake_timeout=WAIT_SECONDS)
        except Exception:  # noqa: BLE001 - no TLS, a wrong handshake, or gone: nothing to answer
            pass
        finally:
            if connection.transport is None:
                connection.lost()

    # ---- which connections wait for a request that is let through ----

    def waiting(self, connection: Connection) -> None:
        self.not_waiting(connection)
        connection.timer = self._loop.call_later(SEND_SECONDS if connection.paired else WAIT_SECONDS, connection.end)
        if connection.paired:
            return  # a flood of others does not end it
        self._waiting[connection] = None
        same = [one for one in self._waiting if one.address == connection.address]
        if len(same) > MAX_WAITING_PER_ADDRESS:
            same[0].end()
        elif len(self._waiting) > self._waiting_limit:
            next(iter(self._waiting)).end()

    def not_waiting(self, connection: Connection) -> None:
        self._waiting.pop(connection, None)
        if connection.timer is not None:
            connection.timer.cancel()
            connection.timer = None

    def close(self) -> None:
        """No new connection, and none of the present ones, from this moment."""
        self._task.cancel()
        self._sock.close()
        for connection in list(self.connections):
            connection.end()
