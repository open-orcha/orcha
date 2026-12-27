"""The terminal service answers only the portal page of this computer."""

import asyncio

import pytest
import websockets

from orcha_cli import terminal_bridge

PORTAL = "http://localhost:8004"


@pytest.fixture
def reached(monkeypatch):
    calls = []

    async def handle(ws, api_base, base_cwd, quiet=True):
        calls.append(1)
        await ws.send("ok")

    monkeypatch.setattr(terminal_bridge, "handle_connection", handle)
    monkeypatch.delenv("ORCHA_TRUST_PROXY_USER", raising=False)
    monkeypatch.delenv("ORCHA_TERMINAL_ORIGINS", raising=False)
    return calls


async def _connect(unused_tcp_port, origin, host=None, folder="."):
    server = asyncio.ensure_future(terminal_bridge.serve_bridge(PORTAL, folder, port=unused_tcp_port))
    try:
        for _ in range(100):
            try:
                kwargs = {"origin": origin}
                uri = f"ws://127.0.0.1:{unused_tcp_port}/terminal"
                if host:  # connect to this computer, but ask for another name
                    uri, kwargs = f"ws://{host}/terminal", {**kwargs, "host": "127.0.0.1", "port": unused_tcp_port}
                async with websockets.connect(uri, **kwargs) as ws:
                    try:
                        return await ws.recv()
                    except websockets.ConnectionClosed as closed:
                        return closed.rcvd.code
            except OSError:
                await asyncio.sleep(0.02)
    finally:
        server.cancel()


@pytest.mark.parametrize("origin", [PORTAL, "http://127.0.0.1:8004"])
async def test_the_portal_page_opens_a_terminal(reached, unused_tcp_port, origin):
    assert await _connect(unused_tcp_port, origin) == "ok"


@pytest.mark.parametrize("origin", [None, "http://evil.example", "http://localhost:3000", "null", "https://localhost:8004",
                                    "http://localhost:4180"])
async def test_another_page_does_not(reached, unused_tcp_port, origin):
    assert await _connect(unused_tcp_port, origin) == 4403 and not reached


async def test_a_name_that_points_at_this_computer_does_not(reached, unused_tcp_port):
    assert await _connect(unused_tcp_port, PORTAL, host="evil.example") == 4403 and not reached


async def test_behind_the_local_sign_in_proxy(reached, unused_tcp_port, monkeypatch):
    monkeypatch.setenv("ORCHA_TRUST_PROXY_USER", "1")
    assert await _connect(unused_tcp_port, "http://localhost:4180") == "ok"


async def test_a_configured_public_address(reached, unused_tcp_port, monkeypatch):
    monkeypatch.setenv("ORCHA_TRUST_PROXY_USER", "1")
    monkeypatch.setenv("ORCHA_TERMINAL_ORIGINS", "https://orcha.example.com/")
    assert await _connect(unused_tcp_port, "https://orcha.example.com") == "ok"


async def test_the_settings_of_the_project_file_count_too(reached, unused_tcp_port, tmp_path):
    """`orcha up` gives .orcha/.env to the containers only; this service runs outside them."""
    (tmp_path / ".orcha").mkdir()
    (tmp_path / ".orcha" / ".env").write_text("ORCHA_TRUST_PROXY_USER=1\nORCHA_TERMINAL_ORIGINS=https://orcha.example.com\n")
    assert await _connect(unused_tcp_port, "https://orcha.example.com", folder=tmp_path) == "ok"
    assert await _connect(unused_tcp_port, "http://evil.example", folder=tmp_path) == 4403
