"""Pair phones with a self-hosted project, and switch phone access on and off.

Two groups of routes, told apart by the door a request came through:

- this computer only: make, show and cancel a code, see and remove phones, turn phone
  access on or off (`/api/containers/{cid}/pairing/...`);
- the phone door: `/api/pair/start`, `/api/pair/finish`, `/api/pair/device`.

The protocol is docs/phone-pairing-protocol.md. Cloud projects behind the sign-in proxy use
device tokens instead (container_pairing_routes.py, device_token_routes.py).
"""

from __future__ import annotations

import hmac
import re
import unicodedata
from datetime import datetime, timedelta, timezone
from typing import Literal, Optional

from fastapi import HTTPException, Request
from fastapi.responses import JSONResponse
from pydantic import BaseModel, Field, field_validator

from portal_backend import pairing_codes as codes
from portal_backend import phone_keys
from portal_backend.application import app
from portal_backend.computer_addresses import phone_addresses
from portal_backend.container_pairing_routes import qr_svg
from portal_backend.database import db_cursor
from portal_backend.guards import require_container, valid_uuid
from portal_backend.identity_routes import _proxy_trusted, phone_session
from portal_backend.local_door import DOOR_SCOPE_KEY
from portal_backend.phone_door_server import PHONE_ACCESS, PhoneAccessError

QR_NAME_MAX = 40  # names in the QR are for display; a long one makes the picture hard to scan
_HOST = re.compile(r"^[A-Za-z0-9]([A-Za-z0-9.-]{0,251}[A-Za-z0-9])?$")


class PairStart(BaseModel):
    v: int
    client_nonce: str = Field(max_length=100)


class PairFinish(BaseModel):
    v: int
    session: str = Field(max_length=100)
    proof: str = Field(max_length=100)
    label: str = Field(min_length=1, max_length=80)
    platform: Literal["ios", "android"]
    replaces: str = Field(default="", max_length=36)

    @field_validator("label")
    @classmethod
    def _plain_text(cls, value: str) -> str:
        if any(unicodedata.category(ch) in ("Cc", "Cs") for ch in value) or not value.strip():
            raise ValueError("label must be plain text")
        return value


class CodeRequest(BaseModel):
    human_agent_id: Optional[str] = Field(default=None, description="Whose phone this is; needed only when the project has several people.")
    address: Optional[str] = Field(default=None, max_length=253, description="The address of this computer that the phone uses. Default: the best one of `addresses`.")
    confirmed: bool = Field(default=False, description="Make a code although several codes ended by wrong tries.")


class PhoneAccessChange(BaseModel):
    enabled: bool


def _this_computer(request: Request, cid: str) -> None:
    """These routes exist only on the local door. A phone never reaches them, with or
    without a key; a cloud or Docker portal has no phone door to manage."""
    if not valid_uuid(cid):
        raise HTTPException(400, "container_id is not a valid UUID")
    if request.scope.get(DOOR_SCOPE_KEY) != "local":
        raise HTTPException(403, "phones are managed on the computer that runs this project")


def _phone_door(request: Request) -> None:
    if request.scope.get(DOOR_SCOPE_KEY) != "phone":
        raise HTTPException(404, "Not Found")


def _refusal(error: codes.PairingError) -> JSONResponse:
    return JSONResponse(status_code=error.status, content={"detail": error.detail})


def _status(cur, cid: str) -> dict:
    return {
        "enabled": PHONE_ACCESS.enabled,
        "open": PHONE_ACCESS.open,
        "available": PHONE_ACCESS.managed and not _proxy_trusted(),
        "reason": PHONE_ACCESS.reason if PHONE_ACCESS.enabled and not PHONE_ACCESS.open else None,
        "port": PHONE_ACCESS.port if PHONE_ACCESS.open else None,
        "addresses": phone_addresses() if PHONE_ACCESS.open else [],
        "code": codes.CODES.state(cid),
        "phones": phone_keys.list_phones(cur, cid),
    }


# ---------------------------------------------------------------- this computer


@app.get("/api/containers/{cid}/pairing/phones")
def get_phone_access(cid: str, request: Request):
    """Phone access and the paired phones of this project. Never contains a code or a key."""
    _this_computer(request, cid)
    with db_cursor(readonly=True) as (_, cur):
        require_container(cur, cid)
        return _status(cur, cid)


@app.put("/api/containers/{cid}/pairing/access")
def change_phone_access(cid: str, body: PhoneAccessChange, request: Request):
    """Turn phone access on or off, now, without a restart.

    Off closes the phone door: nothing listens on the network any more, open connections of
    phones end, and a live code ends. Paired phones stay in the list and work again when
    access is turned on."""
    _this_computer(request, cid)
    with db_cursor(readonly=True) as (_, cur):
        require_container(cur, cid)
    try:
        PHONE_ACCESS.set_enabled(body.enabled)
    except PhoneAccessError as error:
        raise HTTPException(409, {"reason": "phone_door_closed", "message": str(error)}) from error
    with db_cursor(readonly=True) as (_, cur):
        return _status(cur, cid)


@app.delete("/api/containers/{cid}/pairing/phones/{device_id}")
def remove_phone(cid: str, device_id: str, request: Request):
    """Remove a paired phone. Its next request is refused, and its open streams end now."""
    _this_computer(request, cid)
    if not valid_uuid(device_id):
        raise HTTPException(400, "device_id is not a valid UUID")
    with db_cursor() as (conn, cur):
        require_container(cur, cid)
        removed = phone_keys.revoke(cur, cid, device_id)
        conn.commit()
    PHONE_ACCESS.disconnect(device_id)
    return {"removed": removed}


@app.post("/api/containers/{cid}/pairing/code", status_code=201)
def create_pairing_code(cid: str, body: CodeRequest, request: Request):
    """Make a one-time code and its QR picture. Ends the older code of this project."""
    _this_computer(request, cid)
    if not PHONE_ACCESS.open:
        raise HTTPException(409, {
            "reason": "phone_access_off" if not PHONE_ACCESS.enabled else "phone_door_closed",
            "message": PHONE_ACCESS.reason or (
                "Phone access is starting. Try again." if PHONE_ACCESS.enabled else "Turn on phone access first."),
        })
    with db_cursor(readonly=True) as (_, cur):
        container = require_container(cur, cid)
        cur.execute(
            """SELECT id, alias FROM agents WHERE container_id=%s AND kind='human'
               AND terminated_at IS NULL ORDER BY created_at, alias""", (cid,))
        people = [{"id": str(row["id"]), "alias": row["alias"]} for row in cur.fetchall()]
        cur.execute("SELECT name FROM containers WHERE id=%s", (cid,))
        name = cur.fetchone()["name"]
    if not people:
        raise HTTPException(409, {"reason": "no_human", "message": "Add a person to this project before you pair a phone."})
    if body.human_agent_id:
        person = next((p for p in people if p["id"] == body.human_agent_id), None)
        if person is None:
            raise HTTPException(400, "human_agent_id must be a person in this project")
    elif len(people) == 1:
        person = people[0]
    else:
        raise HTTPException(400, {"reason": "choose_human", "message": "Choose whose phone this is.", "humans": people})
    addresses = phone_addresses()
    address = (body.address or (addresses[0]["address"] if addresses else "")).strip()
    if not address:
        raise HTTPException(409, {"reason": "no_address", "message": "This computer is not on a network. Connect it, then try again."})
    if not _HOST.match(address):
        raise HTTPException(400, "address must be an IPv4 address or a host name, without a port")
    try:
        code, seconds, number = codes.CODES.create(cid, person["id"], confirmed=body.confirmed)
    except codes.PairingError as error:
        return _refusal(error)
    expires = datetime.now(timezone.utc) + timedelta(seconds=seconds)
    payload = {
        "v": 2,
        "kind": "orcha-pair",
        "baseUrl": f"https://{address}:{PHONE_ACCESS.port}",
        "fp": codes.b64u(PHONE_ACCESS.fingerprint),
        "code": code,
        "containerId": cid,
        "containerName": name[:QR_NAME_MAX],
        "humanAgentId": person["id"],
        "humanAgentAlias": person["alias"][:QR_NAME_MAX],
        "expiresAt": expires.isoformat(timespec="seconds").replace("+00:00", "Z"),
    }
    _, svg = qr_svg(payload)
    return {
        "code": codes.display_code(code),
        "number": number,
        "address": f"{address}:{PHONE_ACCESS.port}",
        "addresses": addresses,
        "human": person,
        "expires_at": payload["expiresAt"],
        "expires_in_seconds": seconds,
        "qr_svg": svg,
    }


@app.delete("/api/containers/{cid}/pairing/code")
def cancel_pairing_code(cid: str, request: Request, number: Optional[int] = None):
    """End the live code: the pairing screen calls this when it closes. With its ``number``,
    a screen ends only its own code, not a newer one from another window."""
    _this_computer(request, cid)
    return {"cancelled": codes.CODES.cancel(cid, number)}


# ---------------------------------------------------------------- the phone


def _version(v: int) -> None:
    if v != codes.PROTOCOL_VERSION:
        raise codes.PairingError(400, "bad_request", "This app version cannot pair with this computer. Update both.")


@app.post("/api/pair/start")
def pair_start(body: PairStart, request: Request):
    """First step of a pairing (docs/phone-pairing-protocol.md, 4.1). Gives no project data."""
    _phone_door(request)
    try:
        _version(body.v)
        nonce = codes.unb64u(body.client_nonce, codes.NONCE_BYTES)
        caller = request.client.host if request.client else ""
        session, server_nonce = codes.CODES.start(nonce, caller)
    except codes.PairingError as error:
        return _refusal(error)
    return {"v": codes.PROTOCOL_VERSION, "session": session,
            "server_nonce": codes.b64u(server_nonce), "iterations": codes.ITERATIONS}


@app.post("/api/pair/finish")
def pair_finish(body: PairFinish, request: Request):
    """Second step: check the proof and hand out this phone's key (protocol, 4.3)."""
    _phone_door(request)
    try:
        _version(body.v)
        proof = codes.unb64u(body.proof, 32)
        label = " ".join(body.label.split()) or "Phone"
        claims = codes.CODES.claim(body.session)  # the try counts from here
        for claim in claims:
            key = codes.derive_key(claim.code, claim.server_nonce, claim.client_nonce, PHONE_ACCESS.fingerprint,
                                   codes.ITERATIONS)
            if not hmac.compare_digest(codes.phone_proof(key, body.session, body.label, body.platform, body.replaces), proof):
                continue
            if not codes.CODES.settle(claim):
                raise codes.PairingError(410, "ended", "This code is no longer valid. Show a new one on the computer.")
            return _pair(claim, key, body, label)
        left = max(claim.tries_left for claim in claims)
        if left <= 0:
            raise codes.PairingError(410, "ended", "Too many wrong tries. Show a new code on the computer.")
        raise codes.PairingError(403, "wrong_code", "This code is not right.", tries_left=left)
    except codes.PairingError as error:
        return _refusal(error)


def _pair(claim: codes.Claim, key: bytes, body: PairFinish, label: str) -> dict:
    with db_cursor() as (conn, cur):
        cur.execute(
            """SELECT a.alias, c.name FROM agents a JOIN containers c ON c.id=a.container_id
               WHERE a.id=%s AND a.container_id=%s AND a.kind='human' AND a.terminated_at IS NULL""",
            (claim.human_agent_id, claim.container_id),
        )
        row = cur.fetchone()
        if not row:
            raise codes.PairingError(410, "ended", "The person of this code left the project.")
        phone_key, device_id = phone_keys.mint(cur, claim.container_id, claim.human_agent_id, label, body.platform,
                                               body.replaces)
        conn.commit()
    proof = codes.mac_proof(key, body.session, phone_key, device_id, claim.container_id, claim.human_agent_id)
    return {
        "v": codes.PROTOCOL_VERSION,
        "key": phone_key,
        "device_id": device_id,
        "container_id": claim.container_id,
        "container_name": row["name"],
        "human_agent_id": claim.human_agent_id,
        "human_agent_alias": row["alias"],
        "proof": codes.b64u(proof),
    }


@app.delete("/api/pair/device")
def forget_this_phone(request: Request):
    """The paired phone removes itself (the person removes the project in the app)."""
    _phone_door(request)
    phone = phone_session(request)
    with db_cursor() as (conn, cur):
        removed = phone_keys.revoke(cur, phone["container_id"], phone["device_id"], phone["agent_id"])
        conn.commit()
    return {"removed": removed}
