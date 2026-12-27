"""The two doors of a real `orcha portal` process: TLS, the network address, off and on, stop.

The portal gets its own HOME, project folder, database and ports, so it never meets a project
of the computer that runs the tests.
"""

import hashlib
import http.client
import json
import os
import pathlib
import resource
import secrets
import signal
import socket
import ssl
import subprocess
import sys
import time

import pytest

from portal_backend import pairing_codes as codes
from portal_backend.computer_addresses import phone_addresses

REPO = pathlib.Path(__file__).resolve().parent.parent
NETWORK = next((a["address"] for a in phone_addresses()), "127.0.0.1")


def _free_port():
    with socket.socket() as probe:
        probe.bind(("", 0))
        return probe.getsockname()[1]


def _listens(host, port):
    try:
        with socket.create_connection((host, port), timeout=2):
            return True
    except OSError:
        return False


class Portal:
    def __init__(self, tmp_path, files=None, **settings):
        self.root, self.port, self.phone_port = tmp_path / "project", _free_port(), _free_port()
        home = tmp_path / "home"
        for folder in (self.root / ".claude", self.root / ".orcha", home):
            folder.mkdir(parents=True, exist_ok=True)
        subprocess.run(["git", "init", "-q", str(self.root)], check=True)
        self.config = self.root / ".claude" / "orcha.json"
        self.config.write_text(json.dumps({
            "project_name": "live-test", "runtime": "native", "db_path": ".orcha/orcha.db", "api_port": self.port,
            "bridge_port": _free_port(), "phone_port": self.phone_port, **settings}))
        self.log = tmp_path / "portal.log"
        env = {"PATH": os.environ["PATH"], "HOME": str(home), "PYTHONPATH": str(REPO / "orcha-cli")}
        self.process = subprocess.Popen(
            [sys.executable, "-m", "orcha_cli", "portal", "--project-dir", str(self.root)],
            env=env, stdout=open(self.log, "w"), stderr=subprocess.STDOUT,
            preexec_fn=(lambda: resource.setrlimit(resource.RLIMIT_NOFILE, (files, files))) if files else None)
        self.wait(lambda: self.mac("GET", "/api/containers")[0] == 200)

    def wait(self, ready, seconds=30):
        end = time.monotonic() + seconds
        while time.monotonic() < end:
            try:
                if ready():
                    return
            except OSError:
                pass
            assert self.process.poll() is None, self.log.read_text()
            time.sleep(0.05)
        raise AssertionError(self.log.read_text())

    def mac(self, method, path, body=None):
        c = http.client.HTTPConnection("localhost", self.port, timeout=30)
        c.request(method, path, json.dumps(body) if body is not None else None, {"Content-Type": "application/json"})
        answer = c.getresponse()
        return answer.status, json.loads(answer.read() or b"null")

    def tls(self):
        context = ssl.SSLContext(ssl.PROTOCOL_TLS_CLIENT)
        context.check_hostname, context.verify_mode = False, ssl.CERT_NONE  # the phone checks F instead
        c = http.client.HTTPSConnection(NETWORK, self.phone_port, timeout=30, context=context)
        c.connect()
        return c, hashlib.sha256(c.sock.getpeercert(binary_form=True)).digest()

    def phone(self, method, path, body=None, key=None):
        c, _ = self.tls()
        headers = {"Content-Type": "application/json", **({"Authorization": f"Bearer {key}"} if key else {})}
        c.request(method, path, json.dumps(body) if body is not None else None, headers)
        answer = c.getresponse()
        return answer.status, json.loads(answer.read() or b"null")

    def stop(self):
        if self.process.poll() is None:
            self.process.send_signal(signal.SIGTERM)
            try:
                self.process.wait(10)
            except subprocess.TimeoutExpired:
                self.process.kill()


@pytest.fixture
def start(tmp_path):
    running = []

    def _start(**settings):
        running.append(Portal(tmp_path, **settings))
        return running[-1]

    yield _start
    for portal in running:
        portal.stop()


def _project(portal):
    _, made = portal.mac("POST", "/api/containers", {"name": "live-secret"})
    cid = made["container_id"]
    portal.mac("POST", f"/api/containers/{cid}/agents", {"alias": "anna", "role": "owner", "kind": "human"})
    return cid


def _open(portal, cid):
    """Ready to pair: the port answers a moment before the portal says that the door is open."""
    portal.wait(lambda: portal.mac("GET", f"/api/containers/{cid}/pairing/phones")[1]["open"])


def _pair(portal, cid):
    status, shown = portal.mac("POST", f"/api/containers/{cid}/pairing/code", {})
    assert status == 201, shown
    nonce = secrets.token_bytes(32)
    _, fingerprint = portal.tls()
    status, s = portal.phone("POST", "/api/pair/start", {"v": 1, "client_nonce": codes.b64u(nonce)})
    assert status == 200 and s["iterations"] >= 600_000
    k = codes.derive_key(codes.normalize_code(shown["code"]), codes.unb64u(s["server_nonce"], 32), nonce, fingerprint,
                         s["iterations"])
    status, out = portal.phone("POST", "/api/pair/finish", {
        "v": 1, "session": s["session"], "label": "Phone", "platform": "android",
        "proof": codes.b64u(codes.phone_proof(k, s["session"], "Phone", "android"))})
    assert status == 200, out
    assert out["proof"] == codes.b64u(codes.mac_proof(k, s["session"], out["key"], out["device_id"],
                                                      out["container_id"], out["human_agent_id"]))
    return out, shown["code"]


def test_the_network_gets_nothing_before_a_phone_is_paired(start):
    portal = start(bind="lan")  # the older setting: the change-over opens the phone door only
    cid = _project(portal)
    _open(portal, cid)
    if NETWORK != "127.0.0.1":
        assert not _listens(NETWORK, portal.port)
    for path in ("/", "/docs", "/openapi.json", "/api/containers", f"/api/containers/{cid}", "/assets/styles.css"):
        status, body = portal.phone("GET", path)
        assert status == 401 and "live-secret" not in json.dumps(body), path
    with pytest.raises((OSError, http.client.HTTPException)):  # no plain HTTP on that port
        plain = http.client.HTTPConnection(NETWORK, portal.phone_port, timeout=5)
        plain.request("GET", "/api/containers")
        plain.getresponse()
    out, code = _pair(portal, cid)
    status, listed = portal.phone("GET", "/api/containers", key=out["key"])
    assert status == 200 and [c["id"] for c in listed["containers"]] == [cid]
    log = portal.log.read_text()
    assert out["key"] not in log and code not in log and codes.normalize_code(code) not in log


def test_off_closes_the_door_at_once_and_on_opens_it_for_the_same_phone(start):
    portal = start(phone_access=True)
    cid = _project(portal)
    _open(portal, cid)
    out, _ = _pair(portal, cid)
    pid = portal.process.pid
    stream, _ = portal.tls()  # an open, idle connection of a paired phone
    stream.request("GET", "/api/containers", headers={"Authorization": f"Bearer {out['key']}"})
    stream.getresponse().read()

    begin = time.monotonic()
    status, state = portal.mac("PUT", f"/api/containers/{cid}/pairing/access", {"enabled": False})
    assert status == 200 and (state["enabled"], state["open"]) == (False, False)
    assert time.monotonic() - begin < 8
    assert not _listens(NETWORK, portal.phone_port)
    with pytest.raises((OSError, http.client.HTTPException)):
        stream.request("GET", "/api/containers", headers={"Authorization": f"Bearer {out['key']}"})
        stream.getresponse()
    assert [p["label"] for p in state["phones"]] == ["Phone"]  # still in the list
    saved = json.loads(portal.config.read_text())
    assert (saved["phone_access"], saved["bind"]) == (False, "loopback")
    assert portal.mac("POST", f"/api/containers/{cid}/pairing/code", {})[0] == 409

    status, state = portal.mac("PUT", f"/api/containers/{cid}/pairing/access", {"enabled": True})
    assert status == 200 and state["open"]
    assert portal.phone("GET", "/api/containers", key=out["key"])[0] == 200  # no new code needed
    assert portal.process.pid == pid and portal.process.poll() is None  # the portal did not restart


def test_off_also_ends_a_connection_that_was_not_encrypted_yet(start):
    portal = start(phone_access=True)
    cid = _project(portal)
    _open(portal, cid)
    out, _ = _pair(portal, cid)
    early = socket.create_connection((NETWORK, portal.phone_port), timeout=5)
    time.sleep(0.3)
    assert portal.mac("PUT", f"/api/containers/{cid}/pairing/access", {"enabled": False})[0] == 200
    context = ssl.SSLContext(ssl.PROTOCOL_TLS_CLIENT)
    context.check_hostname, context.verify_mode = False, ssl.CERT_NONE
    with pytest.raises(OSError):
        late = context.wrap_socket(early)
        late.sendall(f"GET /api/containers HTTP/1.1\r\nHost: x\r\nAuthorization: Bearer {out['key']}\r\n\r\n".encode())
        if not late.recv(100):
            raise ConnectionError("closed")


def test_many_connections_from_the_network_do_not_stop_the_portal(start):
    """With the small file limit of macOS (256) that nobody can raise here."""
    portal = start(files=256, phone_access=True)
    cid = _project(portal)
    _open(portal, cid)
    out, _ = _pair(portal, cid)
    soft, hard = resource.getrlimit(resource.RLIMIT_NOFILE)
    if soft < 1024:
        resource.setrlimit(resource.RLIMIT_NOFILE, (1024, hard))
    flood = []
    try:
        for _ in range(300):  # more would wait in the queue of the system until the first ones end
            flood.append(socket.create_connection((NETWORK, portal.phone_port), timeout=5))
        for _ in range(5):
            assert portal.mac("GET", f"/api/containers/{cid}")[0] == 200
            assert portal.phone("GET", "/api/containers", key=out["key"])[0] == 200
    finally:
        for one in flood:
            one.close()
        resource.setrlimit(resource.RLIMIT_NOFILE, (soft, hard))


def test_a_new_project_has_no_phone_door(start):
    portal = start()
    assert not _listens(NETWORK, portal.phone_port)
    assert _listens("127.0.0.1", portal.port)


def test_a_door_that_cannot_open_leaves_the_portal_up_and_says_why(start):
    with socket.socket() as taken:
        taken.bind(("0.0.0.0", 0))
        taken.listen()
        portal = start(phone_access=True, phone_port=taken.getsockname()[1])
        cid = _project(portal)
        portal.wait(lambda: portal.mac("GET", f"/api/containers/{cid}/pairing/phones")[1]["reason"])
        state = portal.mac("GET", f"/api/containers/{cid}/pairing/phones")[1]
        assert (state["enabled"], state["open"]) == (True, False) and "uses port" in state["reason"]


def test_one_stop_signal_ends_both_doors(start):
    portal = start(phone_access=True)
    cid = _project(portal)
    _open(portal, cid)
    _pair(portal, cid)
    begin = time.monotonic()
    portal.process.send_signal(signal.SIGTERM)
    assert portal.process.wait(8) in (0, -signal.SIGTERM)
    assert time.monotonic() - begin < 8
    assert not _listens(NETWORK, portal.phone_port) and not _listens("127.0.0.1", portal.port)
