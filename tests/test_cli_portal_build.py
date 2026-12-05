"""`orcha update` rebuilds the portal screens on a source install, and only there.

The build step (orcha_cli/cli_portal_build.py) is tested against a fake orcha-cli checkout
and a fake npm: no test here starts Node. What is proven:
  * a packaged, Homebrew or desktop-app install never looks for Node and changes nothing,
  * a source install builds into the git-ignored `static/dist-local`, never `static/dist`,
  * every build gets its own folder and the stamp is switched in one step, so a page that
    is still open keeps its files and an interrupted run loses nothing that was served,
  * packages are installed first when `node_modules` is missing or older than the lock file,
  * Node missing, a failed install or a failed build: a plain warning, the previous bundle
    stays, the update goes on, and no half-written folder is left to serve,
  * a second run with no source change does not build,
  * the portal serves the local build only while it is complete and built on top of the
    bundle shipped in `static/dist`.
"""
import argparse
import hashlib
import json
import pathlib
import re

import pytest
from fastapi import FastAPI
from fastapi.staticfiles import StaticFiles
from fastapi.testclient import TestClient

from orcha_cli import __main__ as cli
from orcha_cli import cli_portal_build as build
from portal_backend import static_pages

SHIPPED_HTML = '<!doctype html><script src="/assets/dist/assets/index-OLD.js"></script>'
LOCK = {
    "lockfileVersion": 3,
    "packages": {
        "": {"name": "orcha-portal-frontend"},
        "node_modules/react": {"version": "18.3.1"},
        "node_modules/@xyflow/react": {"version": "12.12.1"},
        "node_modules/@esbuild/linux-x64": {"version": "0.25.0", "optional": True},
    },
}
INSTALLED_ALL = {"packages": {
    "node_modules/react": {"version": "18.3.1"},
    "node_modules/@xyflow/react": {"version": "12.12.1"},
}}
# Kedar's checkout on 2026-12-04: installed before `@xyflow/react` joined the lock file.
INSTALLED_OLD = {"packages": {"node_modules/react": {"version": "18.3.1"}}}


def _checkout(tmp_path: pathlib.Path, installed=INSTALLED_ALL) -> pathlib.Path:
    """A fake orcha-cli checkout: screen source, a lock file and the shipped bundle."""
    source = tmp_path / "orcha-cli"
    portal = build.portal_dir(source)
    frontend = portal / "frontend"
    (frontend / "src").mkdir(parents=True)
    (source / "pyproject.toml").write_text("[project]\nname='orcha-cli'\n")
    (frontend / "package.json").write_text('{"scripts": {"build": "vite build"}}')
    (frontend / "package-lock.json").write_text(json.dumps(LOCK))
    (frontend / "src" / "main.tsx").write_text("export const tabs = ['summary'];\n")
    if installed is not None:
        (frontend / "node_modules").mkdir()
        (frontend / "node_modules" / ".package-lock.json").write_text(json.dumps(installed))
    (portal / "static" / "dist").mkdir(parents=True)
    (portal / "static" / "dist" / "index.html").write_text(SHIPPED_HTML)
    return source


class FakeNpm:
    """Stands in for subprocess.run: records commands and writes a bundle on `run build`."""

    def __init__(self, build_codes=(0,), ci_code=0, entry="index-NEW.js"):
        self.commands: list[list[str]] = []
        self.envs: list[dict] = []
        self.build_codes = list(build_codes)
        self.ci_code = ci_code
        self.entry = entry

    def __call__(self, command, cwd=None, env=None, timeout=None, **_):
        self.commands.append(list(command[1:]))
        self.envs.append(env or {})
        if command[1:] == ["ci"]:
            modules = pathlib.Path(cwd) / "node_modules"
            modules.mkdir(exist_ok=True)
            (modules / ".package-lock.json").write_text(json.dumps(INSTALLED_ALL))
            return argparse.Namespace(returncode=self.ci_code)
        code = self.build_codes.pop(0) if self.build_codes else 0
        out = pathlib.Path(env[build.OUT_DIR_ENV])
        (out / "assets").mkdir(parents=True)
        (out / "assets" / self.entry).write_text("console.log('half')")
        if code == 0:   # a failed build stops before the shell is written
            (out / "index.html").write_text(
                f'<!doctype html><script src="{env[build.BASE_ENV]}assets/{self.entry}"></script>')
        return argparse.Namespace(returncode=code)


@pytest.fixture
def npm(monkeypatch):
    monkeypatch.delenv(build.SKIP_ENV, raising=False)
    monkeypatch.delenv("ORCHA_SIDECAR", raising=False)
    fake = FakeNpm()
    monkeypatch.setattr(build.subprocess, "run", fake)
    return fake


def _which(name):
    return f"/fake/bin/{name}"


def _no_tools(name):
    raise AssertionError(f"looked for {name}: this install must not need Node")


def _run(source, which=_which, **flags):
    return build.build_for_update(
        argparse.Namespace(no_self=True, no_bridge=False, **flags),
        source_root=lambda: source, which=which)


def _static(source) -> pathlib.Path:
    return build.portal_dir(source) / "static"


def _stamp(source) -> dict:
    return json.loads((_static(source) / "dist-local" / build.STAMP_NAME).read_text())


def _current(source) -> pathlib.Path:
    """The folder of the local build the stamp names."""
    return _static(source) / "dist-local" / _stamp(source)["build"]


def _change_source(source, text: str) -> None:
    (build.portal_dir(source) / "frontend" / "src" / "main.tsx").write_text(text)


def _tree(folder: pathlib.Path) -> dict:
    return {p.relative_to(folder).as_posix(): p.read_bytes()
            for p in sorted(folder.rglob("*")) if p.is_file()}


# --- installs that must behave exactly as before ---------------------------------------

def test_packaged_or_homebrew_install_never_looks_for_node(npm, capsys):
    assert _run(None, which=_no_tools) == "not_applicable"   # no source root = packaged/brew
    assert npm.commands == []
    assert capsys.readouterr() == ("", "")                   # not one new line of output


def test_desktop_app_install_never_builds(npm, tmp_path, monkeypatch, capsys):
    source = _checkout(tmp_path)
    monkeypatch.setenv("ORCHA_SIDECAR", "1")
    before = _tree(_static(source))
    assert _run(source, which=_no_tools) == "not_applicable"
    assert npm.commands == [] and _tree(_static(source)) == before
    assert capsys.readouterr() == ("", "")


def test_source_root_without_screen_source_never_builds(npm, tmp_path, capsys):
    source = tmp_path / "orcha-cli"
    source.mkdir()
    assert _run(source, which=_no_tools) == "not_applicable"
    assert npm.commands == [] and capsys.readouterr() == ("", "")


# --- a source install builds -----------------------------------------------------------

def test_source_install_builds_into_the_ignored_folder(npm, tmp_path, capsys):
    source = _checkout(tmp_path)
    static = _static(source)
    assert _run(source) == "built"

    assert npm.commands == [["run", "build"]]                # packages were current: no install
    stamp = _stamp(source)
    name = stamp["build"]
    assert npm.envs[0][build.BASE_ENV] == f"/assets/dist-local/{name}/"   # its own URL prefix
    local = static / "dist-local"
    assert sorted(p.name for p in local.iterdir()) == [build.STAMP_NAME, name]
    assert f"/assets/dist-local/{name}/assets/index-NEW.js" in (local / name / "index.html").read_text()
    assert stamp["kept"] == []
    assert stamp["source_sha256"] == build.source_hash(build.portal_dir(source) / "frontend")
    assert stamp["base_index_sha256"] == hashlib.sha256(SHIPPED_HTML.encode()).hexdigest()
    assert (static / "dist" / "index.html").read_text() == SHIPPED_HTML   # tracked bundle untouched
    assert sorted(p.name for p in static.iterdir()) == ["dist", "dist-local"]  # no temp folder left
    assert "portal screens rebuilt from source" in capsys.readouterr().out


def test_old_node_modules_with_a_newer_lock_file_installs_first(npm, tmp_path):
    """The fault Kedar hit: packages installed in September, `@xyflow/react` added later."""
    source = _checkout(tmp_path, installed=INSTALLED_OLD)
    assert _run(source) == "built"
    assert npm.commands == [["ci"], ["run", "build"]]


def test_missing_node_modules_installs_first(npm, tmp_path):
    source = _checkout(tmp_path, installed=None)
    assert _run(source) == "built"
    assert npm.commands == [["ci"], ["run", "build"]]


def test_packages_current_reads_versions_and_allows_absent_optional_ones(tmp_path):
    frontend = build.portal_dir(_checkout(tmp_path)) / "frontend"
    assert build.packages_current(frontend) is True          # optional linux package absent: fine
    hidden = frontend / "node_modules" / ".package-lock.json"
    hidden.write_text(json.dumps({"packages": {
        "node_modules/react": {"version": "18.2.0"},
        "node_modules/@xyflow/react": {"version": "12.12.1"}}}))
    assert build.packages_current(frontend) is False         # another version installed
    hidden.write_text("not json")
    assert build.packages_current(frontend) is False


def test_second_update_without_a_source_change_does_not_build(npm, tmp_path, capsys):
    source = _checkout(tmp_path)
    assert _run(source) == "built"
    npm.commands.clear()
    assert _run(source, which=_no_tools) == "current"        # does not even look for Node
    assert npm.commands == []
    assert "no rebuild needed" in capsys.readouterr().out


def test_source_change_rebuilds(npm, tmp_path):
    source = _checkout(tmp_path)
    assert _run(source) == "built"
    first = _current(source)
    _change_source(source, "export const tabs = ['summary', 'findings'];\n")
    npm.entry = "index-NEWER.js"
    assert _run(source) == "built"
    second = _current(source)
    shell = (second / "index.html").read_text()
    assert second != first and "index-NEWER.js" in shell and "index-NEW.js" not in shell
    assert not (second / "assets" / "index-NEW.js").exists()
    # The build before it is kept, unchanged, for pages that are still open.
    assert (first / "assets" / "index-NEW.js").is_file()
    assert _stamp(source)["kept"] == [first.name]


def test_installed_packages_do_not_count_as_source(npm, tmp_path):
    source = _checkout(tmp_path)
    frontend = build.portal_dir(source) / "frontend"
    before = build.source_hash(frontend)
    (frontend / "node_modules" / "left-pad.js").write_text("x")
    assert build.source_hash(frontend) == before


def test_new_shipped_bundle_with_the_same_source_restamps_without_a_build(npm, tmp_path):
    source = _checkout(tmp_path)
    assert _run(source) == "built"
    shipped = _static(source) / "dist" / "index.html"
    shipped.write_text(SHIPPED_HTML.replace("OLD", "PULLED"))
    npm.commands.clear()
    before = _stamp(source)
    assert _run(source, which=_no_tools) == "current"
    stamp = _stamp(source)
    assert stamp["base_index_sha256"] == hashlib.sha256(shipped.read_bytes()).hexdigest()
    assert stamp == {**before, "base_index_sha256": stamp["base_index_sha256"]}   # same build
    assert npm.commands == []


@pytest.mark.parametrize("flags, env", [({"no_build": True}, None), ({}, "1")])
def test_no_build_flag_or_variable_skips(npm, tmp_path, monkeypatch, capsys, flags, env):
    source = _checkout(tmp_path)
    if env:
        monkeypatch.setenv(build.SKIP_ENV, env)
    assert _run(source, which=_no_tools, **flags) == "skipped"
    assert npm.commands == [] and not (_static(source) / "dist-local").exists()
    assert "skipping the portal screens build" in capsys.readouterr().out


# --- failures keep the previous bundle and never stop the update -------------------------

def _built_once(npm, tmp_path):
    """A checkout with a working local build, then a source change that needs a rebuild."""
    source = _checkout(tmp_path)
    assert _run(source) == "built"
    _change_source(source, "changed\n")
    npm.commands.clear()
    return source, _tree(_static(source))


def test_node_missing_warns_and_keeps_the_previous_bundle(npm, tmp_path, capsys):
    source, before = _built_once(npm, tmp_path)
    capsys.readouterr()
    assert _run(source, which=lambda name: None) == "failed"
    assert npm.commands == [] and _tree(_static(source)) == before
    err = capsys.readouterr().err
    assert "the portal screens were NOT rebuilt" in err
    assert "Node.js and npm are not installed" in err
    assert "keeps showing the screens it had before" in err and "orcha update" in err


def test_node_missing_on_a_first_build_leaves_the_shipped_bundle_alone(npm, tmp_path):
    source = _checkout(tmp_path)
    before = _tree(_static(source))
    assert _run(source, which=lambda name: None) == "failed"
    assert _tree(_static(source)) == before                  # no dist-local folder at all


def test_failed_build_keeps_the_previous_bundle_and_leaves_no_half_build(npm, tmp_path, capsys):
    source, before = _built_once(npm, tmp_path)
    npm.build_codes = [1, 1]                                 # fails, and fails again after npm ci
    npm.entry = "index-BROKEN.js"
    capsys.readouterr()
    assert _run(source) == "failed"
    assert npm.commands == [["run", "build"], ["ci"], ["run", "build"]]
    assert _tree(_static(source)) == before                  # previous build intact, temp folder gone
    err = capsys.readouterr().err
    assert "the build failed" in err and "keeps showing the screens it had before" in err


def test_failed_build_is_retried_once_after_a_package_install(npm, tmp_path):
    source = _checkout(tmp_path)
    npm.build_codes = [1, 0]
    assert _run(source) == "built"
    assert npm.commands == [["run", "build"], ["ci"], ["run", "build"]]


def test_failed_package_install_keeps_the_previous_bundle(npm, tmp_path, capsys):
    source, before = _built_once(npm, tmp_path)
    hidden = build.portal_dir(source) / "frontend" / "node_modules" / ".package-lock.json"
    hidden.write_text(json.dumps(INSTALLED_OLD))
    before = _tree(_static(source))
    npm.ci_code = 1
    capsys.readouterr()
    assert _run(source) == "failed"
    assert npm.commands == [["ci"]] and _tree(_static(source)) == before
    assert "installing the screen packages failed" in capsys.readouterr().err


def test_npm_that_cannot_start_is_a_warning_not_a_crash(tmp_path, monkeypatch, capsys):
    monkeypatch.delenv(build.SKIP_ENV, raising=False)
    source = _checkout(tmp_path)

    def boom(*a, **k):
        raise OSError("npm: bad interpreter")

    monkeypatch.setattr(build.subprocess, "run", boom)
    assert _run(source) == "failed"
    assert "the portal screens were NOT rebuilt" in capsys.readouterr().err
    assert sorted(p.name for p in _static(source).iterdir()) == ["dist"]


def test_half_built_folder_from_an_interrupted_run_is_removed(npm, tmp_path):
    source = _checkout(tmp_path)
    (_static(source) / "dist-local.tmp-999").mkdir()
    assert _run(source) == "built"
    assert sorted(p.name for p in _static(source).iterdir()) == ["dist", "dist-local"]


# --- pages that are open, and runs that stop half way --------------------------------------

@pytest.fixture
def portal(npm, tmp_path, monkeypatch):
    """A checkout with one local build and a small portal that serves its static folder."""
    source = _checkout(tmp_path)
    npm.entry = "index-ONE.js"
    assert _run(source) == "built"
    static = _static(source)
    monkeypatch.setattr(static_pages, "STATIC_DIR", static)
    monkeypatch.setattr(static_pages, "_HTML_CACHE", {})
    monkeypatch.setattr(static_pages, "_LOCAL_BUILD_CACHE", {})
    app = FastAPI()
    app.mount("/assets", StaticFiles(directory=str(static)), name="assets")
    app.get("/")(lambda: static_pages.serve_page(static_pages.SHELL_PAGE))
    return source, TestClient(app)


def _entry(client) -> str:
    """The script the served shell points the browser at."""
    return re.search(r'src="([^"]+)"', client.get("/").text).group(1)


def _rebuild(npm, source, entry: str) -> None:
    _change_source(source, f"// {entry}\n")
    npm.entry = entry
    assert _run(source) == "built"


def test_page_opened_before_a_rebuild_can_still_load_its_files(npm, portal):
    source, client = portal
    old_entry = _entry(client)                               # a browser gets the old shell
    assert "index-ONE.js" in old_entry and client.get(old_entry).status_code == 200

    _rebuild(npm, source, "index-TWO.js")

    assert client.get(old_entry).status_code == 200          # ... and loads its script afterwards
    new_entry = _entry(client)                               # a new page gets the new build
    assert "index-TWO.js" in new_entry and new_entry != old_entry
    assert client.get(new_entry).status_code == 200


def test_shell_is_served_at_every_step_of_a_publish(npm, portal, monkeypatch):
    """No request can land between two steps and find no build: each step keeps one served."""
    source, client = portal
    seen = []
    steps = {"rename": pathlib.Path.rename, "replace": build.os.replace, "rmtree": build.shutil.rmtree}

    def probe(step):
        def wrapped(*args, **kwargs):
            before = client.get("/")
            result = steps[step](*args, **kwargs)
            after = client.get("/")
            for response in (before, after):
                seen.append((step, response.status_code, client.get(_entry(client)).status_code))
            return result
        return wrapped

    monkeypatch.setattr(pathlib.Path, "rename", probe("rename"))
    monkeypatch.setattr(build.os, "replace", probe("replace"))
    monkeypatch.setattr(build.shutil, "rmtree", probe("rmtree"))
    _rebuild(npm, source, "index-TWO.js")
    assert {step for step, _, _ in seen} == {"rename", "replace", "rmtree"}
    assert {(shell, script) for _, shell, script in seen} == {(200, 200)}


def test_only_the_newest_builds_are_kept(npm, portal):
    source, client = portal
    entries = [_entry(client)]
    for number in ("TWO", "THREE", "FOUR"):
        _rebuild(npm, source, f"index-{number}.js")
        entries.append(_entry(client))
    local = _static(source) / "dist-local"
    folders = sorted(p.name for p in local.iterdir() if p.is_dir())
    stamp = _stamp(source)
    assert len(folders) == 1 + build.KEPT_BUILDS == 3
    assert folders == sorted([stamp["build"], *stamp["kept"]])
    assert [client.get(e).status_code for e in entries] == [404, 200, 200, 200]   # oldest is gone


def test_interrupted_publish_then_a_failed_install_keeps_the_previous_build(npm, portal, capsys):
    """A run that stopped after its build folder was in place, before the stamp switch."""
    source, client = portal
    old_entry = _entry(client)
    static = _static(source)
    orphan = static / "dist-local" / "deadbeef-00000000"     # finished, but no stamp names it
    (orphan / "assets").mkdir(parents=True)
    (orphan / "index.html").write_text("<script src='/assets/dist-local/deadbeef-00000000/assets/x.js'>")
    (static / "dist-local.tmp-999" / "assets").mkdir(parents=True)   # and a half-built one
    stamp_before = _stamp(source)

    _change_source(source, "changed after the interruption\n")
    hidden = build.portal_dir(source) / "frontend" / "node_modules" / ".package-lock.json"
    hidden.write_text(json.dumps(INSTALLED_OLD))
    npm.ci_code = 1
    capsys.readouterr()
    assert _run(source) == "failed"

    assert "keeps showing the screens it had before" in capsys.readouterr().err
    assert _stamp(source) == stamp_before
    assert _entry(client) == old_entry and client.get(old_entry).status_code == 200   # still served

    npm.ci_code = 0                                          # the next good run tidies up
    npm.entry = "index-TWO.js"
    assert _run(source) == "built"
    assert not orphan.exists() and not (static / "dist-local.tmp-999").exists()
    assert client.get(old_entry).status_code == 200          # the build before it is kept


def test_failed_stamp_switch_keeps_the_previous_build_and_leaves_no_folder(npm, portal, monkeypatch, capsys):
    source, client = portal
    old_entry = _entry(client)
    before = _tree(_static(source))
    _change_source(source, "changed\n")

    def full_disk(*a, **k):
        raise OSError("No space left on device")

    monkeypatch.setattr(build, "write_stamp", full_disk)
    capsys.readouterr()
    assert _run(source) == "failed"
    assert "the portal screens were NOT rebuilt" in capsys.readouterr().err
    assert _tree(_static(source)) == before
    assert _entry(client) == old_entry and client.get(old_entry).status_code == 200


def test_stamp_that_names_a_missing_or_unsafe_build_is_ignored(npm, portal):
    source, client = portal
    local = _static(source) / "dist-local"
    good = _stamp(source)
    for name in ("../dist", "gone-00000000", "", 7):
        build.write_stamp(local, {**good, "build": name})
        assert build.read_stamp(local) is None
        assert "index-OLD.js" in client.get("/").text        # the shipped bundle is served
    build.write_stamp(local, good)
    assert "index-ONE.js" in client.get("/").text


# --- the update command -------------------------------------------------------------------

def _project(tmp_path: pathlib.Path) -> pathlib.Path:
    project = tmp_path / "project"
    (project / ".orcha").mkdir(parents=True)
    (project / ".orcha" / "docker-compose.yml").write_text("services: {}\n")
    (project / ".claude").mkdir()
    (project / ".claude" / "orcha.json").write_text(json.dumps({"project_name": "demo"}))
    return project


@pytest.fixture
def update(tmp_path, monkeypatch):
    """Run `cmd_update --no-self` in a project with every restart stubbed; record the order."""
    order: list[str] = []
    monkeypatch.chdir(_project(tmp_path))
    monkeypatch.setattr(cli, "cmd_upgrade", lambda *a, **k: order.append("upgrade"))
    monkeypatch.setattr(cli, "ensure_daemon", lambda *a, **k: order.append("daemon"))
    import orcha_cli.terminal_bridge as bridge
    monkeypatch.setattr(bridge, "ensure_bridge", lambda *a, **k: order.append("bridge"))
    return order


def test_update_builds_the_screens_before_the_project_upgrade(npm, update, tmp_path, monkeypatch):
    source = _checkout(tmp_path)
    monkeypatch.setattr(cli, "_cli_source_root", lambda: source)
    real = npm.__call__
    monkeypatch.setattr(build.subprocess, "run",
                        lambda *a, **k: (update.append("build"), real(*a, **k))[1])
    cli.cmd_update(argparse.Namespace(no_self=True, no_bridge=False, no_build=False))
    assert update == ["build", "upgrade", "daemon", "bridge"]
    assert (_current(source) / "index.html").is_file()


def test_update_finishes_when_node_is_missing(npm, update, tmp_path, monkeypatch, capsys):
    source = _checkout(tmp_path)
    monkeypatch.setattr(cli, "_cli_source_root", lambda: source)
    monkeypatch.setattr(build.shutil, "which", lambda name: None)
    monkeypatch.setattr(cli, "_build_portal",
                        lambda args, **k: build.build_for_update(args, which=lambda n: None, **k))
    cli.cmd_update(argparse.Namespace(no_self=True, no_bridge=False, no_build=False))
    assert update == ["upgrade", "daemon", "bridge"]         # the update still ran to the end
    out, err = capsys.readouterr()
    assert "the portal screens were NOT rebuilt" in err and "update complete" in out


def test_update_on_a_packaged_install_is_unchanged(npm, update, monkeypatch, capsys):
    monkeypatch.setattr(cli, "_cli_source_root", lambda: None)
    monkeypatch.setattr(build.shutil, "which", _no_tools)
    cli.cmd_update(argparse.Namespace(no_self=True, no_bridge=False))   # old namespace: no no_build
    assert update == ["upgrade", "daemon", "bridge"] and npm.commands == []
    out, err = capsys.readouterr()
    assert "screens" not in out and "screens" not in err


def test_rerun_after_a_cli_reinstall_forwards_no_build(update, tmp_path, monkeypatch):
    source = _checkout(tmp_path)
    monkeypatch.setattr(cli, "_cli_source_root", lambda: source)
    monkeypatch.setattr(cli, "_reinstall_cli", lambda root: True)
    seen = {}

    class _Done(Exception):
        pass

    def fake_run(command, *a, **k):
        seen["command"] = command
        raise _Done

    monkeypatch.setattr(cli.subprocess, "run", fake_run)
    with pytest.raises(_Done):
        cli.cmd_update(argparse.Namespace(no_self=False, no_bridge=False, no_build=True))
    assert seen["command"][1:] == ["update", "--no-self", "--no-build"]
    assert update == []                                      # nothing ran before the re-run


def test_update_parser_accepts_no_build():
    args = cli.build_parser().parse_args(["update", "--no-build"])
    assert args.no_build is True
    assert cli.build_parser().parse_args(["update"]).no_build is False


# --- what the portal serves ---------------------------------------------------------------

@pytest.fixture
def served(tmp_path, monkeypatch):
    """A portal static folder with the shipped bundle; returns (static dir, shell body)."""
    (tmp_path / "dist").mkdir()
    (tmp_path / "dist" / "index.html").write_text(SHIPPED_HTML)
    monkeypatch.setattr(static_pages, "STATIC_DIR", tmp_path)
    monkeypatch.setattr(static_pages, "_HTML_CACHE", {})
    monkeypatch.setattr(static_pages, "_LOCAL_BUILD_CACHE", {})
    return tmp_path, lambda: static_pages.serve_page("dist/index.html").body.decode()


def _local_build(static: pathlib.Path, *, stamp=True, base=None, entry="index-NEW.js", name="b1"):
    local = static / "dist-local"
    (local / name).mkdir(parents=True, exist_ok=True)
    (local / name / "index.html").write_text(
        f'<script src="/assets/dist-local/{name}/assets/{entry}"></script>')
    if stamp:
        base = base or hashlib.sha256((static / "dist" / "index.html").read_bytes()).hexdigest()
        build.write_stamp(local, {"build": name, "kept": [], "source_sha256": "source-hash",
                                  "base_index_sha256": base, "built_at": "2026-12-05T00:00:00+00:00"})
    return local


def test_portal_serves_the_shipped_bundle_when_there_is_no_local_build(served):
    _, shell = served
    assert "index-OLD.js" in shell()


def test_portal_serves_a_complete_local_build(served):
    static, shell = served
    assert "index-OLD.js" in shell()
    _local_build(static)
    assert "/assets/dist-local/b1/assets/index-NEW.js" in shell()   # picked up with no restart


def test_portal_ignores_a_local_build_without_its_stamp(served):
    static, shell = served
    _local_build(static, stamp=False)                        # half-written: stamp comes last
    assert "index-OLD.js" in shell()


def test_portal_ignores_a_local_build_with_a_damaged_stamp(served):
    static, shell = served
    local = _local_build(static)
    (local / build.STAMP_NAME).write_text("{not json")
    assert "index-OLD.js" in shell()


def test_newer_shipped_bundle_wins_until_the_next_update(served):
    static, shell = served
    _local_build(static)
    assert "index-NEW.js" in shell()
    (static / "dist" / "index.html").write_text(SHIPPED_HTML.replace("OLD", "PULLED-LATER"))
    assert "index-PULLED-LATER.js" in shell()                # a pull brought another bundle
    _local_build(static, entry="index-REBUILT.js", name="b2")   # `orcha update` builds again
    assert "index-REBUILT.js" in shell()


def test_portal_goes_back_to_the_shipped_bundle_when_the_local_build_is_removed(served):
    static, shell = served
    local = _local_build(static)
    assert "index-NEW.js" in shell()
    (local / "b1" / "index.html").unlink()
    assert "index-OLD.js" in shell()


def test_built_stamp_is_the_one_the_portal_accepts(npm, served, tmp_path, monkeypatch):
    """End to end: what the update step writes is what the portal then serves."""
    source = _checkout(tmp_path / "checkout")
    assert _run(source) == "built"
    monkeypatch.setattr(static_pages, "STATIC_DIR", _static(source))
    body = static_pages.serve_page("dist/index.html").body.decode()
    assert f"/assets/dist-local/{_stamp(source)['build']}/assets/index-NEW.js" in body


@pytest.mark.asyncio
async def test_local_bundle_files_are_served_and_stay_cacheable(client):
    """The /assets mount covers the whole static folder, so dist-local needs no new route."""
    local = static_pages.STATIC_DIR / "dist-local" / "b1" / "assets"
    if (static_pages.STATIC_DIR / "dist-local").exists():
        pytest.skip("this checkout has a real local build")
    try:
        local.mkdir(parents=True)
        (local / "probe-test.css").write_text("body{}")
        response = await client.get("/assets/dist-local/b1/assets/probe-test.css")
        assert response.status_code == 200 and response.text == "body{}"
        assert response.headers.get("cache-control") != "no-cache"   # hashed: default policy
    finally:
        import shutil
        shutil.rmtree(static_pages.STATIC_DIR / "dist-local", ignore_errors=True)
