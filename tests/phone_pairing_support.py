"""A phone and a computer for the pairing tests: both sides of docs/phone-pairing-protocol.md."""

import contextlib
import secrets

import httpx

import main
from portal_backend import pairing_codes as codes
from portal_backend.local_door import LocalDoor
from portal_backend.phone_door import PhoneDoor
from portal_backend.phone_door_server import PHONE_ACCESS

PORT = 8004
FINGERPRINT = bytes(range(32))


def computer(**headers):
    """A client that comes in through the local door, like the browser on the computer."""
    return httpx.AsyncClient(transport=httpx.ASGITransport(app=LocalDoor(main.app, PORT, "")),
                             base_url=f"http://localhost:{PORT}", headers=headers)


def network(door=None, key=None, **headers):
    """A client that comes in through the phone door."""
    if key:
        headers["Authorization"] = f"Bearer {key}"
    return httpx.AsyncClient(transport=httpx.ASGITransport(app=door or PhoneDoor(main.app)),
                             base_url="https://192.168.1.20:9004", headers=headers)


@contextlib.contextmanager
def open_phone_door(monkeypatch):
    """The process state of a portal whose phone door is open, without a real listener."""
    monkeypatch.setattr(codes, "CODES", codes.CodeRegistry())
    monkeypatch.setattr(codes, "ITERATIONS", 1000)  # speed only; the live test uses the real count
    for name, value in dict(managed=True, enabled=True, port=9004, fingerprint=FINGERPRINT,
                            reason=None, _server=object(), _door=None).items():
        monkeypatch.setattr(PHONE_ACCESS, name, value)
    yield PHONE_ACCESS


async def make_code(cid, **body):
    async with computer() as mac:
        answer = await mac.post(f"/api/containers/{cid}/pairing/code", json=body)
    assert answer.status_code == 201, answer.text
    return codes.normalize_code(answer.json()["code"])


async def try_code(client, code, *, label="Test phone", platform="ios", replaces="", fingerprint=FINGERPRINT):
    """One full try of a phone: (answer of the last call, key K, session)."""
    nonce = secrets.token_bytes(32)
    start = await client.post("/api/pair/start", json={"v": 1, "client_nonce": codes.b64u(nonce)})
    if start.status_code != 200:
        return start, None, None
    s = start.json()
    k = codes.derive_key(code, codes.unb64u(s["server_nonce"], 32), nonce, fingerprint, s["iterations"])
    proof = codes.phone_proof(k, s["session"], label, platform, replaces)
    finish = await client.post("/api/pair/finish", json={
        "v": 1, "session": s["session"], "proof": codes.b64u(proof), "label": label,
        "platform": platform, "replaces": replaces})
    return finish, k, s["session"]


async def pair(cid, human_id=None, **kwargs):
    """Pair a phone the normal way; the answer of `finish` with its key."""
    code = await make_code(cid, **({"human_agent_id": human_id} if human_id else {}))
    async with network() as phone:
        answer, k, session = await try_code(phone, code, **kwargs)
    assert answer.status_code == 200, answer.text
    out = answer.json()
    expected = codes.mac_proof(k, session, out["key"], out["device_id"], out["container_id"], out["human_agent_id"])
    assert out["proof"] == codes.b64u(expected)
    return out
