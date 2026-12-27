"""One-time phone pairing codes: made and checked in memory, never stored or logged.

The contract is docs/phone-pairing-protocol.md. This module owns the rules that do not need
HTTP or the database: one live code for each project, five minutes, five tries, one success,
and the proofs that both sides exchange. Nothing here ever returns a code except to the
caller that created it.
"""

from __future__ import annotations

import base64
import hashlib
import hmac
import itertools
import secrets
import struct
import threading
import time
from dataclasses import dataclass, field
from typing import Optional

PROTOCOL_VERSION = 1
PROTOCOL_LABEL = "orcha-pair-v1"
CODE_ALPHABET = "ABCDEFGHJKLMNPQRSTUVWXYZ23456789"  # 32 symbols: 5 bits each
CODE_LENGTH = 8
CODE_TTL_SECONDS = 5 * 60
MAX_TRIES = 5
SESSION_TTL_SECONDS = 60
MAX_SESSIONS = 16
MAX_SESSIONS_PER_CALLER = 4
STARTS_PER_MINUTE = 60
WARN_AFTER_ENDED_CODES = 3
NONCE_BYTES = 32
ITERATIONS = 600_000


class PairingError(Exception):
    """A refusal the phone or the pairing screen can act on."""

    def __init__(self, status: int, reason: str, message: str, **extra):
        super().__init__(reason)
        self.status = status
        self.detail = {"reason": reason, "message": message, **extra}


def b64u(raw: bytes) -> str:
    return base64.urlsafe_b64encode(raw).rstrip(b"=").decode()


def unb64u(text: str, length: int) -> bytes:
    try:
        raw = base64.urlsafe_b64decode(text + "=" * (-len(text) % 4))
    except (ValueError, TypeError) as error:
        raise PairingError(400, "bad_request", "The pairing request has a wrong form.") from error
    if len(raw) != length:
        raise PairingError(400, "bad_request", "The pairing request has a wrong form.")
    return raw


def new_code() -> str:
    return "".join(secrets.choice(CODE_ALPHABET) for _ in range(CODE_LENGTH))


def display_code(code: str) -> str:
    return f"{code[:4]}-{code[4:]}"


def normalize_code(text: str) -> str:
    return "".join(text.split()).replace("-", "").upper()


def _lp(*parts) -> bytes:
    """Each part with its 4-byte big-endian length in front, so no two inputs collide."""
    out = b""
    for part in parts:
        raw = part.encode() if isinstance(part, str) else part
        out += struct.pack(">I", len(raw)) + raw
    return out


def derive_key(code: str, server_nonce: bytes, client_nonce: bytes, fingerprint: bytes,
               iterations: int = ITERATIONS) -> bytes:
    salt = _lp(PROTOCOL_LABEL, server_nonce, client_nonce, fingerprint)
    return hashlib.pbkdf2_hmac("sha256", code.encode(), salt, iterations, 32)


def phone_proof(key: bytes, session: str, label: str, platform: str, replaces: str = "") -> bytes:
    return hmac.new(key, _lp("phone", session, label, platform, replaces), hashlib.sha256).digest()


def mac_proof(key: bytes, session: str, phone_key: str, device_id: str,
              container_id: str, human_agent_id: str) -> bytes:
    message = _lp("mac", session, phone_key, device_id, container_id, human_agent_id)
    return hmac.new(key, message, hashlib.sha256).digest()


@dataclass
class _Session:
    client_nonce: bytes
    server_nonce: bytes
    caller: str
    expires: float


@dataclass
class _Code:
    number: int  # tells two codes apart without showing either
    code: str
    human_agent_id: str
    expires: float
    tries: int = 0
    ended: Optional[str] = None  # used | tries | cancelled


@dataclass
class _Project:
    live: Optional[_Code] = None
    ended_by_tries: int = 0  # codes in a row that ended by wrong tries


@dataclass
class Claim:
    """One counted try. The caller checks the proof, then calls ``settle``."""

    container_id: str
    human_agent_id: str
    session: str
    client_nonce: bytes
    server_nonce: bytes
    tries_left: int
    code: str = field(repr=False)


class CodeRegistry:
    """Every live code and open pairing session of this portal. Thread-safe."""

    def __init__(self, clock=time.monotonic):
        self._clock = clock
        self._lock = threading.Lock()
        self._projects: dict[str, _Project] = {}
        self._sessions: dict[str, _Session] = {}
        self._starts: list[float] = []
        self._numbers = itertools.count(1)

    # ---- the computer's side (local door only) ----

    def create(self, container_id: str, human_agent_id: str, *, confirmed: bool = False) -> tuple[str, int, int]:
        """A new code; any older code of the project ends now. Returns (code, seconds, number)."""
        with self._lock:
            project = self._projects.setdefault(container_id, _Project())
            self._expire(project)
            if project.ended_by_tries >= WARN_AFTER_ENDED_CODES:
                if not confirmed:
                    raise PairingError(
                        409, "too_many_wrong_tries",
                        "Somebody on this network entered wrong codes several times. "
                        "No new code is made until you confirm.",
                    )
                project.ended_by_tries = 0
            code = new_code()
            project.live = _Code(next(self._numbers), code, human_agent_id, self._clock() + CODE_TTL_SECONDS)
            return code, CODE_TTL_SECONDS, project.live.number

    def cancel(self, container_id: str, number: Optional[int] = None) -> bool:
        """End the live code; with a number, only when it is still that code."""
        with self._lock:
            return self._cancel(self._projects.get(container_id), number)

    def cancel_all(self) -> None:
        with self._lock:
            for project in self._projects.values():
                self._cancel(project)
            self._sessions.clear()

    def state(self, container_id: str) -> dict:
        """What the pairing screen may show about the code; never the code itself."""
        with self._lock:
            project = self._projects.get(container_id)
            live = self._live(project)
            last = project.live if project else None
            return {
                "live": bool(live),
                "number": last.number if last else None,
                "expires_in_seconds": max(0, int(live.expires - self._clock())) if live else 0,
                "wrong_tries": last.tries if last and last.ended != "used" else 0,
                "ended": None if live or last is None else (last.ended or "expired"),
                "needs_confirmation": bool(project and project.ended_by_tries >= WARN_AFTER_ENDED_CODES),
            }

    # ---- the phone's side ----

    def start(self, client_nonce: bytes, caller: str) -> tuple[str, bytes]:
        now = self._clock()
        with self._lock:
            if not any(self._live(project) for project in self._projects.values()):
                raise PairingError(409, "not_open", "Show a new pairing code on the computer, then try again.")
            self._sessions = {k: s for k, s in self._sessions.items() if s.expires > now}
            self._starts = [t for t in self._starts if now - t < 60]
            mine = sum(1 for s in self._sessions.values() if s.caller == caller)
            if (len(self._sessions) >= MAX_SESSIONS or mine >= MAX_SESSIONS_PER_CALLER
                    or len(self._starts) >= STARTS_PER_MINUTE):
                raise PairingError(429, "busy", "Too many open pairings. Try again in a minute.")
            self._starts.append(now)
            session, server_nonce = secrets.token_urlsafe(18), secrets.token_bytes(NONCE_BYTES)
            self._sessions[session] = _Session(client_nonce, server_nonce, caller, now + SESSION_TTL_SECONDS)
            return session, server_nonce

    def claim(self, session: str) -> list[Claim]:
        """Use up the session and count one try, before any proof is checked, in one step.

        Two projects of one portal can both show a code, and the phone does not say which
        one it means (a typed code carries no project). The try counts for every live code,
        so guessing against two codes is never cheaper than against one."""
        now = self._clock()
        with self._lock:
            opened = self._sessions.pop(session, None)
            if opened is None or opened.expires <= now:
                raise PairingError(410, "session_ended", "This try took too long. Try again with the same code.")
            claims = []
            for container_id, project in self._projects.items():
                live = self._live(project)
                if live is None:
                    continue
                live.tries += 1
                claims.append(Claim(container_id, live.human_agent_id, session, opened.client_nonce,
                                    opened.server_nonce, MAX_TRIES - live.tries, live.code))
                if live.tries >= MAX_TRIES:
                    live.ended = "tries"  # settle() turns the winning try into "used"
                    project.ended_by_tries += 1
            if not claims:
                raise PairingError(410, "ended", "This code is no longer valid. Show a new one on the computer.")
            return claims

    def settle(self, claim: Claim) -> bool:
        """The proof was right: the code is used up. False when another phone was faster, or
        the person cancelled the code while the proof was checked."""
        with self._lock:
            project = self._projects.get(claim.container_id)
            live = project.live if project else None
            if live is None or not hmac.compare_digest(live.code, claim.code):
                return False
            if live.ended == "tries":  # this try was one of the five, and it was right
                project.ended_by_tries -= 1
            elif live.ended is not None:
                return False
            live.ended = "used"
            project.ended_by_tries = 0
            return True

    # ---- internal (the lock is held) ----

    def _cancel(self, project: Optional[_Project], number: Optional[int] = None) -> bool:
        """Also ends a code that is out of tries: its last try may still be in the check of
        the proof, and settle() would accept it."""
        self._expire(project)
        code = project.live if project else None
        if code is None or number not in (None, code.number) or code.ended not in (None, "tries"):
            return False
        was_live, code.ended = code.ended is None, "cancelled"
        return was_live

    def _expire(self, project: Optional[_Project]) -> None:
        if project and project.live and project.live.ended is None and project.live.expires <= self._clock():
            project.live.ended = "expired"

    def _live(self, project: Optional[_Project]) -> Optional[_Code]:
        self._expire(project)
        return project.live if project and project.live and project.live.ended is None else None


CODES = CodeRegistry()
