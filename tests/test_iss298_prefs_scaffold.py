"""#298 — the project-preferences file is a PACKAGED TEMPLATE asset, scaffolded by the CLI.

Ship `orcha_cli/templates/project-preferences.md` so every project gets the canonical agent
rulebook. `orcha up`/`orcha upgrade` backfill missing files and replace only the unsafe retired
project-autonomy section in older generated copies, preserving project-specific rules.

Host-CLI unit tests only — no docker, no live API. Every docker/daemon/bridge side effect that
cmd_init / cmd_up / cmd_upgrade trigger is stubbed, so we assert purely on the materialized file.
"""
import argparse
import json
import pathlib

from orcha_cli import __main__ as cli  # noqa: E402  (conftest puts orcha-cli on sys.path)
from orcha_cli import terminal_bridge as tb


PREFS_REL = pathlib.Path("docs") / "orcha-project-preferences.md"


# --------------------------------------------------------------------------- helpers

def _init_namespace(**over) -> argparse.Namespace:
    ns = dict(
        name="demo", api_port=None, db_port=None, bridge_port=None,
        force=False, reset_data=False, no_container=True, objective=None,
        as_user="tester",
    )
    ns.update(over)
    return argparse.Namespace(**ns)


def _stub_externals(monkeypatch):
    monkeypatch.setattr(cli, "_compose", lambda *a, **k: None)
    monkeypatch.setattr(cli, "_copy_tree", lambda *a, **k: None)
    monkeypatch.setattr(cli, "ensure_daemon", lambda *a, **k: None)
    monkeypatch.setattr(cli, "_wait_for_portal", lambda *a, **k: None)
    monkeypatch.setattr(cli, "_install_orcha_skill_templates", lambda root: ([], []))
    monkeypatch.setattr(cli, "_write_hook_config", lambda *a, **k: False)
    monkeypatch.setattr(cli, "_install_llm_util", lambda *a, **k: None)
    monkeypatch.setattr(tb, "ensure_bridge", lambda *a, **k: None)
    monkeypatch.setattr(cli, "_find_free_port", lambda start, span=100: start)


def _make_existing_project(tmp_path: pathlib.Path) -> None:
    orcha = tmp_path / ".orcha"
    orcha.mkdir()
    (orcha / "docker-compose.yml").write_text("services: {}\n")
    claude = tmp_path / ".claude"
    claude.mkdir()
    cfg = {"project_name": "demo", "db_port": 5436, "api_port": 8003,
           "bridge_port": 8765, "api_base_url": "http://localhost:8003"}
    (claude / "orcha.json").write_text(json.dumps(cfg, indent=2) + "\n")


# --------------------------------------------------------------------------- the packaged asset

def test_template_asset_ships_task_only_autonomy_rules():
    """The packaged rulebook must describe only task ON/OFF authority."""
    text = (cli.PKG_TEMPLATES / "project-preferences.md").read_text()
    assert text.strip()
    assert "Task autonomy is the only approval authority" in text
    assert "exactly two states" in text
    assert "which is `off` until a person turns it on in Project settings" in text
    assert "Only the human project owner may change" in text
    assert "human-only\nworkflow Finish action" in text
    assert "task autonomy never grants merge" in text.lower() or \
        "Never merge merely because task autonomy" in text
    assert "Merge target branch" in text
    assert "POST /api/containers/{cid}/autonomy" not in text
    assert "auto-completes" not in text
    assert "Build-to-PR" not in text


# --------------------------------------------------------------------------- init

def test_init_materializes_prefs_from_template(tmp_path, monkeypatch):
    """`orcha init` writes docs/orcha-project-preferences.md byte-for-byte from the template."""
    _stub_externals(monkeypatch)
    monkeypatch.chdir(tmp_path)

    cli.cmd_init(_init_namespace())

    written = (tmp_path / PREFS_REL).read_text()
    assert written == (cli.PKG_TEMPLATES / "project-preferences.md").read_text()


# --------------------------------------------------------------------------- backfill: up & upgrade

def test_up_backfills_prefs_when_absent(tmp_path, monkeypatch):
    """`orcha up` on a pre-#298 project (no prefs file) backfills it."""
    _stub_externals(monkeypatch)
    _make_existing_project(tmp_path)
    monkeypatch.chdir(tmp_path)
    assert not (tmp_path / PREFS_REL).exists()

    cli.cmd_up(argparse.Namespace(project=None))

    assert (tmp_path / PREFS_REL).exists()


def test_upgrade_backfills_prefs_when_absent(tmp_path, monkeypatch):
    """`orcha upgrade` on a pre-#298 project backfills the prefs file."""
    _stub_externals(monkeypatch)
    _make_existing_project(tmp_path)
    monkeypatch.chdir(tmp_path)

    cli.cmd_upgrade(argparse.Namespace(no_bridge=True))

    assert (tmp_path / PREFS_REL).exists()


# --------------------------------------------------------------------------- idempotence (never clobber)

def test_backfill_is_idempotent_never_clobbers_edits(tmp_path, monkeypatch):
    """The backfill writes only when ABSENT — a project's hand-edited rules survive up/upgrade.
    This is the tooth: drop the `if exists` guard and an operator's edits get overwritten."""
    _stub_externals(monkeypatch)
    _make_existing_project(tmp_path)
    monkeypatch.chdir(tmp_path)
    prefs = tmp_path / PREFS_REL
    prefs.parent.mkdir(parents=True, exist_ok=True)
    prefs.write_text("# edited by the operator — do not clobber\n")

    cli.cmd_upgrade(argparse.Namespace(no_bridge=True))
    cli.cmd_up(argparse.Namespace(project=None))

    assert prefs.read_text() == "# edited by the operator — do not clobber\n"


def test_upgrade_replaces_only_legacy_autonomy_section(tmp_path, monkeypatch):
    _stub_externals(monkeypatch)
    _make_existing_project(tmp_path)
    monkeypatch.chdir(tmp_path)
    prefs = tmp_path / PREFS_REL
    prefs.parent.mkdir(parents=True, exist_ok=True)
    prefs.write_text("""# Orcha project preferences

## How autonomy is decided — read this first

Full may auto-complete and merge through POST /api/containers/{cid}/autonomy.

## Merge target branch

```
release-candidate
```

## House rules

Keep this operator rule exactly.
""")

    cli.cmd_upgrade(argparse.Namespace(no_bridge=True))

    migrated = prefs.read_text()
    assert "Task autonomy is the only approval authority" in migrated
    assert "POST /api/containers/{cid}/autonomy" not in migrated
    assert "release-candidate" in migrated
    assert "Keep this operator rule exactly." in migrated


def test_install_helper_returns_path_only_on_write(tmp_path):
    """`_install_project_preferences` returns the path when it writes, None when it skips."""
    first = cli._install_project_preferences(tmp_path)
    assert first == tmp_path / PREFS_REL and first.exists()
    second = cli._install_project_preferences(tmp_path)
    assert second is None                                  # already present → skip
