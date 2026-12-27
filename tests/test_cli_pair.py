"""`orcha pair [--on | --off]`: phone access of a native project from the terminal."""

import json
import signal

import pytest

from orcha_cli import __main__ as cli  # noqa: E402 (conftest puts orcha-cli on sys.path)
from orcha_cli import cli_pair


@pytest.fixture(autouse=True)
def portal(monkeypatch):
    """The answer of the running portal. Never a real call: port 8000 can be a live project."""
    state = {"answer": (0, {}), "calls": []}

    def call(cfg, method, path, body=None):
        state["calls"].append((method, path, body))
        return state["answer"]

    monkeypatch.setattr(cli_pair, "_portal", call)
    monkeypatch.setattr(cli_pair, "serve_running", lambda r: None)
    monkeypatch.setattr("orcha_cli.cli_stacks_registry.free_phone_port", lambda: 9004)
    return state


def _project(tmp_path, **cfg):
    (tmp_path / ".claude").mkdir()
    (tmp_path / ".claude" / "orcha.json").write_text(json.dumps({"runtime": "native", "api_port": 8000, **cfg}))
    return tmp_path


def _run(root, *argv):
    args = cli.build_parser().parse_args(["pair", *argv, "--project-dir", str(root)])
    args.func(args)


def _cfg(root):
    return json.loads((root / ".claude" / "orcha.json").read_text())


@pytest.mark.parametrize("flag,enabled", [("--on", True), ("--lan", True), ("--off", False), ("--local", False)])
def test_a_running_portal_changes_at_once(tmp_path, portal, capsys, flag, enabled):
    portal["answer"] = (200, {"port": 9004})
    root = _project(tmp_path)
    _run(root, flag)
    assert portal["calls"] == [("PUT", "access", {"enabled": enabled})]
    assert _cfg(root) == {"runtime": "native", "api_port": 8000}  # the portal saves the choice
    assert ("phone access is on" if enabled else "No device on the network") in capsys.readouterr().out


def test_off_works_when_the_portal_does_not_answer(tmp_path, monkeypatch, capsys):
    root = _project(tmp_path, bind="lan", phone_access=True)
    killed = []
    monkeypatch.setattr(cli_pair, "serve_running", lambda r: 4242)
    monkeypatch.setattr(cli_pair, "read_state", lambda r: {"children": {"portal": {"pid": 777}}})
    monkeypatch.setattr(cli_pair.os, "kill", lambda pid, sig: killed.append((pid, sig)))
    _run(root, "--off")
    assert (_cfg(root)["bind"], _cfg(root)["phone_access"]) == ("loopback", False)
    assert killed == [(777, signal.SIGTERM)] and "restarting" in capsys.readouterr().out


@pytest.mark.parametrize("status", [404, 409, 500])
def test_off_also_closes_a_portal_that_refuses(tmp_path, portal, status):
    portal["answer"] = (status, {"detail": "no"})
    root = _project(tmp_path, bind="lan", phone_access=True)
    _run(root, "--off")
    assert (_cfg(root)["bind"], _cfg(root)["phone_access"]) == ("loopback", False)


def test_on_without_a_running_portal_is_saved_for_the_next_start(tmp_path, capsys):
    root = _project(tmp_path)
    _run(root, "--on")
    assert _cfg(root) == {"runtime": "native", "api_port": 8000, "bind": "loopback", "phone_access": True, "phone_port": 9004}
    assert "orcha up" in capsys.readouterr().out


def test_on_shows_why_the_door_did_not_open(tmp_path, portal):
    portal["answer"] = (409, {"detail": {"reason": "phone_door_closed", "message": "Another program uses port 9004."}})
    root = _project(tmp_path)
    with pytest.raises(SystemExit, match="Another program uses port 9004"):
        _run(root, "--on")
    assert "phone_access" not in _cfg(root)


def test_no_flag_prints_the_setting_and_the_phones(tmp_path, portal, capsys):
    root = _project(tmp_path)
    _run(root)
    assert "phone access: off" in capsys.readouterr().out
    portal["answer"] = (200, {"open": True, "enabled": True, "port": 9004, "phones": [{"label": "Pixel", "person": "anna"}]})
    _run(root)
    out = capsys.readouterr().out
    assert "on, port 9004" in out and "Pixel (anna), last used never" in out
    assert _cfg(root) == {"runtime": "native", "api_port": 8000}


def test_docker_project_is_left_alone(tmp_path, portal, capsys):
    root = _project(tmp_path, runtime="docker")
    _run(root, "--on")
    assert "phone_access" not in _cfg(root) and portal["calls"] == []
    assert "Docker" in capsys.readouterr().out
