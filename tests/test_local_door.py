"""The local door: programs and pages of this computer get in, other websites and names do not."""

import httpx
import pytest

import main
from phone_pairing_support import PORT, computer
from portal_backend.door_guard import DoorGuard
from portal_backend.local_door import LocalDoor

HERE = f"http://localhost:{PORT}"
SANDBOX = "orcha-0123456789abcdef0123.internal"  # the random name of one project


async def get(headers, *, slack="", method="GET", path="/api/containers"):
    transport = httpx.ASGITransport(app=LocalDoor(main.app, PORT, slack, SANDBOX))
    async with httpx.AsyncClient(transport=transport, base_url=HERE) as c:
        return await c.request(method, path, headers=headers)


@pytest.mark.parametrize("headers", [
    {},  # the CLI, the notifier, agents, the Mac app
    {"Host": f"127.0.0.1:{PORT}"}, {"Host": f"[::1]:{PORT}"}, {"Host": f"LOCALHOST:{PORT}"},
    {"Host": f"{SANDBOX}:{PORT}"},  # an agent in the Docker sandbox
    {"Origin": HERE, "Sec-Fetch-Site": "same-origin"},  # the portal's own page
    {"Sec-Fetch-Site": "none", "Sec-Fetch-Mode": "navigate", "Sec-Fetch-Dest": "document"},  # typed address
    {"Sec-Fetch-Site": "cross-site", "Sec-Fetch-Mode": "navigate", "Sec-Fetch-Dest": "document"},  # a link
])
async def test_this_computer_gets_in(headers):
    assert (await get(headers)).status_code == 200


@pytest.mark.parametrize("headers", [
    {"Host": "evil.example"}, {"Host": f"evil.example:{PORT}"}, {"Host": "localhost"}, {"Host": "localhost:9999"},
    {"Host": f"localhost.evil.example:{PORT}"}, {"Host": f"192.168.1.20:{PORT}"}, {"Host": ""},
    {"Origin": "http://evil.example"}, {"Origin": "null"}, {"Origin": "http://localhost:3000"}, {"Origin": "file://"},
    {"Origin": f"http://127.0.0.1:{PORT}"},  # not the address of this request
    {"Origin": f"https://localhost:{PORT}"},
    {"Sec-Fetch-Site": "cross-site", "Sec-Fetch-Mode": "no-cors", "Sec-Fetch-Dest": "image"},
    {"Sec-Fetch-Site": "same-site", "Sec-Fetch-Mode": "cors"},
    {"Sec-Fetch-Site": "cross-site", "Sec-Fetch-Mode": "navigate", "Sec-Fetch-Dest": "iframe"},
    # names that a network can answer for: with or without the headers of a browser
    {"Host": f"host.docker.internal:{PORT}"},
    {"Host": f"host.docker.internal:{PORT}", "Origin": f"http://host.docker.internal:{PORT}"},
    # a page under the sandbox name
    {"Host": f"{SANDBOX}:{PORT}", "Accept-Language": "en-US"},
    {"Host": f"{SANDBOX}:{PORT}", "Origin": f"http://{SANDBOX}:{PORT}"},
])
async def test_other_names_and_websites_do_not(headers):
    answer = await get(headers)
    assert answer.status_code == 403 and answer.json()["detail"]["reason"] == "not_local"


async def test_a_form_post_from_another_website_is_refused():
    headers = {"Sec-Fetch-Site": "cross-site", "Sec-Fetch-Mode": "navigate", "Sec-Fetch-Dest": "document"}
    assert (await get(headers, method="POST")).status_code == 403


async def test_an_agent_in_the_sandbox_cannot_manage_phones(container):
    transport = httpx.ASGITransport(app=LocalDoor(main.app, PORT, "", SANDBOX))
    async with httpx.AsyncClient(transport=transport, base_url=f"http://{SANDBOX}:{PORT}") as agent:
        assert (await agent.get("/api/containers")).status_code == 200
        for method, path, body in (("GET", "phones", None), ("POST", "code", {}), ("PUT", "access", {"enabled": True})):
            answer = await agent.request(method, f"/api/containers/{container['id']}/pairing/{path}", json=body)
            assert answer.status_code == 403, path


async def test_pages_cannot_be_framed_by_another_website():
    answer = await get({})
    assert "frame-ancestors 'self'" in answer.headers["content-security-policy"]
    assert answer.headers["x-frame-options"] == "SAMEORIGIN"


async def test_the_slack_name_opens_the_two_signed_routes_only():
    slack = "orcha.example.com"
    for path in ("/api/slack/commands", "/api/slack/interactions"):
        answer = await get({"Host": slack}, slack=slack, method="POST", path=path)
        assert answer.status_code != 403 or "not_local" not in answer.text  # Slack's signature decides
        assert (await get({"Host": slack}, method="POST", path=path)).status_code == 403  # name not configured
    for method, path in (("GET", "/"), ("GET", "/api/containers"), ("GET", "/api/slack/commands"), ("POST", "/api/containers")):
        assert (await get({"Host": slack}, slack=slack, method=method, path=path)).status_code == 403


@pytest.mark.parametrize("path,origin,ok", [
    ("/api/containers/x/voice/stream", HERE, True), ("/api/containers/x/voice/stream", "file://", True),
    ("/api/containers/x/voice/stream", "http://evil.example", False), ("/other", "file://", False)])
async def test_websockets_get_the_same_check(path, origin, ok):
    reached, sent = [], []

    async def app(scope, receive, send):
        reached.append(scope["path"])

    async def send(message):
        sent.append(message)

    await LocalDoor(app, PORT, "")({"type": "websocket", "path": path, "query_string": b"", "headers": [
        (b"host", f"localhost:{PORT}".encode()), (b"origin", origin.encode())]}, None, send)
    assert bool(reached) is ok and bool(sent) is not ok


@pytest.mark.parametrize("server,env,ok", [
    (("192.168.1.20", 8000), {}, False), (("0.0.0.0", 8000), {}, False), (("127.0.0.1", 8000), {}, True),
    (("::1", 8000), {}, True), (("::ffff:192.168.1.20", 8000), {}, False), (("testserver", 80), {}, True),
    (("192.168.1.20", 8000), {"ORCHA_TRUST_PROXY_USER": "1"}, True),
    (("172.17.0.2", 8000), {"ORCHA_IN_CONTAINER": "1"}, True)])
async def test_a_portal_started_without_doors_is_closed_to_the_network(server, env, ok, monkeypatch):
    for name in ("ORCHA_TRUST_PROXY_USER", "ORCHA_IN_CONTAINER"):
        monkeypatch.delenv(name, raising=False)
    for name, value in env.items():
        monkeypatch.setenv(name, value)
    reached = []

    async def app(scope, receive, send):
        reached.append(1)

    async def send(message):
        pass

    await DoorGuard(app)({"type": "http", "server": server, "headers": []}, None, send)
    assert bool(reached) is ok


async def test_the_computer_reaches_everything_as_before(container):
    async with computer() as mac:
        assert (await mac.get("/openapi.json")).status_code == 200
        assert (await mac.get(f"/api/containers/{container['id']}")).status_code == 200
