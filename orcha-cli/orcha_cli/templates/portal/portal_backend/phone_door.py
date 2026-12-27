"""The phone door: the portal as seen from the network. Refuses everything by default.

It listens with TLS on its own port and exists only while phone access is on
(phone_door_server.py). What it lets through:

1. the two pairing routes, without a key;
2. for a paired phone, the routes in phone_routes.py, as the paired person, in the paired
   project. Every id in the request is checked, and every field that says who acts must be
   that person. A caller cannot bring an identity of its own: the headers that carry one on
   other lanes are dropped here.

A removed phone loses access at its next request; its open streams end too.
"""

from __future__ import annotations

import asyncio
import contextlib
import json
from typing import Optional
from urllib.parse import parse_qsl, urlencode

from fastapi.params import Form
from starlette.routing import Match

from portal_backend import phone_keys, project_ids
from portal_backend.database import db_cursor
from portal_backend.identity_routes import PHONE_SCOPE_KEY
from portal_backend.local_door import DOOR_SCOPE_KEY, header, refuse
from portal_backend.phone_door_listener import CONNECTION_SCOPE_KEY
from portal_backend.phone_routes import ACTOR_FIELDS, DEVICE_ROUTES, PAIRING_ROUTES, PHONE_ROUTES

MAX_JSON_BYTES = 16 * 1024 * 1024
MAX_PAIRING_BYTES = 4 * 1024
BODY_SECONDS = 120.0
LIVE_CHECK_SECONDS = 10.0
UNAUTHORIZED = {"reason": "not_paired", "message": "Pair this phone with the project first."}
NOT_FOR_PHONES = {"reason": "not_for_phones", "message": "This is only possible on the computer."}
OTHER_PERSON = {"reason": "other_person", "message": "This phone acts only for the person it is paired with."}
OTHER_PROJECT = {"reason": "other_project", "message": "This phone is paired with a different project."}
DOOR_CLOSED = {"reason": "phone_access_off", "message": "Phone access is off on the computer."}
BAD_BODY = {"reason": "bad_request", "message": "The request has a wrong form."}

# Never taken from a phone: work tokens, identities set by a proxy or a local page, forwarding.
DROPPED_HEADERS = frozenset({
    b"authorization", b"cookie", b"forwarded", b"origin", b"x-orcha-run-token",
    b"x-orcha-local-actor", b"x-auth-request-user", b"x-auth-request-email", b"x-real-ip",
})
DROPPED_PREFIXES = (b"x-forwarded-", b"x-auth-request-", b"x-orcha-")


class Refused(Exception):
    def __init__(self, status: int, detail: dict):
        super().__init__(detail["reason"])
        self.status, self.detail = status, detail


def _clean_headers(scope) -> list:
    return [(k, v) for k, v in scope.get("headers", [])
            if k.lower() not in DROPPED_HEADERS and not k.lower().startswith(DROPPED_PREFIXES)]


def _bearer(scope) -> Optional[str]:
    scheme, _, key = (header(scope, b"authorization") or "").partition(" ")
    return key.strip() or None if scheme.lower() == "bearer" else None


def _strings(value):
    """Every text in a JSON value, keys included."""
    stack = [value]
    while stack:
        item = stack.pop()
        if isinstance(item, str):
            yield item
        elif isinstance(item, dict):
            stack.extend(item.keys())
            stack.extend(item.values())
        elif isinstance(item, list):
            stack.extend(item)


def _actor_values(value):
    """Every value of a field that says who acts, at any depth."""
    stack = [value]
    while stack:
        item = stack.pop()
        if isinstance(item, dict):
            for key, inner in item.items():
                if key in ACTOR_FIELDS:
                    yield inner
                stack.append(inner)
        elif isinstance(item, list):
            stack.extend(item)


def _model_fields(route) -> tuple[frozenset, frozenset]:
    """(query, top-level body) actor fields that this route declares."""
    dependant = getattr(route, "dependant", None)
    query = {p.alias for p in getattr(dependant, "query_params", [])}
    body = set()
    for param in getattr(dependant, "body_params", []):
        annotation = getattr(param.field_info, "annotation", None)
        for model in (annotation, *getattr(annotation, "__args__", ())):
            body |= set(getattr(model, "model_fields", {}))
    fillable = ACTOR_FIELDS - {"for_human_id"}  # only an agent that acts for a person sends it
    return frozenset(query & fillable), frozenset(body & fillable)


def _takes_a_form(route) -> bool:
    """Does the route declare form fields or a file? Only then is a form passed on. Such a
    route must take its actor from the phone session itself (see _resolve_author)."""
    params = getattr(getattr(route, "dependant", None), "body_params", [])
    return any(isinstance(param.field_info, Form) for param in params)


class PhoneDoor:
    def __init__(self, app, router=None):
        self.app = app
        self.router = router if router is not None else app
        self._open: dict[str, set[asyncio.Task]] = {}
        self._loop: Optional[asyncio.AbstractEventLoop] = None
        self.closed = False  # set before anything else when phone access is turned off

    # ---- ending the connections of a removed phone, or all of them ----

    def disconnect(self, device_id: Optional[str] = None) -> None:
        """End the open requests of one phone, or of every phone. Callable from any thread."""
        def _end():
            devices = [device_id] if device_id is not None else list(self._open)
            for one in devices:
                for task in list(self._open.get(one, ())):
                    task.cancel()
        if self._loop and self._loop.is_running():
            self._loop.call_soon_threadsafe(_end)

    # ---- one request ----

    def _route(self, scope):
        """(method, route template, route) by the application's own router, so the gate and
        the application can never disagree about which route a path means."""
        for route in self.router.routes:
            match, _ = route.matches(scope)
            if match == Match.FULL:
                return (scope.get("method", ""), getattr(route, "path", "")), route
        return None, None

    async def __call__(self, scope, receive, send):
        if scope["type"] not in ("http", "websocket"):
            return
        if self.closed:
            return await refuse(scope, receive, send, 503, DOOR_CLOSED)
        self._loop = asyncio.get_running_loop()
        started = False

        async def watched_send(message):
            nonlocal started
            started = True
            await send(message)

        try:
            await self._admit(scope, receive, watched_send)
        except Refused as error:
            if not started:
                await refuse(scope, receive, send, error.status, error.detail)

    async def _admit(self, scope, receive, send):
        clean = {**scope, "headers": _clean_headers(scope), DOOR_SCOPE_KEY: "phone"}
        clean.pop(PHONE_SCOPE_KEY, None)
        connection = clean.pop(CONNECTION_SCOPE_KEY, None)
        key, route = self._route(scope) if scope["type"] == "http" else (None, None)
        if key in PAIRING_ROUTES:  # all of it inside the connection's time limit
            body = await self._read(receive, MAX_PAIRING_BYTES)
            await self.app(clean, _replay(body, receive), send)
            if connection is not None:
                connection.paired = False  # this request had no key, whatever the one before it had
                connection.wait_again()  # the next step of the pairing gets its own time
            return
        phone = await asyncio.to_thread(self._phone, _bearer(scope))
        if phone is None:
            raise Refused(401, UNAUTHORIZED)
        if key not in PHONE_ROUTES and key not in DEVICE_ROUTES:
            raise Refused(403, NOT_FOR_PHONES)
        clean[PHONE_SCOPE_KEY] = phone
        with _let_through(connection):
            await self._run(clean, receive, send, route, phone)

    @staticmethod
    def _phone(key: Optional[str]) -> Optional[dict]:
        if not key or len(key) > 200:
            return None
        with db_cursor(readonly=True) as (_, cur):
            phone = phone_keys.resolve(cur, key)
        if phone:
            with db_cursor() as (conn, cur):
                if phone_keys.touch(cur, phone["device_id"]):
                    conn.commit()
        return phone

    async def _check_ids(self, scope, receive, route, phone):
        """Refuse an id of another project and an actor who is not the paired person; fill in
        the actor where the route asks for one and the phone sent none."""
        me = phone["agent_id"]
        query_actors, body_actors = _model_fields(route)
        pairs = parse_qsl(scope.get("query_string", b"").decode("latin-1"), keep_blank_values=True)
        actors = [v for k, v in pairs if k in ACTOR_FIELDS]
        texts = [v for _, v in pairs] + [part for part in scope["path"].split("/") if part]
        missing = query_actors - {k for k, _ in pairs}
        if missing:
            pairs += [(name, me) for name in sorted(missing)]
            scope = {**scope, "query_string": urlencode(pairs).encode()}
        content_type = (header(scope, b"content-type") or "").lower()
        form = content_type.startswith("multipart/form-data")
        if form and not _takes_a_form(route):
            raise Refused(400, BAD_BODY)  # its fields would reach the route unchecked
        if scope["method"] not in ("GET", "HEAD") and not form:
            try:
                raw = await asyncio.wait_for(self._read(receive, MAX_JSON_BYTES), BODY_SECONDS)
            except asyncio.TimeoutError as error:
                raise Refused(408, BAD_BODY) from error
            if raw.strip():
                try:
                    body = json.loads(raw)
                except ValueError as error:
                    raise Refused(400, BAD_BODY) from error
                if isinstance(body, dict) and body.get("run_id"):
                    raise Refused(403, NOT_FOR_PHONES)  # only an agent speaks for a run
                actors += list(_actor_values(body))
                texts += list(_strings(body))
                if isinstance(body, dict):
                    for name in body_actors:
                        if body.get(name) is None:
                            body[name] = me
                raw = json.dumps(body).encode()  # one value for each field, as checked here
                scope = _with_body_length(scope, len(raw))
            receive = _replay(raw, receive)
        for value in actors:
            if value is None or value == "":
                continue
            if project_ids.canonical_uuid(value) != me:
                raise Refused(403, OTHER_PERSON)
        ids = {one for one in map(project_ids.canonical_uuid, texts) if one}
        if ids and await asyncio.to_thread(self._foreign, ids, phone["container_id"]):
            raise Refused(403, OTHER_PROJECT)
        return scope, receive

    @staticmethod
    def _foreign(ids, container_id) -> bool:
        with db_cursor(readonly=True) as (_, cur):
            return bool(project_ids.foreign_ids(cur, ids, container_id))

    async def _checked(self, scope, receive, send, route, phone):
        scope, receive = await self._check_ids(scope, receive, route, phone)
        # the body can take minutes to arrive: look again, now that the route is next
        if not await asyncio.to_thread(self._still_paired, phone["device_id"]):
            raise Refused(401, UNAUTHORIZED)
        if self.closed:
            raise Refused(503, DOOR_CLOSED)
        await self.app(scope, receive, send)

    async def _run(self, scope, receive, send, route, phone):
        """Check and run one request, and stop it at any point when the phone is removed."""
        device_id = phone["device_id"]
        task = asyncio.ensure_future(self._checked(scope, receive, send, route, phone))
        self._open.setdefault(device_id, set()).add(task)
        try:
            while True:
                done, _ = await asyncio.wait({task}, timeout=LIVE_CHECK_SECONDS)
                if done:
                    break
                if not await asyncio.to_thread(self._still_paired, device_id):
                    task.cancel()
            if task.cancelled():  # says why, if the answer did not start yet
                raise Refused(503, DOOR_CLOSED) if self.closed else Refused(401, UNAUTHORIZED)
            task.result()  # raise what the route raised
        finally:
            task.cancel()
            tasks = self._open.get(device_id, set())
            tasks.discard(task)
            if not tasks:
                self._open.pop(device_id, None)

    @staticmethod
    def _still_paired(device_id: str) -> bool:
        with db_cursor(readonly=True) as (_, cur):
            return phone_keys.is_live(cur, device_id)

    @staticmethod
    async def _read(receive, limit: int) -> bytes:
        body = b""
        while True:
            message = await receive()
            if message["type"] == "http.disconnect":
                raise Refused(400, BAD_BODY)
            body += message.get("body", b"")
            if len(body) > limit:
                raise Refused(413, {"reason": "too_large", "message": "The request is too large."})
            if not message.get("more_body"):
                return body


@contextlib.contextmanager
def _let_through(connection):
    """While this request runs, its connection does not count as waiting."""
    if connection is None:
        yield
        return
    connection.admitted()
    try:
        yield
    finally:
        connection.answered()


def _replay(body: bytes, receive):
    """A receive() that hands over the checked body once, then the real connection events."""
    sent = False

    async def _receive():
        nonlocal sent
        if not sent:
            sent = True
            return {"type": "http.request", "body": body, "more_body": False}
        return await receive()

    return _receive


def _with_body_length(scope, length: int):
    headers = [(k, v) for k, v in scope["headers"]
               if k.lower() not in (b"content-length", b"transfer-encoding", b"content-type")]
    headers += [(b"content-length", str(length).encode()), (b"content-type", b"application/json")]
    return {**scope, "headers": headers}
