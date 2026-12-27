"""The listener of the phone door: limits for callers that are not paired, and a real "off".

Real sockets and real TLS on 127.0.0.1, in this process, with short times.
"""

import asyncio
import contextlib
import os
import socket
import ssl

import pytest
import pytest_asyncio

import main
from portal_backend import door_certificate, phone_door, phone_door_listener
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


async def test_a_request_of_a_paired_phone_may_take_longer(door):
    reader, writer = await tls(door)
    writer.write(GET + b"Authorization: Bearer good\r\n\r\n")
    assert b"200" in await asyncio.wait_for(reader.readline(), 5)  # after a second; the limit here is half of that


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
