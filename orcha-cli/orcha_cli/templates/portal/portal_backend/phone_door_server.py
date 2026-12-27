"""Serve one application through two doors in one process, and switch the phone door live.

``serve(app, …)`` is what `orcha portal` runs. The local door is the main server: it owns
startup work, signals and shutdown. The phone door is a second listener without any of those,
so migrations and background loops run once. Turning phone access on or off changes only the
second listener; the portal does not restart.
"""

from __future__ import annotations

import asyncio
import concurrent.futures
import contextlib
import json
import os
import pathlib
import socket
import threading
from typing import Optional

from portal_backend import pairing_codes
from portal_backend.door_certificate import CertificateError, ensure_certificate
from portal_backend.local_door import LocalDoor
from portal_backend.phone_door import PhoneDoor
from portal_backend.phone_door_listener import PhoneListener, raise_file_limit

ALL_INTERFACES = "0.0.0.0"
START_TIMEOUT = 20.0
STOP_TIMEOUT = 10.0
NOT_STARTED = "Try again. If this stays, restart Embodent."


class PhoneAccessError(Exception):
    """A plain reason why phone access did not change."""


def config_path() -> Optional[pathlib.Path]:
    root = os.environ.get("ORCHA_LOCAL_REPO_DIR")
    return pathlib.Path(root) / ".claude" / "orcha.json" if root else None


def _write_config(**values) -> None:
    path = config_path()
    if path is None:
        raise PhoneAccessError("This portal has no project folder, so the setting cannot be saved.")
    try:
        cfg = {**json.loads(path.read_text()), **values}
        tmp = path.with_name(path.name + ".tmp")
        tmp.write_text(json.dumps(cfg, indent=2) + "\n")
        os.replace(tmp, path)
    except (OSError, ValueError) as error:
        raise PhoneAccessError("This project's orcha.json could not be changed.") from error


class PhoneAccess:
    """The phone door of this process: on, off, and why not."""

    def __init__(self):
        self.managed = False  # True once serve() runs: a native portal with two doors
        self.enabled = False  # what the person chose
        self.port: Optional[int] = None
        self.fingerprint: Optional[bytes] = None
        self.reason: Optional[str] = None  # why it is not open although it is on
        self._app = None
        self._loop: Optional[asyncio.AbstractEventLoop] = None
        self._server = None
        self._task: Optional[asyncio.Task] = None
        self._door: Optional[PhoneDoor] = None
        self._listener: Optional[PhoneListener] = None
        self._files = 256
        self._switch = threading.Lock()
        self._starting = asyncio.Lock()

    @property
    def open(self) -> bool:
        return self._server is not None

    def configure(self, app, port: Optional[int], enabled: bool) -> None:
        self._app, self.port, self.enabled, self.managed = app, port, enabled, True
        self._files = raise_file_limit()

    # ---- called from routes (worker threads) ----

    def set_enabled(self, enabled: bool) -> None:
        """Save the choice and act on it now. Raises PhoneAccessError with a plain reason."""
        with self._switch:
            if not self.managed or self._loop is None:
                raise PhoneAccessError("Phone access is not available for this portal.")
            if not enabled:
                # Close first, save second: a full disk must not keep the door open.
                self.enabled = False
                pairing_codes.CODES.cancel_all()
                try:
                    self._call(self._stop(), STOP_TIMEOUT)
                finally:
                    _write_config(phone_access=False, bind="loopback")
                return
            port = self.port or _free_port()
            _write_config(phone_access=True, bind="loopback", phone_port=port)
            self.port, self.enabled = port, True
            self._call(self._start(), START_TIMEOUT)
            if not self.open:
                raise PhoneAccessError(self.reason or NOT_STARTED)

    def disconnect(self, device_id: str) -> None:
        if self._door:
            self._door.disconnect(device_id)

    def _call(self, coroutine, timeout: float):
        try:
            return asyncio.run_coroutine_threadsafe(coroutine, self._loop).result(timeout)
        except (TimeoutError, concurrent.futures.TimeoutError) as error:  # two classes in Python 3.10
            raise PhoneAccessError(NOT_STARTED) from error

    # ---- on the event loop ----

    async def run_in_loop(self) -> None:
        """Remember the loop, and open the door when the person left it on."""
        self._loop = asyncio.get_running_loop()
        if self.enabled:
            await self._start()

    async def _start(self) -> None:
        async with self._starting:
            if self._server is None and self.enabled:
                await self._open_door()
            if not self.enabled:  # turned off during the start, when there was no door to close yet
                await self._stop()

    async def _open_door(self) -> None:
        import uvicorn

        self.reason = None
        try:
            pem, self.fingerprint = await asyncio.to_thread(ensure_certificate)
            listener = _listen(self.port)
        except CertificateError as error:
            self.reason = str(error)
        except OSError:
            self.reason = f"Another program on this computer uses port {self.port}. Close it, then try again."
        if self.reason:
            print(f"[orcha] phone access is on, but the phone door is closed: {self.reason}", flush=True)
            return
        door = PhoneDoor(self._app)
        config = uvicorn.Config(door, lifespan="off", proxy_headers=False, server_header=False,
                                ssl_certfile=str(pem), log_level="info",
                                access_log=False, timeout_graceful_shutdown=2,
                                ws="none")  # phones use no WebSocket: an upgrade is a normal request
        try:
            config.load()
            import ssl
            config.ssl.minimum_version = ssl.TLSVersion.TLSv1_2
        except Exception as error:  # noqa: BLE001 - a closed door with a reason, never plain HTTP
            listener.close()
            self.reason = f"The certificate files cannot be used ({type(error).__name__})."
            print(f"[orcha] phone access is on, but the phone door is closed: {self.reason}", flush=True)
            return
        server = uvicorn.Server(config)
        server.capture_signals = contextlib.nullcontext  # signals belong to the local door
        # A local name: Off may run _stop() meanwhile. It finds no door yet, and _start() closes this one.
        task = asyncio.ensure_future(server.serve(sockets=[]))  # phone_door_listener.py accepts
        for _ in range(200):
            if server.started or task.done():
                break
            await asyncio.sleep(0.02)
        if not server.started:
            listener.close()
            self.reason = NOT_STARTED
            return
        self._server, self._door, self._task = server, door, task
        self._listener = PhoneListener(listener, server, self._files)
        print(f"[orcha] phone door open on port {self.port} (paired phones only)", flush=True)

    async def _stop(self) -> None:
        server, door, listener, task = self._server, self._door, self._listener, self._task
        self._server = self._door = self._listener = self._task = None
        if server is None:
            return
        door.closed = True  # first: also for a connection that is still in its TLS handshake
        listener.close()
        door.disconnect()
        server.should_exit = True
        with contextlib.suppress(asyncio.TimeoutError, asyncio.CancelledError):
            await asyncio.wait_for(asyncio.shield(task), 5)
        if not task.done():
            server.force_exit = True
            task.cancel()
        print("[orcha] phone door closed", flush=True)


def _listen(port: int) -> socket.socket:
    listener = socket.socket(socket.AF_INET, socket.SOCK_STREAM)
    try:
        listener.setsockopt(socket.SOL_SOCKET, socket.SO_REUSEADDR, 1)
        listener.bind((ALL_INTERFACES, port))
        listener.listen(128)
        listener.setblocking(False)
        return listener
    except OSError:
        listener.close()
        raise


def _free_port() -> int:
    """A port for the phone door that no program and no other project on this computer uses."""
    from orcha_cli import cli_stacks_registry

    return cli_stacks_registry.free_phone_port()


PHONE_ACCESS = PhoneAccess()


def serve(app, *, port: int, phone_port: Optional[int], phone_access: bool,
          sandbox_host: Optional[str] = None, log_level="info") -> None:
    """Run the portal for this computer, and for paired phones when access is on."""
    import uvicorn

    PHONE_ACCESS.configure(app, phone_port, phone_access)
    config = uvicorn.Config(LocalDoor(app, port, sandbox_host=sandbox_host), host="127.0.0.1", port=port, proxy_headers=False,
                            lifespan="on", log_level=log_level)
    server = uvicorn.Server(config)

    async def _both() -> None:
        main = asyncio.ensure_future(server.serve())
        while not server.started and not main.done():
            await asyncio.sleep(0.05)
        if not main.done():
            await PHONE_ACCESS.run_in_loop()
        try:
            await main
        finally:
            await PHONE_ACCESS._stop()

    factory = config.get_loop_factory() if hasattr(config, "get_loop_factory") else None
    if factory is not None and hasattr(asyncio, "Runner"):  # uvloop, as uvicorn.run picks it
        with asyncio.Runner(loop_factory=factory) as runner:
            runner.run(_both())
    else:
        asyncio.run(_both())
