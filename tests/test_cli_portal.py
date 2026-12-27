"""GH #258 PR R1: `orcha portal` runs the packaged portal as a host process.

The environment it builds must mirror templates/docker-compose.yml.j2 with host
paths in place of container mounts, with compose's precedence (shell > .orcha/.env
> derived). uvicorn itself is never started here: `uvicorn.run` is monkeypatched.
"""
import json
import pathlib
import re
import sys
import types

import pytest

from orcha_cli import __main__ as cli  # noqa: E402 (conftest puts orcha-cli on sys.path)
from orcha_cli import cli_portal

CFG = {"project_name": "demo", "api_port": 8123, "db_port": 5499, "bridge_port": 8799}

# Every variable compose hands the portal that must also exist natively. Secrets and
# pass-throughs (LLM key, pairing host, PAT, plan) are only set when the user has them.
NATIVE_KEYS = {
    "DATABASE_URL",
    "MIGRATIONS_DIR",
    "ORCHA_ATTACHMENTS_DIR",
    "ORCHA_TERMINAL_WS_URL",
    "ORCHA_GITHUB_TOKEN_FILE",
    "ORCHA_GITHUB_TOKENS_FILE",
    "ORCHA_LOCAL_REPO_DIR",
    "ORCHA_LOCAL_REPO_NAME",
}


def _project(tmp_path: pathlib.Path, cfg=None, env_lines=()) -> pathlib.Path:
    (tmp_path / ".claude").mkdir()
    (tmp_path / ".claude" / "orcha.json").write_text(json.dumps(cfg or CFG))
    (tmp_path / ".orcha").mkdir()
    if env_lines:
        (tmp_path / ".orcha" / ".env").write_text("\n".join(env_lines) + "\n")
    return tmp_path


def test_env_has_every_native_key_with_host_paths(tmp_path):
    root = _project(tmp_path)
    env = cli_portal.build_portal_env(root, CFG, base_env={})
    assert NATIVE_KEYS <= set(env)
    assert env["DATABASE_URL"] == "postgresql://orcha:orcha@localhost:5499/orcha"
    assert env["ORCHA_TERMINAL_WS_URL"] == "ws://127.0.0.1:8799"
    assert env["ORCHA_ATTACHMENTS_DIR"] == str(root / ".claude" / ".orcha-attachments")
    assert env["ORCHA_GITHUB_TOKEN_FILE"] == str(root / ".orcha" / "github-token")
    assert env["ORCHA_GITHUB_TOKENS_FILE"] == str(root / ".orcha" / "github-tokens.json")
    assert env["ORCHA_LOCAL_REPO_DIR"] == str(root)
    assert env["ORCHA_LOCAL_REPO_NAME"] == "demo"
    migrations = pathlib.Path(env["MIGRATIONS_DIR"])
    assert (migrations / "001_init.sql").is_file()
    assert "ORCHA_WAKES_DIR" not in env   # set by compose, read by nobody


def test_native_project_gets_the_sqlite_migrations(tmp_path):
    """A native portal runs on SQLite, so it must apply migrations/sqlite (the baseline),
    never the Postgres files (001_init.sql halts SQLite on CREATE EXTENSION)."""
    cfg = {"project_name": "demo", "api_port": 8123, "bridge_port": 8799, "runtime": "native",
           "db_path": ".orcha/orcha.db"}
    root = _project(tmp_path, cfg)
    env = cli_portal.build_portal_env(root, cfg, base_env={})
    migrations = pathlib.Path(env["MIGRATIONS_DIR"])
    assert (migrations / "001_baseline.sql").is_file()
    assert not (migrations / "001_init.sql").exists()
    assert env["ORCHA_DB_PATH"] == str(root / ".orcha" / "orcha.db")
    assert "DATABASE_URL" not in env


def test_precedence_shell_over_env_file_over_derived(tmp_path):
    root = _project(
        tmp_path,
        env_lines=(
            "# comment",
            "ORCHA_SECRET_KEY=from-file",
            "ORCHA_PLAN=file-plan",
            "DATABASE_URL=postgresql://file/db",
        ),
    )
    env = cli_portal.build_portal_env(
        root, CFG, base_env={"ORCHA_PLAN": "shell-plan"}
    )
    assert env["ORCHA_PLAN"] == "shell-plan"             # shell beats .env
    assert env["ORCHA_SECRET_KEY"] == "from-file"        # .env beats nothing
    assert env["DATABASE_URL"] == "postgresql://file/db"  # .env beats the derived default


def test_mount_paths_are_not_overridable_from_env_file(tmp_path):
    root = _project(tmp_path, env_lines=("ORCHA_ATTACHMENTS_DIR=/app/orcha-attachments",))
    env = cli_portal.build_portal_env(root, CFG, base_env={})
    assert env["ORCHA_ATTACHMENTS_DIR"] == str(root / ".claude" / ".orcha-attachments")


def test_the_portal_itself_is_never_on_the_network(tmp_path):
    native = {**CFG, "runtime": "native"}
    root = _project(tmp_path, cfg=native)
    for cfg in (native, {**native, "bind": "lan"}, {**native, "phone_access": True}):
        env = cli_portal.build_portal_env(root, cfg, base_env={"ORCHA_BIND": "lan"})
        assert env["ORCHA_BIND"] == "loopback"
    assert "ORCHA_BIND" not in cli_portal.build_portal_env(root, CFG, base_env={})  # Docker-era config


def test_phone_access_needs_its_own_setting():
    assert cli_portal.phone_access({"phone_access": True}) is True
    for cfg in ({}, {"bind": "lan"}, {"phone_access": "yes"}, {"phone_access": 1}, {"phone_access": False}):
        assert cli_portal.phone_access(cfg) is False


def test_change_over_from_the_older_setting(tmp_path, monkeypatch, capsys):
    monkeypatch.setattr(cli_portal.cli_stacks_registry, "free_phone_port", lambda: 9004)
    root = _project(tmp_path, cfg={**CFG, "runtime": "native", "bind": "lan"})
    out = cli_portal.migrate_bind(root, cli_portal.load_project_config(root))
    assert (out["bind"], out["phone_access"], out["phone_port"]) == ("loopback", True, 9004)
    assert cli_portal.load_project_config(root) == out  # an older Orcha now reads "loopback"
    assert "Pair each phone again" in capsys.readouterr().out
    assert cli_portal.migrate_bind(root, out) == out and capsys.readouterr().out == ""
    # A person who turned phone access off keeps it off.
    assert cli_portal.migrate_bind(root, {**out, "bind": "lan", "phone_access": False})["phone_access"] is False


def test_docker_portal_template_is_explicitly_loopback_bound():
    template = (cli_portal.templates_dir() / "docker-compose.yml.j2").read_text()
    assert "ORCHA_BIND: loopback" in template
    assert 'ports: ["127.0.0.1:{{ api_port }}:8000"]' in template


def test_portal_dir_is_the_packaged_portal():
    portal = cli_portal.portal_dir()
    assert (portal / "main.py").is_file()
    assert (portal / "portal_backend" / "database.py").is_file()
    assert (portal / "static" / "dist" / "index.html").is_file()


def test_downgrade_guard(tmp_path):
    root = _project(tmp_path)
    migrations = root / ".orcha" / "migrations"
    migrations.mkdir()
    (migrations / "999_future.sql").write_text("-- newer than this CLI\n")
    with pytest.raises(SystemExit, match="migration 999"):
        cli_portal.check_migration_tip(root, allow_downgrade=False)
    cli_portal.check_migration_tip(root, allow_downgrade=True)


def test_missing_orcha_json_exits_with_hint(tmp_path):
    with pytest.raises(SystemExit, match="orcha.json"):
        cli_portal.load_project_config(tmp_path)


def test_cmd_portal_runs_uvicorn_with_project_settings(tmp_path, monkeypatch):
    root = _project(tmp_path, env_lines=("ORCHA_SECRET_KEY=k",))
    calls = []
    fake_uvicorn = types.SimpleNamespace(run=lambda app, **kw: calls.append((app, kw)))
    monkeypatch.setitem(sys.modules, "uvicorn", fake_uvicorn)
    monkeypatch.setattr(cli_portal.cli_project_setup, "export_gh_token", lambda: None)
    monkeypatch.setattr(cli_portal.cli_project_setup, "discover_pairing_host", lambda: None)
    for key in NATIVE_KEYS | {"ORCHA_SECRET_KEY"}:
        monkeypatch.delenv(key, raising=False)
    monkeypatch.setattr(sys, "path", list(sys.path))
    monkeypatch.setattr(cli_portal.os, "environ", dict(cli_portal.os.environ))

    args = cli.build_parser().parse_args(["portal", "--project-dir", str(root)])
    args.func(args)

    assert calls == [
        (
            "main:app",
            {
                "host": "127.0.0.1",
                "port": 8123,
                "proxy_headers": False,
                "forwarded_allow_ips": "127.0.0.1",
                "log_level": "info",
            },
        )
    ]
    assert sys.path[0] == str(cli_portal.portal_dir())
    assert cli_portal.os.environ["ORCHA_SECRET_KEY"] == "k"
    assert cli_portal.os.environ["ORCHA_LOCAL_REPO_DIR"] == str(root)
    assert (root / ".claude" / ".orcha-attachments").is_dir()


@pytest.fixture
def started(tmp_path, monkeypatch):
    """`orcha portal` with recorded servers: ("uvicorn"|"doors", options)."""
    calls = []
    monkeypatch.setitem(sys.modules, "uvicorn", types.SimpleNamespace(run=lambda app, **kw: calls.append(("uvicorn", kw))))
    from portal_backend import phone_door_server
    monkeypatch.setattr(phone_door_server, "serve", lambda app, **kw: calls.append(("doors", kw)))
    monkeypatch.setattr(cli_portal.cli_stacks_registry, "free_phone_port", lambda: 9004)
    monkeypatch.setattr(cli_portal.cli_project_setup, "export_gh_token", lambda: None)
    monkeypatch.setattr(cli_portal.cli_project_setup, "discover_pairing_host", lambda: None)
    monkeypatch.setattr(sys, "path", list(sys.path))
    environ = {k: v for k, v in cli_portal.os.environ.items() if k != "ORCHA_TRUST_PROXY_USER"}
    monkeypatch.setattr(cli_portal.os, "environ", environ)

    def run(cfg, *argv, **env):
        calls.clear()
        root = tmp_path / str(len(list(tmp_path.iterdir())))
        root.mkdir()
        _project(root, cfg={**CFG, **cfg}, env_lines=("ORCHA_SECRET_KEY=k",))
        environ.update(env)
        args = cli.build_parser().parse_args(["portal", "--project-dir", str(root), *argv])
        args.func(args)
        return calls[0]

    return run


def test_a_native_portal_opens_the_two_doors(started):
    def doors(*args):
        name, options = started(*args)
        # each project gets its own name for the Docker sandbox, one that no network can know
        sandbox_host = options.pop("sandbox_host")
        assert re.fullmatch(r"orcha-[0-9a-f]{20}\.internal", sandbox_host)
        names.add(sandbox_host)
        return name, options

    names = set()
    assert doors({"runtime": "native"}) == ("doors", {"port": 8123, "phone_port": None, "phone_access": False})
    assert doors({"runtime": "native", "phone_access": True, "phone_port": 9010}, "--port", "9001") == (
        "doors", {"port": 9001, "phone_port": 9010, "phone_access": True})
    assert doors({"runtime": "native", "bind": "lan"}) == (
        "doors", {"port": 8123, "phone_port": 9004, "phone_access": True})
    assert len(names) == 3
    assert started({"runtime": "native", "sandbox_host": "kept.internal"})[1]["sandbox_host"] == "kept.internal"


def test_no_flag_or_setting_opens_the_portal_to_the_network(started):
    for cfg in ({}, {"runtime": "native"}):
        for host in ("0.0.0.0", "192.168.1.20", "::"):
            with pytest.raises(SystemExit, match="only listens on this computer"):
                started(cfg, "--host", host)
    assert started({"bind": "lan"})[1]["host"] == "127.0.0.1"


def test_behind_a_sign_in_proxy_there_are_no_doors(started):
    name, options = started({"runtime": "native", "phone_access": True}, "--host", "0.0.0.0", ORCHA_TRUST_PROXY_USER="1")
    assert name == "uvicorn" and options["host"] == "0.0.0.0" and options["proxy_headers"] is True
