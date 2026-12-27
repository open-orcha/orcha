"""The listener of the phone door: limits for callers that are not paired, and a real "off".

Real sockets and real TLS on 127.0.0.1, in this process, with short times.
"""

import asyncio
import contextlib
import os
import socket
import ssl
import threading

import pytest
import pytest_asyncio
import uvicorn

import main
from portal_backend import door_certificate, phone_door, phone_door_listener, phone_door_server
from portal_backend.phone_door_server import PhoneAccess

PHONE = {"device_id": "d", "agent_id": "a", "container_id": "c"}
GET = b"GET /api/containers HTTP/1.1\r\nHost: x\r\n"


class SlowApp:
    """The routes of the portal, but every answer takes a second."""

    routes = main.app.routes

    async def __call__(self, scope, receive, send):
        assert phone_door_listener.CONNECTION_SCOPE_KEY not in scope
        await asyncio.sleep(1)
        await send({"type": "http.response.start", "status": 200, "headers": [(b"content-length", b"2")]})
        await send({"type": "http.response.body", "body": b"ok"})


LARGE = 6 * 1024 * 1024 + 400_000


class LargeApp:
    routes = main.app.routes
    left = None  # what still waits in this process when the route is done, above and below TLS

    async def __call__(self, scope, receive, send):
        await send({"type": "http.response.start", "status": 200, "headers": [
            (b"content-length", str(LARGE).encode())]})
        await send({"type": "http.response.body", "body": b"x" * LARGE})
        tls_transport = self.connection.transport
        self.left = [t.get_write_buffer_size() for t in (tls_transport, tls_transport._ssl_protocol._transport)]


@pytest_asyncio.fixture
async def door(monkeypatch, tmp_path):
    monkeypatch.setenv("ORCHA_PHONE_DOOR_DIR", str(tmp_path / "door"))
    monkeypatch.setattr(phone_door_listener, "WAIT_SECONDS", 0.5)
    monkeypatch.setattr(phone_door.PhoneDoor, "_phone", staticmethod(lambda key: PHONE if key == "good" else None))
    monkeypatch.setattr(phone_door.PhoneDoor, "_still_paired", staticmethod(lambda device: True))
    with socket.socket() as probe:
        probe.bind(("", 0))
        port = probe.getsockname()[1]
    access = PhoneAccess()
    access.configure(SlowApp(), port, True)
    await access.run_in_loop()
    assert access.open, access.reason
    yield access
    await access._stop()


async def tcp(door):
    return await asyncio.open_connection("127.0.0.1", door.port)


async def tls(door):
    context = ssl.SSLContext(ssl.PROTOCOL_TLS_CLIENT)
    context.check_hostname, context.verify_mode = False, ssl.CERT_NONE
    return await asyncio.open_connection("127.0.0.1", door.port, ssl=context)


async def ask_for_the_large_answer(door, *headers):
    """The answer is much larger than what the system keeps for a slow reader."""
    door._door.app = LargeApp()
    connected = door._listener._protocol

    def remember(connection, **settings):
        door._door.app.connection = connection
        return connected(connection, **settings)

    door._listener._protocol = remember
    sock = socket.socket()
    sock.setsockopt(socket.SOL_SOCKET, socket.SO_RCVBUF, 32768)
    sock.setblocking(False)
    await asyncio.get_running_loop().sock_connect(sock, ("127.0.0.1", door.port))
    context = ssl.SSLContext(ssl.PROTOCOL_TLS_CLIENT)
    context.check_hostname, context.verify_mode = False, ssl.CERT_NONE
    reader, writer = await asyncio.open_connection(sock=sock, ssl=context, server_hostname="", limit=32768)
    writer.write(b"\r\n".join([GET.rstrip(), b"Authorization: Bearer good", *headers, b"", b""]))
    return reader, writer


async def ended(reader, seconds=3.0):
    """The other side closed this connection."""
    with contextlib.suppress(OSError):
        while await asyncio.wait_for(reader.read(65536), seconds):
            pass
    return True


async def test_a_connection_without_a_request_ends(door):
    waiting = [await tcp(door), await tls(door)]
    head, slow_body, later = await tls(door), await tls(door), await tls(door)
    head[1].write(GET)  # a head without its end
    slow_body[1].write(b"POST /api/pair/start HTTP/1.1\r\nHost: x\r\nContent-Length: 90\r\n\r\n{")
    later[1].write(GET + b"\r\n")  # one full request, and then a head without its end
    assert b"401" in await asyncio.wait_for(later[0].readline(), 3)
    later[1].write(GET)
    for reader, _ in (*waiting, head, slow_body, later):
        assert await ended(reader)
    assert not door._listener.connections


async def test_each_step_of_the_pairing_gets_its_own_time(door):
    """A phone may send all steps on one connection; together they may take longer than one limit."""
    async def quick(scope, receive, send):
        await send({"type": "http.response.start", "status": 200, "headers": [(b"content-length", b"2")]})
        await send({"type": "http.response.body", "body": b"ok"})

    door._door.app = quick
    reader, writer = await tls(door)
    for _ in range(4):  # 1.2 seconds; the limit here is 0.5
        writer.write(b"POST /api/pair/start HTTP/1.1\r\nHost: x\r\nContent-Length: 2\r\n\r\n{}")
        assert b"200" in await asyncio.wait_for(reader.readline(), 3)
        await reader.readuntil(b"ok")
        await asyncio.sleep(0.3)
    assert await ended(reader)  # and without a next step it ends


async def test_a_removed_phone_does_not_keep_the_places_of_a_paired_one(door):
    """A pairing step carries no key, so it takes away what an earlier request with a key had given."""
    async def quick(scope, receive, send):
        await send({"type": "http.response.start", "status": 200, "headers": [(b"content-length", b"2")]})
        await send({"type": "http.response.body", "body": b"ok"})

    door._door.app = quick
    reader, writer = await tls(door)
    writer.write(GET + b"Authorization: Bearer good\r\n\r\n")
    await asyncio.wait_for(reader.readuntil(b"ok"), 3)
    (connection,) = door._listener.connections
    assert connection.paired and connection not in door._listener._waiting
    writer.write(b"POST /api/pair/start HTTP/1.1\r\nHost: x\r\nContent-Length: 2\r\n\r\n{}")
    await asyncio.wait_for(reader.readuntil(b"ok"), 3)
    assert not connection.paired and connection in door._listener._waiting
    assert await ended(reader, 2.0)  # the limit here is 0.5; a paired one would stay for 5


async def test_a_request_of_a_paired_phone_may_take_longer(door):
    reader, writer = await tls(door)
    writer.write(GET + b"Authorization: Bearer good\r\n\r\n")
    assert b"200" in await asyncio.wait_for(reader.readline(), 5)  # after a second; the limit here is half of that


@pytest.mark.parametrize("headers", [(), (b"Connection: close",)])
async def test_a_slow_phone_gets_all_of_a_large_answer(door, headers, monkeypatch):
    monkeypatch.setattr(phone_door_listener, "SEND_SECONDS", 3.0)
    reader, _ = await ask_for_the_large_answer(door, *headers)
    await reader.readuntil(b"\r\n\r\n")
    app, got, paused = door._door.app, 0, False
    while got < LARGE:
        data = await asyncio.wait_for(reader.read(32768), 5)
        assert data, f"ended after {got} bytes"
        got += len(data)
        await asyncio.sleep(0.005)
        if app.left and not paused:  # the route is done, the end of the answer is still on its way
            paused = True
            await asyncio.sleep(1.0)  # longer than WAIT_SECONDS here, shorter than SEND_SECONDS
    assert paused and sum(app.left) <= 160 * 1024


async def test_a_phone_that_takes_nothing_of_its_answer_does_not_keep_its_place(door, monkeypatch):
    monkeypatch.setattr(phone_door_listener, "SEND_SECONDS", 1.0)
    reader, writer = await ask_for_the_large_answer(door)
    await reader.readuntil(b"\r\n\r\n")
    await asyncio.sleep(0.7)
    assert len(door._listener.connections) == 1  # longer than a caller without a key may wait
    await asyncio.sleep(1.5)
    assert not door._listener.connections and not door._door._open
    writer.close()


async def test_a_second_request_counts_while_the_first_one_ends(door):
    """The next request can start on the same connection before the work of the last one is over."""
    connection = phone_door_listener.Connection(door._listener, "a")
    connection.admitted()
    connection.admitted()
    connection.answered()
    assert connection.timer is None
    connection.answered()
    left = connection.timer.when() - asyncio.get_running_loop().time()
    assert left > phone_door_listener.SEND_SECONDS - 1 > phone_door_listener.WAIT_SECONDS
    connection.lost()


async def test_a_flood_does_not_end_the_connection_of_a_paired_phone(door, monkeypatch):
    monkeypatch.setattr(phone_door_listener, "WAIT_SECONDS", 30)
    reader, writer = await tls(door)
    for _ in range(2):  # the second time on the same connection, after the flood
        writer.write(GET + b"Authorization: Bearer good\r\n\r\n")
        assert b"200" in await asyncio.wait_for(reader.readline(), 5)
        await reader.readuntil(b"ok")
        flood = [await tcp(door) for _ in range(phone_door_listener.MAX_WAITING_PER_ADDRESS * 2)]
        await asyncio.sleep(0.1)
    for _, stranger in flood:
        stranger.close()


async def test_many_open_connections_do_not_keep_a_phone_out(door):
    flood = [await tcp(door) for _ in range(phone_door_listener.MAX_WAITING_PER_ADDRESS + 40)]
    await asyncio.sleep(0.1)
    assert len(door._listener.connections) <= phone_door_listener.MAX_WAITING_PER_ADDRESS
    reader, writer = await tls(door)
    writer.write(GET + b"Authorization: Bearer good\r\n\r\n")
    assert b"200" in await asyncio.wait_for(reader.readline(), 5)
    for reader, _ in flood:
        assert await ended(reader)


async def test_the_total_of_waiting_connections_is_limited(door, monkeypatch):
    monkeypatch.setattr(phone_door_listener, "MAX_WAITING_PER_ADDRESS", 1000)
    flood = [await tcp(door) for _ in range(phone_door_listener.MAX_WAITING + 40)]
    await asyncio.sleep(0.1)
    assert len(door._listener.connections) <= phone_door_listener.MAX_WAITING
    for reader, _ in flood:
        assert await ended(reader)


async def test_a_burst_leaves_no_place_taken(door):
    """More connections than places, all accepted before one of them runs its first step."""
    loop, listener, pairs = asyncio.get_running_loop(), door._listener, []
    listener._task.cancel()
    waiting = asyncio.Queue()
    for _ in range(phone_door_listener.MAX_WAITING_PER_ADDRESS * 3):
        ours, theirs = socket.socketpair()
        pairs.append(ours)
        waiting.put_nowait((theirs, ("10.0.0.9", 1)))

    class Loop:
        """The real loop, but accept never lets another task in."""
        def __getattr__(self, name):
            return getattr(loop, name)

        async def sock_accept(self, _):
            return waiting.get_nowait()

    listener._loop = Loop()
    with contextlib.suppress(asyncio.QueueEmpty):
        await listener._accept()
    listener._loop = loop
    assert len(listener.connections) > phone_door_listener.MAX_WAITING_PER_ADDRESS
    await asyncio.sleep(1.5)
    assert not listener.connections and not listener._waiting
    for ours in pairs:
        ours.setblocking(False)
        with contextlib.suppress(ConnectionError):
            assert ours.recv(1) == b""  # closed, not only forgotten
        ours.close()


async def test_off_also_ends_a_connection_that_is_not_encrypted_yet(door, monkeypatch):
    monkeypatch.setattr(phone_door_listener, "WAIT_SECONDS", 30)
    before, _ = await tcp(door)
    encrypted, writer = await tls(door)
    working, busy = await tls(door)
    busy.write(GET + b"Authorization: Bearer good\r\n\r\n")
    await asyncio.sleep(0.2)
    gate = door._door
    await door._stop()
    assert gate.closed and not door.open
    for reader in (before, encrypted, working):
        assert await ended(reader, 1.0)
    with pytest.raises(OSError):
        await tcp(door)


async def test_off_counts_also_while_the_door_still_opens(monkeypatch, tmp_path):
    monkeypatch.setenv("ORCHA_PHONE_DOOR_DIR", str(tmp_path / "door"))
    (tmp_path / ".claude").mkdir()
    (tmp_path / ".claude" / "orcha.json").write_text("{}")
    monkeypatch.setenv("ORCHA_LOCAL_REPO_DIR", str(tmp_path))
    real, at_work, go_on = door_certificate.ensure_certificate, threading.Event(), threading.Event()

    def slow():
        at_work.set()
        go_on.wait(5)
        return real()

    monkeypatch.setattr(phone_door_server, "ensure_certificate", slow)
    with socket.socket() as probe:
        probe.bind(("", 0))
        port = probe.getsockname()[1]
    access = PhoneAccess()
    access.configure(SlowApp(), port, True)
    starting = asyncio.ensure_future(access.run_in_loop())
    await asyncio.to_thread(at_work.wait, 5)
    await asyncio.to_thread(access.set_enabled, False)
    go_on.set()
    await starting
    assert not access.open and access._listener is None
    with pytest.raises(OSError):
        await asyncio.open_connection("127.0.0.1", port)
    await asyncio.to_thread(access.set_enabled, True)  # and On works after it
    assert access.open
    await access._stop()


async def test_off_while_the_server_of_the_door_starts(monkeypatch, tmp_path):
    """The step after the certificate. The portal on this computer must come up, with the door closed."""
    monkeypatch.setenv("ORCHA_PHONE_DOOR_DIR", str(tmp_path / "door"))
    (tmp_path / ".claude").mkdir()
    (tmp_path / ".claude" / "orcha.json").write_text("{}")
    monkeypatch.setenv("ORCHA_LOCAL_REPO_DIR", str(tmp_path))
    real, at_work, go_on = uvicorn.Server.startup, asyncio.Event(), asyncio.Event()

    async def slow(self, sockets=None):
        at_work.set()
        await go_on.wait()
        await real(self, sockets)

    monkeypatch.setattr(uvicorn.Server, "startup", slow)
    with socket.socket() as probe:
        probe.bind(("", 0))
        port = probe.getsockname()[1]
    access = PhoneAccess()
    access.configure(SlowApp(), port, True)
    starting = asyncio.ensure_future(access.run_in_loop())
    await asyncio.wait_for(at_work.wait(), 5)
    await asyncio.to_thread(access.set_enabled, False)
    await asyncio.sleep(0.05)  # the start looks at its task again
    go_on.set()
    await asyncio.wait_for(starting, 5)  # no error reaches the start of the portal
    assert not access.open and access._listener is None and access._task is None
    with pytest.raises(OSError):
        await asyncio.open_connection("127.0.0.1", port)


async def test_a_closed_door_answers_nothing(door):
    gate, sent = door._door, []
    gate.closed = True

    async def send(message):
        sent.append(message)

    await gate({"type": "http", "method": "GET", "path": "/api/containers", "headers": [
        (b"authorization", b"Bearer good")]}, None, send)
    assert sent[0]["status"] == 503


# ---- the certificate file ----

def test_key_and_certificate_are_one_private_file(monkeypatch, tmp_path):
    monkeypatch.setenv("ORCHA_PHONE_DOOR_DIR", str(tmp_path / "door"))
    path, first = door_certificate.ensure_certificate()
    assert os.listdir(path.parent).count(path.name) == 1 and path.stat().st_mode & 0o777 == 0o600
    assert {p.name for p in path.parent.iterdir()} == {path.name, ".lock"}
    assert door_certificate.ensure_certificate() == (path, first)  # every start keeps the same one
    path.chmod(0o644)
    with pytest.raises(door_certificate.CertificateError, match="chmod 600"):
        door_certificate.ensure_certificate()
    path.chmod(0o600)
    path.write_text("damaged")
    with pytest.raises(door_certificate.CertificateError, match="cannot be used"):
        door_certificate.ensure_certificate()
