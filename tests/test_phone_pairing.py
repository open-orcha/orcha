"""Pairing a phone with a one-time code: the rules of docs/phone-pairing-protocol.md."""

import asyncio
import json
import pathlib
import re

import pytest
import pytest_asyncio
import qrcode

import main
from phone_pairing_support import FINGERPRINT, computer, make_code, network, open_phone_door, pair, try_code
from portal_backend import pairing_codes as codes

VECTORS = json.loads((pathlib.Path(__file__).parent / "data" / "phone_pairing_vectors.json").read_text())


@pytest.fixture
def door(monkeypatch):
    with open_phone_door(monkeypatch) as access:
        yield access


@pytest_asyncio.fixture
async def person(make_agent):
    return (await make_agent("anna", kind="human"))["agent_id"]


# ---- the text of the protocol ----

@pytest.mark.parametrize("v", VECTORS["vectors"])
def test_vectors(v):
    code = codes.normalize_code(v["typed"])
    assert code == v["code"]
    nonce = lambda name: codes.unb64u(v[name], 32)  # noqa: E731
    k = codes.derive_key(code, nonce("server_nonce"), nonce("client_nonce"), nonce("fingerprint"), v["iterations"])
    assert codes.b64u(k) == v["expected_K"]
    assert codes.b64u(codes.phone_proof(k, v["session"], v["label"], v["platform"], v["replaces"])) == v["expected_phone_proof"]
    assert codes.b64u(codes.mac_proof(k, v["session"], v["key"], v["device_id"], v["container_id"],
                                      v["human_agent_id"])) == v["expected_mac_proof"]


def test_code_and_iterations_are_strong_enough():
    assert codes.ITERATIONS >= 600_000
    assert len(set(codes.CODE_ALPHABET)) == 32 and codes.CODE_LENGTH == 8
    assert len({codes.new_code() for _ in range(200)}) == 200


# ---- one pairing ----

async def test_a_right_code_pairs_the_phone_once(container, person, door):
    code = await make_code(container["id"])
    async with network() as phone:
        answer, _, _ = await try_code(phone, code)
        assert answer.status_code == 200, answer.text
        out = answer.json()
        assert (out["container_id"], out["human_agent_id"], out["human_agent_alias"]) == (container["id"], person, "anna")
        again, _, _ = await try_code(phone, code)
        assert again.status_code == 409 and again.json()["detail"]["reason"] == "not_open"
        me = await phone.get(f"/api/me?cid={container['id']}", headers={"Authorization": f"Bearer {out['key']}"})
        assert me.json()["identity"]["agent_id"] == person


async def test_the_key_is_stored_as_a_hash_only(container, person, door, db):
    out = await pair(container["id"])
    row = db.execute("SELECT * FROM device_tokens")[0]
    assert row["kind"] == "phone" and row["token_hash"] != out["key"]
    everything = json.dumps(db.execute("SELECT * FROM device_tokens") + db.execute("SELECT * FROM events"), default=str)
    assert out["key"] not in everything


async def test_a_different_certificate_makes_the_proof_wrong(container, person, door):
    """A device in the middle has its own certificate, so the phone computes with its F."""
    code = await make_code(container["id"])
    async with network() as phone:
        answer, _, _ = await try_code(phone, code, fingerprint=bytes(32))
    assert answer.status_code == 403 and answer.json()["detail"]["reason"] == "wrong_code"
    assert "key" not in answer.json()


async def test_wrong_code_counts_down_then_ends(container, person, door):
    code = await make_code(container["id"])
    async with network() as phone:
        left = []
        for _ in range(5):
            answer, _, _ = await try_code(phone, "AAAA2222")
            left.append((answer.status_code, answer.json()["detail"].get("tries_left")))
        assert left == [(403, 4), (403, 3), (403, 2), (403, 1), (410, None)]
        answer, _, _ = await try_code(phone, code)
        assert answer.status_code == 409  # the right code is dead now


async def test_five_tries_also_when_they_come_at_the_same_time(container, person, door, monkeypatch):
    monkeypatch.setattr(codes, "MAX_SESSIONS_PER_CALLER", 16)
    await make_code(container["id"])
    async with network() as phone:
        answers = await asyncio.gather(*(try_code(phone, "AAAA2222") for _ in range(12)))
    checked = [a for a, _, _ in answers if a.json()["detail"]["reason"] == "wrong_code"
               or "wrong tries" in a.json()["detail"]["message"].lower()]
    assert len(checked) == 5


async def test_the_fifth_try_can_still_be_right(container, person, door):
    code = await make_code(container["id"])
    async with network() as phone:
        for _ in range(4):
            await try_code(phone, "AAAA2222")
        answer, _, _ = await try_code(phone, code)
    assert answer.status_code == 200
    assert codes.CODES._projects[container["id"]].ended_by_tries == 0


@pytest.mark.parametrize("stop", ["cancel", "cancel_all"])
def test_a_stopped_code_does_not_pair_although_its_last_try_was_right(stop):
    """The proof takes a moment to check. The person can press Stop pairing, or Off, in it."""
    registry = codes.CodeRegistry()
    registry.create("c", "h")
    for _ in range(codes.MAX_TRIES):
        session, _nonce = registry.start(b"n" * 32, "phone")
        claim = registry.claim(session)[0]
    assert claim.tries_left == 0
    registry.cancel("c") if stop == "cancel" else registry.cancel_all()
    assert registry.settle(claim) is False


async def test_an_expired_code_is_refused(container, person, door, monkeypatch):
    clock = [1000.0]
    monkeypatch.setattr(codes, "CODES", codes.CodeRegistry(clock=lambda: clock[0]))
    code = await make_code(container["id"])
    clock[0] += codes.CODE_TTL_SECONDS + 1
    async with network() as phone:
        answer, _, _ = await try_code(phone, code)
    assert answer.status_code == 409


async def test_an_expired_session_is_refused_without_using_a_try(container, person, door, monkeypatch):
    clock = [1000.0]
    monkeypatch.setattr(codes, "CODES", codes.CodeRegistry(clock=lambda: clock[0]))
    code = await make_code(container["id"])
    async with network() as phone:
        start = await phone.post("/api/pair/start", json={"v": 1, "client_nonce": codes.b64u(bytes(32))})
        clock[0] += codes.SESSION_TTL_SECONDS + 1
        late = await phone.post("/api/pair/finish", json={
            "v": 1, "session": start.json()["session"], "proof": codes.b64u(bytes(32)), "label": "x", "platform": "ios"})
        assert late.status_code == 410 and late.json()["detail"]["reason"] == "session_ended"
        answer, _, _ = await try_code(phone, code)
    assert answer.status_code == 200


async def test_no_live_code_means_no_work(container, person, door, monkeypatch):
    monkeypatch.setattr(codes.hashlib, "pbkdf2_hmac", lambda *a: pytest.fail("no PBKDF2 without a live code"))
    async with network() as phone:
        start = await phone.post("/api/pair/start", json={"v": 1, "client_nonce": codes.b64u(bytes(32))})
        assert start.status_code == 409
        finish = await phone.post("/api/pair/finish", json={
            "v": 1, "session": "unknown", "proof": codes.b64u(bytes(32)), "label": "x", "platform": "ios"})
        assert finish.status_code == 410


async def test_open_sessions_are_limited(container, person, door):
    await make_code(container["id"])
    async with network() as phone:
        body = {"v": 1, "client_nonce": codes.b64u(bytes(32))}
        answers = [(await phone.post("/api/pair/start", json=body)).status_code for _ in range(6)]
    assert answers == [200] * 4 + [429] * 2


async def test_after_three_codes_with_only_wrong_tries_the_person_must_confirm(container, person, door):
    async with network() as phone, computer() as mac:
        for _ in range(3):
            await make_code(container["id"])
            for _ in range(5):
                await try_code(phone, "AAAA2222")
        url = f"/api/containers/{container['id']}/pairing/code"
        blocked = await mac.post(url, json={})
        assert blocked.status_code == 409 and blocked.json()["detail"]["reason"] == "too_many_wrong_tries"
        assert (await mac.post(url, json={"confirmed": True})).status_code == 201


@pytest.mark.parametrize("change", [
    {"v": 2}, {"client_nonce": "short"}, {"client_nonce": "?" * 43}, {"client_nonce": codes.b64u(bytes(16))}])
async def test_start_refuses_a_wrong_form(container, person, door, change):
    await make_code(container["id"])
    async with network() as phone:
        answer = await phone.post("/api/pair/start", json={"v": 1, "client_nonce": codes.b64u(bytes(32)), **change})
    assert answer.status_code == 400


async def test_pairing_again_ends_the_old_key_of_this_phone_only(container, person, door):
    first, other = await pair(container["id"]), await pair(container["id"], label="Other phone")
    second = await pair(container["id"], replaces=first["device_id"])
    for out, status in ((first, 401), (other, 200), (second, 200)):
        async with network(key=out["key"]) as phone:
            assert (await phone.get("/api/containers")).status_code == status


async def test_replaces_cannot_end_the_key_of_another_person(container, person, make_agent, door):
    bob = (await make_agent("bob", kind="human"))["agent_id"]
    hers = await pair(container["id"], person)
    await pair(container["id"], bob, replaces=hers["device_id"])
    async with network(key=hers["key"]) as phone:
        assert (await phone.get("/api/containers")).status_code == 200


# ---- the computer's side ----

async def test_the_code_is_shown_only_to_this_computer(container, person, door):
    """No route gives a code through the phone door: not without a key, not with one."""
    out = await pair(container["id"])
    code = await make_code(container["id"])
    cid = container["id"]
    calls = [("GET", f"/api/containers/{cid}/pairing"), ("GET", f"/api/containers/{cid}/pairing/phones"),
             ("POST", f"/api/containers/{cid}/pairing/code"), ("DELETE", f"/api/containers/{cid}/pairing/code"),
             ("PUT", f"/api/containers/{cid}/pairing/access"),
             ("DELETE", f"/api/containers/{cid}/pairing/phones/{out['device_id']}")]
    for key, status in ((None, 401), (out["key"], 403)):
        async with network(key=key) as phone:
            for method, path in calls:
                answer = await phone.request(method, path, json={} if method in ("POST", "PUT") else None)
                assert answer.status_code == status, (method, path)
                assert code not in answer.text and codes.display_code(code) not in answer.text
    async with computer() as mac:  # and the status for the pairing screen has no code in it
        assert code not in (await mac.get(f"/api/containers/{cid}/pairing/phones")).text


async def test_these_routes_need_a_door(client, container, person, door):
    """Called without the local door (for example a portal behind a proxy) they refuse."""
    assert (await client.post(f"/api/containers/{container['id']}/pairing/code", json={})).status_code == 403
    assert (await client.post("/api/pair/start", json={"v": 1, "client_nonce": "x"})).status_code == 404


async def test_a_project_with_several_people_asks_whose_phone_it_is(container, person, make_agent, door):
    bob = (await make_agent("bob", kind="human"))["agent_id"]
    robot = (await make_agent("robot"))["agent_id"]
    url = f"/api/containers/{container['id']}/pairing/code"
    async with computer() as mac:
        ask = await mac.post(url, json={})
        assert ask.status_code == 400 and {h["alias"] for h in ask.json()["detail"]["humans"]} == {"anna", "bob"}
        assert (await mac.post(url, json={"human_agent_id": robot})).status_code == 400
    assert (await pair(container["id"], bob))["human_agent_id"] == bob


async def test_the_qr_carries_the_address_the_person_picked(container, person, door, monkeypatch):
    seen = {}
    monkeypatch.setattr("portal_backend.pairing_routes.plain_qr_svg", lambda payload: seen.update(payload) or "<svg/>")
    async with computer() as mac:
        url = f"/api/containers/{container['id']}/pairing/code"
        answer = await mac.post(url, json={"address": "100.90.1.2"})
        assert (await mac.post(url, json={"address": "evil.example/x"})).status_code == 400
    out = answer.json()
    assert out["address"] == "100.90.1.2:9004"
    # and nothing else: each extra character makes the squares of the picture smaller
    assert seen == {"v": 2, "kind": "orcha-pair", "baseUrl": "https://100.90.1.2:9004", "fp": codes.b64u(FINGERPRINT),
                    "code": codes.normalize_code(out["code"]), "containerId": container["id"]}


def _modules(svg):
    """The picture as rows of dark (True) and light modules, with the margin, and nothing else in it."""
    size = int(re.fullmatch(r'<svg [^>]*viewBox="0 0 (\d+) \1"[^>]*><rect [^>]*/><path d="[^"]*" fill="#0b1216"/></svg>', svg).group(1))
    rows = [[False] * size for _ in range(size)]
    for x, y, width in re.findall(r"M(\d+) (\d+)h(\d+)v1h-\3z", svg):
        rows[int(y)][int(x):int(x) + int(width)] = [True] * int(width)
    return rows


async def test_a_phone_camera_can_read_the_picture(container, person, door, db):
    """A code with 93 modules in 248 points was too small for a phone camera. The picture has at most
    57 modules with its margin, also for a long project name, and it is a correct QR code."""
    db.execute("UPDATE containers SET name=%s WHERE id=%s", ("A garden planner with a very long name " * 4, container["id"]))
    async with computer() as mac:
        out = (await mac.post(f"/api/containers/{container['id']}/pairing/code", json={"address": "192.168.100.200"})).json()
    rows = _modules(out["qr_svg"])
    assert len(rows) <= 57
    assert not any(any(row[:4] + row[-4:]) for row in rows) and not any(map(any, rows[:4] + rows[-4:]))  # the light margin
    expected = qrcode.QRCode(error_correction=qrcode.constants.ERROR_CORRECT_L, border=4)
    text = json.dumps({"v": 2, "kind": "orcha-pair", "baseUrl": "https://192.168.100.200:9004", "fp": codes.b64u(FINGERPRINT),
                       "code": codes.normalize_code(out["code"]), "containerId": container["id"]}, separators=(",", ":"), sort_keys=True)
    expected.add_data(text)
    expected.make(fit=True)
    assert rows == expected.get_matrix()

    zxingcpp, image = pytest.importorskip("zxingcpp"), pytest.importorskip("PIL.Image")
    picture = image.new("L", (len(rows), len(rows)), 255)
    picture.putdata([0 if dark else 255 for row in rows for dark in row])
    assert zxingcpp.read_barcode(picture.resize((len(rows) * 4,) * 2, image.Resampling.NEAREST)).text == text


async def test_no_code_while_phone_access_is_off(container, person, door, monkeypatch):
    monkeypatch.setattr(door, "enabled", False)
    monkeypatch.setattr(door, "_server", None)
    async with computer() as mac:
        answer = await mac.post(f"/api/containers/{container['id']}/pairing/code", json={})
    assert answer.status_code == 409 and answer.json()["detail"]["reason"] == "phone_access_off"


async def test_closing_the_screen_ends_the_code(container, person, door):
    code = await make_code(container["id"])
    async with computer() as mac, network() as phone:
        await mac.delete(f"/api/containers/{container['id']}/pairing/code")
        answer, _, _ = await try_code(phone, code)
    assert answer.status_code == 409


async def test_a_screen_ends_only_its_own_code(container, person, door):
    """Two windows: closing the one with the older code leaves the newer code alone."""
    url = f"/api/containers/{container['id']}/pairing"
    async with computer() as mac, network() as phone:
        older, newer = [(await mac.post(url + "/code", json={})).json() for _ in range(2)]
        state = (await mac.get(url + "/phones")).json()["code"]
        assert state["live"] and state["number"] == newer["number"] > older["number"]
        assert (await mac.delete(f"{url}/code?number={older['number']}")).json() == {"cancelled": False}
        answer, _, _ = await try_code(phone, codes.normalize_code(newer["code"]))
        assert answer.status_code == 200
        third = (await mac.post(url + "/code", json={})).json()
        assert (await mac.delete(f"{url}/code?number={third['number']}")).json() == {"cancelled": True}


def test_pairing_routes_are_in_openapi():
    paths = main.app.openapi()["paths"]
    for path in ("/api/pair/start", "/api/pair/finish", "/api/containers/{cid}/pairing/code"):
        assert "post" in paths[path]
