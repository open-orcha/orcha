"""The phone door refuses everything by default, and a paired phone is one person in one project."""

import asyncio
import pathlib
import re
import uuid

import pytest
import pytest_asyncio
from fastapi.routing import APIRoute, APIWebSocketRoute
from starlette.routing import Mount, Route

import main
from phone_pairing_support import computer, network, open_phone_door, pair
from portal_backend import phone_door, project_ids
from portal_backend.database import db_cursor
from portal_backend.phone_door import PhoneDoor
from portal_backend.phone_routes import ACTOR_FIELDS, DEVICE_ROUTES, PAIRING_ROUTES, PHONE_ROUTES

COMPUTER_ONLY = pathlib.Path(__file__).parent / "data" / "computer_only_routes.txt"


def all_routes():
    """(method, template) of everything the application serves over HTTP."""
    out = set()
    for route in main.app.routes:
        if isinstance(route, (APIRoute, Route)):
            out |= {(m, route.path) for m in route.methods}
    return out


def concrete(path, value=None):
    return re.sub(r"{[^}]+}", lambda _: value or str(uuid.uuid4()), path)


@pytest.fixture
def door(monkeypatch):
    with open_phone_door(monkeypatch) as access:
        yield access


@pytest_asyncio.fixture
async def arena(client, container, make_agent, make_task, door):
    """Project A with a paired phone, and project B in the same database."""
    a, bob = [(await make_agent(n, kind="human"))["agent_id"] for n in ("anna", "bob")]
    robot = (await make_agent("robot"))["agent_id"]
    task = await make_task("Task of A", "done", created_by=a)
    b = (await client.post("/api/containers", json={"name": "secret-b", "additional": True})).json()["container_id"]
    carl = (await make_agent("carl", kind="human", container_id=b))["agent_id"]
    spy = (await make_agent("spy", container_id=b))["agent_id"]
    b_task = await make_task("Secret of B", "done", created_by=carl, container_id=b)
    b_request = (await client.post(f"/api/containers/{b}/requests", json={
        "requester_agent_id": spy, "target_agent_id": carl, "type": "info", "payload": "secret-b"})).json()
    phone = await pair(container["id"], a)
    return dict(cid=container["id"], anna=a, bob=bob, robot=robot, task=task["task_id"], b=b, carl=carl, spy=spy,
                b_task=b_task["task_id"], b_request=b_request["request_id"], phone=phone, key=phone["key"])


# ---- coverage ----

def test_every_route_is_marked_for_phones_or_for_the_computer_only():
    """A new route starts closed for phones. Add it to phone_routes.py on purpose, or to
    tests/data/computer_only_routes.txt."""
    computer_only = {tuple(line.split(" ", 1)) for line in COMPUTER_ONLY.read_text().splitlines() if line}
    known = PHONE_ROUTES | PAIRING_ROUTES | DEVICE_ROUTES
    assert not computer_only & known
    assert sorted(all_routes() - known - computer_only) == [], "mark these new routes"
    assert sorted((computer_only | known) - all_routes()) == [], "these routes no longer exist"


async def test_without_a_key_every_route_answers_the_same_401(container, door, monkeypatch):
    """All registered routes, static files, documents and unknown paths; no route code runs."""
    async def never(*_):
        pytest.fail("a request without a key reached the application")
    gate = PhoneDoor(never, router=main.app)
    calls = [(m, concrete(p)) for m, p in all_routes() - PAIRING_ROUTES]
    calls += [("GET", p) for p in ("/", "/docs", "/redoc", "/openapi.json", "/assets/styles.css",
                                   "/assets/dist/index.html", "/no/such/path", "//api/containers", "/API/containers")]
    calls += [("OPTIONS", "/api/containers"), ("HEAD", "/api/containers"), ("TRACE", "/")]
    bodies = set()
    for key in (None, "wrong", "a" * 5000):
        async with network(gate, key=key) as phone:
            for method, path in calls:
                answer = await phone.request(method, path)
                assert answer.status_code == 401, (method, path)
                if method != "HEAD":
                    bodies.add(answer.content)
    assert len(bodies) == 1 and len(calls) > 540


async def test_websockets_are_refused(arena):
    sent = []

    async def send(message):
        sent.append(message)

    async def receive():
        return {"type": "websocket.connect"}

    assert any(isinstance(r, APIWebSocketRoute) for r in main.app.routes)
    for headers in ([], [(b"authorization", b"Bearer " + arena["key"].encode())]):
        sent.clear()
        for route in (r for r in main.app.routes if isinstance(r, APIWebSocketRoute)):
            await PhoneDoor(main.app)({"type": "websocket", "path": concrete(route.path, arena["cid"]), "headers": headers,
                                       "query_string": b"", "scheme": "wss"}, receive, send)
        assert sent and all(m["type"] == "websocket.close" for m in sent)


async def test_with_a_key_the_other_routes_stay_closed(arena):
    async with network(key=arena["key"]) as phone:
        for method, path in sorted(all_routes() - PHONE_ROUTES - PAIRING_ROUTES - DEVICE_ROUTES):
            answer = await phone.request(method, concrete(path, arena["cid"]))
            assert answer.status_code == 403, (method, path)
            assert method == "HEAD" or answer.json()["detail"]["reason"] == "not_for_phones", (method, path)
        for mount in (r for r in main.app.routes if isinstance(r, Mount)):
            assert (await phone.get(mount.path + "/styles.css")).status_code == 403


async def test_a_cloud_token_does_not_open_the_phone_door(arena, db):
    from portal_backend.phone_keys import key_hash
    db.execute("INSERT INTO device_tokens (container_id, agent_id, token_hash) VALUES (%s, %s, %s)",
               (arena["cid"], arena["anna"], key_hash("cloud-token")))
    async with network(key="cloud-token") as phone:
        assert (await phone.get("/api/containers")).status_code == 401


async def test_a_phone_key_does_not_pass_the_cloud_sign_in(client, arena, monkeypatch, db):
    monkeypatch.setenv("ORCHA_TRUST_PROXY_USER", "1")
    db.execute("UPDATE agents SET github_login='anna-gh' WHERE id=%s", (arena["anna"],))
    answer = await client.get("/api/auth/check", headers={"Authorization": f"Bearer {arena['key']}"})
    assert answer.status_code == 401


# ---- one person ----

async def test_who_acts_is_always_the_paired_person(arena):
    """Another person and an AI agent, in every actor field, in body and query, at any depth."""
    path = f"/api/tasks/{arena['task']}/messages"
    async with network(key=arena["key"]) as phone:
        for other in (arena["bob"], arena["robot"], arena["bob"].upper(), arena["robot"].replace("-", "")):
            for field in sorted(ACTOR_FIELDS):
                for body, query in (({"body": "hi", field: other}, ""), ({"body": "hi"}, f"?{field}={other}"),
                                    ({"body": "hi", "inner": [{field: other}]}, "")):
                    answer = await phone.post(path + query, json=body)
                    assert answer.status_code == 403 and answer.json()["detail"]["reason"] == "other_person", (field, other)
        sent = await phone.post(path, json={"body": "hello"})  # no actor at all: the paired person
        assert sent.status_code == 201, sent.text
        last = (await phone.get(path)).json()["messages"][-1]
    assert (last["author_id"] if "author_id" in last else last["author_agent_id"]) == arena["anna"]


async def test_the_last_of_two_equal_json_fields_is_the_one_that_is_checked(arena):
    raw = '{"body": "x", "author_agent_id": "%s", "author_agent_id": "%s"}'
    async with network(key=arena["key"]) as phone:
        path, headers = f"/api/tasks/{arena['task']}/messages", {"Content-Type": "text/plain"}
        bad = await phone.post(path, content=raw % (arena["anna"], arena["bob"]), headers=headers)
        assert bad.status_code == 403
        good = await phone.post(path, content=raw % (arena["bob"], arena["anna"]), headers=headers)
        assert good.status_code == 201
        assert (await phone.post(path, content=b"\xff{", headers=headers)).status_code == 400


async def test_the_body_of_a_delete_is_checked_too(arena):
    async with network(key=arena["key"]) as phone:
        path = f"/api/containers/{arena['cid']}/notification-prefs"
        for body, reason in (({"actor_agent_id": arena["bob"]}, "other_person"), ({"x": arena["b_task"]}, "other_project")):
            answer = await phone.request("DELETE", path, json=body)
            assert answer.status_code == 403 and answer.json()["detail"]["reason"] == reason
        assert (await phone.request("DELETE", path)).status_code not in (400, 401)


async def test_identity_headers_of_a_caller_are_dropped(arena, monkeypatch):
    seen = {}

    async def app(scope, receive, send):
        seen.update({k.decode(): v for k, v in scope["headers"]})
        await main.app(scope, receive, send)

    names = ("X-Orcha-Run-Token", "X-Orcha-Local-Actor", "X-Auth-Request-User", "X-Forwarded-For", "X-Forwarded-Proto",
             "Forwarded", "Cookie", "X-Real-IP", "X-Orcha-Anything")
    monkeypatch.setenv("ORCHA_TRUST_PROXY_USER", "1")
    async with network(PhoneDoor(app, router=main.app), key=arena["key"], **{n: arena["bob"] for n in names}) as phone:
        me = await phone.get(f"/api/me?cid={arena['cid']}")
    assert me.json()["identity"]["agent_id"] == arena["anna"]
    assert not {n.lower() for n in (*names, "Authorization")} & set(seen)


async def test_a_phone_cannot_speak_for_a_run(arena):
    async with network(key=arena["key"]) as phone:
        answer = await phone.post(f"/api/tasks/{arena['task']}/messages", json={"body": "x", "run_id": str(uuid.uuid4())})
    assert answer.status_code == 403


async def test_a_form_is_passed_on_only_where_the_route_takes_one(arena):
    """The door does not read forms, so the one route that takes them must choose the author itself."""
    takes = {(m, r.path) for r in main.app.routes if isinstance(r, APIRoute) and phone_door._takes_a_form(r)
             for m in r.methods} & PHONE_ROUTES
    assert takes == {("POST", "/api/tasks/{tid}/deliverables")}
    async with network(key=arena["key"]) as phone:
        sent = await phone.post(f"/api/tasks/{arena['task']}/deliverables", files={"file": ("a.md", b"# a")},
                                data={"author_agent_id": arena["bob"], "run_id": str(uuid.uuid4())})
        assert sent.status_code in (200, 201), sent.text
        listed = (await phone.get(f"/api/tasks/{arena['task']}/deliverables")).text
        assert "anna" in listed and "bob" not in listed
        for path in (f"/api/tasks/{arena['task']}/messages", "/api/decisions"):
            answer = await phone.post(path, files={"file": ("a", b"{}")}, data={"author_agent_id": arena["bob"]})
            assert answer.status_code == 400 and answer.json()["detail"]["reason"] == "bad_request", path


# ---- one project ----

async def test_the_other_project_is_closed(arena):
    async with network(key=arena["key"]) as phone:
        listed = (await phone.get("/api/containers")).json()["containers"]
        assert [c["id"] for c in listed] == [arena["cid"]]
        for path in (f"/api/containers/{arena['b']}", f"/api/tasks/{arena['b_task']}/messages",
                     f"/api/tasks/{arena['b_task']}/deliverables", f"/api/agents/{arena['spy']}/runs",
                     f"/api/tasks/{arena['b_task'].upper()}/messages", f"/api/me?cid={arena['b']}",
                     f"/api/tasks/{arena['b_task'].replace('-', '')}/messages",
                     f"/api/containers/{arena['cid']}/tasks?agent={arena['spy']}"):
            answer = await phone.get(path)
            assert answer.status_code == 403 and answer.json()["detail"]["reason"] == "other_project", path
        for method, path, body in (
            ("POST", f"/api/requests/{arena['b_request']}/respond", {"response": "x"}),
            ("PUT", f"/api/tasks/{arena['task']}/reviewer", {"reviewer_agent_id": arena["carl"]}),
            ("POST", "/api/decisions", {"subject_type": "task", "subject_id": arena["b_task"], "decision": "approve"}),
            ("POST", f"/api/tasks/{arena['task']}/assign", {"agent_id": arena["spy"]})):
            answer = await phone.request(method, path, json=body)
            assert answer.status_code == 403 and answer.json()["detail"]["reason"] == "other_project", path


async def test_no_reading_route_shows_the_other_project(arena):
    """Every GET that phones may call, with ids of A: the name and texts of B never appear."""
    ids = {"cid": arena["cid"], "tid": arena["task"], "aid": arena["robot"]}
    async with network(key=arena["key"]) as phone:
        for method, path in sorted(PHONE_ROUTES):
            if method != "GET" or path.endswith("/stream") or "/github" in path:
                continue
            real = re.sub(r"{([^}]+)}", lambda m: ids.get(m.group(1), str(uuid.uuid4())), path)
            answer = await phone.get(real + ("?cid=" + arena["cid"] if path == "/api/me" else ""))
            assert "secret" not in answer.text.lower() and arena["b"] not in answer.text, path


def test_every_table_with_an_id_is_known_to_the_project_check():
    """A new table without container_id needs a line in project_ids.py, or its ids go unchecked."""
    with db_cursor(readonly=True) as (_, cur):
        known = {table for table, _ in project_ids.lookups(cur)} | project_ids.NO_PROJECT
        cur.execute("SELECT name FROM sqlite_master WHERE type='table' AND name NOT LIKE 'sqlite_%'")
        for table in [r["name"] for r in cur.fetchall()]:
            cur.execute(f"SELECT name FROM pragma_table_info('{table}')")
            if "id" in {c["name"] for c in cur.fetchall()}:
                assert table in known, table


# ---- removing a phone ----

async def test_a_removed_phone_is_refused_at_its_next_request(arena):
    async with network(key=arena["key"]) as phone, computer() as mac:
        assert (await phone.get("/api/containers")).status_code == 200
        url = f"/api/containers/{arena['cid']}/pairing/phones"
        shown = (await mac.get(url)).json()["phones"]
        assert [(p["label"], p["person"]) for p in shown] == [("Test phone", "anna")] and shown[0]["last_used_at"]
        assert (await mac.delete(f"{url}/{arena['phone']['device_id']}")).json() == {"removed": True}
        assert (await phone.get("/api/containers")).status_code == 401
        assert (await mac.get(url)).json()["phones"] == []


async def test_a_person_who_leaves_loses_the_phone(arena, db):
    db.execute("UPDATE agents SET terminated_at=now() WHERE id=%s", (arena["anna"],))
    async with network(key=arena["key"]) as phone:
        assert (await phone.get("/api/containers")).status_code == 401


async def test_a_phone_can_remove_itself_only(arena):
    other = await pair(arena["cid"], arena["bob"])
    async with network(key=arena["key"]) as phone, network(key=other["key"]) as second:
        assert (await phone.delete("/api/pair/device")).json() == {"removed": True}
        assert (await phone.get("/api/containers")).status_code == 401
        assert (await second.get("/api/containers")).status_code == 200


@pytest.mark.parametrize("how", ["button", "database"])
async def test_a_request_that_began_before_the_removal_does_not_run(arena, db, monkeypatch, how):
    """The phone sends its request without the last byte; the byte comes after the removal."""
    ran, sent, last_byte, half = [], [], asyncio.Event(), asyncio.Event()

    async def route(scope, receive, send):
        ran.append(scope["path"])

    async def receive():
        if not half.is_set():
            half.set()
            return {"type": "http.request", "body": b'{"objective": "changed"', "more_body": True}
        await last_byte.wait()
        return {"type": "http.request", "body": b"}", "more_body": False}

    async def send(message):
        sent.append(message)

    gate = PhoneDoor(route, router=main.app)
    request = asyncio.ensure_future(gate({
        "type": "http", "method": "PUT", "path": f"/api/containers/{arena['cid']}/objective", "query_string": b"",
        "headers": [(b"authorization", b"Bearer " + arena["key"].encode())]}, receive, send))
    await asyncio.wait_for(half.wait(), 5)
    if how == "button":
        gate.disconnect(arena["phone"]["device_id"])
        await asyncio.wait_for(asyncio.shield(request), 5)  # ends without the last byte
    else:
        db.execute("UPDATE device_tokens SET revoked_at=now()")
        last_byte.set()
        await asyncio.wait_for(request, 5)
    assert sent[0]["status"] == 401 and not ran and not gate._open


@pytest.mark.parametrize("how", ["button", "database"])
async def test_an_open_stream_ends_when_the_phone_is_removed(arena, db, monkeypatch, how):
    monkeypatch.setattr(phone_door, "LIVE_CHECK_SECONDS", 0.1)
    started, ended = asyncio.Event(), asyncio.Event()

    async def endless(scope, receive, send):
        await send({"type": "http.response.start", "status": 200, "headers": []})
        started.set()
        try:
            await asyncio.sleep(60)
        finally:
            ended.set()

    gate = PhoneDoor(endless, router=main.app)
    async with network(gate, key=arena["key"]) as phone:
        reading = asyncio.ensure_future(phone.get("/api/containers"))
        await asyncio.wait_for(started.wait(), 5)
        if how == "button":
            gate.disconnect(arena["phone"]["device_id"])
        else:
            db.execute("UPDATE device_tokens SET revoked_at=now()")
        await asyncio.wait_for(ended.wait(), 5)
        await asyncio.wait({reading}, timeout=5)
        reading.cancel()
    assert not gate._open
