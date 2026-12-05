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
  * two updates of one checkout at the same time take turns (two real processes): the
    second waits, builds nothing twice, and no build that was served is removed,
  * the portal serves the local build only while it is complete and built on top of the
    bundle shipped in `static/dist`.
"""
import argparse
import fcntl
import hashlib
import json
import os
import pathlib
import re
import subprocess
import sys
import time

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
    """Stands in for one guarded npm command (``build._guarded``): records the command and
    writes a bundle on `run build`. The tests at "a command that outlives its update" run
    the real guard with a real separate process instead."""

    def __init__(self, build_codes=(0,), ci_code=0, entry="index-NEW.js"):
        self.commands: list[list[str]] = []
        self.envs: list[dict] = []
        self.build_codes = list(build_codes)
        self.ci_code = ci_code
        self.entry = entry

    def __call__(self, command, cwd, env, lock):
        self.commands.append(list(command[1:]))
        self.envs.append(env or {})
        if command[1:] == ["ci"]:
            modules = pathlib.Path(cwd) / "node_modules"
            modules.mkdir(exist_ok=True)
            (modules / ".package-lock.json").write_text(json.dumps(INSTALLED_ALL))
            return self.ci_code
        code = self.build_codes.pop(0) if self.build_codes else 0
        out = pathlib.Path(env[build.OUT_DIR_ENV])
        (out / "assets").mkdir(parents=True)
        (out / "assets" / self.entry).write_text("console.log('half')")
        if code == 0:   # a failed build stops before the shell is written
            (out / "index.html").write_text(
                f'<!doctype html><script src="{env[build.BASE_ENV]}assets/{self.entry}"></script>')
        return code


@pytest.fixture
def npm(monkeypatch):
    monkeypatch.delenv(build.SKIP_ENV, raising=False)
    monkeypatch.delenv("ORCHA_SIDECAR", raising=False)
    fake = FakeNpm()
    monkeypatch.setattr(build, "_guarded", fake)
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
    assert sorted(p.name for p in local.iterdir()) == [build.STAMP_NAME, build.LOCK_NAME, name]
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
    # Nothing new but the empty lock file: no build folder, no stamp.
    assert _tree(_static(source)) == {**before, f"dist-local/{build.LOCK_NAME}": b""}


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

    monkeypatch.setattr(build, "_guarded", boom)
    assert _run(source) == "failed"
    assert "the portal screens were NOT rebuilt" in capsys.readouterr().err
    assert sorted(p.name for p in _static(source).iterdir()) == ["dist", "dist-local"]
    assert [p.name for p in (_static(source) / "dist-local").iterdir()] == [build.LOCK_NAME]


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
    assert (local / build.LOCK_NAME).is_file()               # the lock file is never removed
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


# --- two updates of one checkout at the same time ------------------------------------------

# A second process that runs the real build step. Only npm is a stand-in, as everywhere
# in this file: its "build" writes half a bundle, says it has started, and finishes the
# bundle when the test tells it to.
_UPDATE_PROCESS = r"""
import argparse, pathlib, sys, time
from orcha_cli import cli_portal_build as build

source, entry, marks = pathlib.Path(sys.argv[1]), sys.argv[2], pathlib.Path(sys.argv[3])

def npm(command, cwd, env, lock):
    if command[1:] == ["run", "build"]:
        out = pathlib.Path(env[build.OUT_DIR_ENV])
        (out / "assets").mkdir(parents=True)
        (out / "assets" / entry).write_text("console.log(1)")
        (marks / f"{entry}.building").write_text("")
        give_up = time.monotonic() + 60
        while not (marks / f"{entry}.go").exists() and time.monotonic() < give_up:
            time.sleep(0.01)
        (out / "index.html").write_text(
            f'<!doctype html><script src="{env[build.BASE_ENV]}assets/{entry}"></script>')
    return 0

build._guarded = npm
result = build.build_for_update(
    argparse.Namespace(no_build=False), source_root=lambda: source,
    which=lambda name: f"/fake/bin/{name}")
(marks / f"{entry}.result").write_text(result)
"""


@pytest.fixture
def updates(portal, tmp_path):
    """Start the build step of `orcha update` in separate processes, on the portal's checkout."""
    source, _ = portal
    marks = tmp_path / "marks"
    marks.mkdir()
    env = {k: v for k, v in os.environ.items() if k not in (build.SKIP_ENV, "ORCHA_SIDECAR")}
    env["PYTHONPATH"] = os.pathsep.join(entry for entry in sys.path if entry)
    started = []

    def start(entry: str) -> subprocess.Popen:
        log = (marks / f"{entry}.log").open("w")
        process = subprocess.Popen(
            [sys.executable, "-c", _UPDATE_PROCESS, str(source), entry, str(marks)],
            env=env, stdout=log, stderr=subprocess.STDOUT)
        started.append((process, log))
        return process

    yield start, marks
    for process, log in started:
        if process.poll() is None:
            process.kill()
        process.wait(10)
        log.close()


def _until(check, what: str, seconds: float = 30) -> None:
    give_up = time.monotonic() + seconds
    while not check():
        if time.monotonic() > give_up:
            pytest.fail(f"timed out waiting for {what}")
        time.sleep(0.01)


def _build_of(entry: str) -> str:
    """The build folder in a script address like /assets/dist-local/<build>/assets/x.js."""
    return entry.split("/")[3]


def _waits(marks: pathlib.Path, entry: str):
    return lambda: "waiting for it to finish" in (marks / f"{entry}.log").read_text()


def test_second_update_waits_for_the_first_and_builds_nothing_twice(portal, updates):
    """Two projects that run from one checkout are updated at the same moment."""
    source, client = portal
    start, marks = updates
    one = _entry(client)
    _change_source(source, "// both updates see this source\n")

    first = start("index-A.js")
    _until((marks / "index-A.js.building").exists, "the first update to start its build")
    second = start("index-B.js")
    _until(_waits(marks, "index-B.js"), "the second update to wait for the first")
    assert not (marks / "index-B.js.building").exists()      # no build of its own meanwhile
    assert _entry(client) == one                             # the screens in use are untouched

    (marks / "index-A.js.go").write_text("")
    assert first.wait(30) == 0 and second.wait(30) == 0
    assert (marks / "index-A.js.result").read_text() == "built"
    assert (marks / "index-B.js.result").read_text() == "current"
    assert not (marks / "index-B.js.building").exists()      # it found the first one's build
    new = _entry(client)
    stamp = _stamp(source)
    assert "index-A.js" in new and stamp["build"] == _build_of(new)
    assert stamp["kept"] == [_build_of(one)]
    assert [client.get(entry).status_code for entry in (one, new)] == [200, 200]
    assert sorted(p.name for p in _static(source).iterdir()) == ["dist", "dist-local"]


def test_overlapping_updates_keep_every_build_that_was_served(portal, updates):
    """The source changes while one update builds, and a second update starts."""
    source, client = portal
    start, marks = updates
    one = _entry(client)
    _change_source(source, "// first change\n")
    first = start("index-A.js")
    _until((marks / "index-A.js.building").exists, "the first update to start its build")
    _change_source(source, "// second change, made while the first update builds\n")
    second = start("index-B.js")
    _until(_waits(marks, "index-B.js"), "the second update to wait for the first")
    assert not (marks / "index-B.js.building").exists()      # the first one's temp folder is safe

    (marks / "index-A.js.go").write_text("")
    _until((marks / "index-B.js.building").exists, "the second update to get its turn")
    assert first.wait(30) == 0
    a = _entry(client)                                       # a page opened now gets the first build
    assert "index-A.js" in a and client.get(a).status_code == 200

    (marks / "index-B.js.go").write_text("")
    assert second.wait(30) == 0
    assert (marks / "index-A.js.result").read_text() == "built"
    assert (marks / "index-B.js.result").read_text() == "built"
    b = _entry(client)
    stamp = _stamp(source)
    assert "index-B.js" in b and stamp["build"] == _build_of(b)
    assert stamp["kept"] == [_build_of(a), _build_of(one)]   # the first build is in the history
    assert [client.get(entry).status_code for entry in (one, a, b)] == [200, 200, 200]
    assert sorted(p.name for p in _static(source).iterdir()) == ["dist", "dist-local"]


def test_update_that_was_killed_does_not_block_the_next_one(npm, portal, updates):
    source, client = portal
    start, marks = updates
    one = _entry(client)
    _change_source(source, "// changed\n")
    first = start("index-A.js")
    _until((marks / "index-A.js.building").exists, "the first update to start its build")
    first.kill()                                             # it held the lock, with half a build
    first.wait(10)
    assert list(_static(source).glob("dist-local.tmp-*"))

    npm.entry = "index-TWO.js"
    assert _run(source) == "built"                           # no wait: the lock went with the process
    assert "index-TWO.js" in _entry(client) and client.get(one).status_code == 200
    assert sorted(p.name for p in _static(source).iterdir()) == ["dist", "dist-local"]


def test_update_stops_waiting_for_one_that_never_finishes(npm, tmp_path, monkeypatch, capsys):
    source, before = _built_once(npm, tmp_path)
    monkeypatch.setattr(build, "LOCK_WAIT_SECONDS", 0.3)
    other = os.open(_static(source) / "dist-local" / build.LOCK_NAME, os.O_RDWR)
    fcntl.flock(other, fcntl.LOCK_EX)                        # another update holds the lock
    try:
        capsys.readouterr()
        assert _run(source) == "failed"
    finally:
        os.close(other)
    said = capsys.readouterr()
    assert "waiting for it to finish" in said.out
    assert "another `orcha update` is still building" in said.err
    assert "keeps showing the screens it had before" in said.err and "orcha update" in said.err
    assert npm.commands == [] and _tree(_static(source)) == before
    assert _run(source) == "built"                           # the lock is free again


def _ready(static: pathlib.Path, name: str, entry: str) -> pathlib.Path:
    """A finished build that waits to be put in place."""
    folder = static / f"dist-local.tmp-{name}"
    (folder / "assets").mkdir(parents=True)
    (folder / "assets" / entry).write_text("console.log(1)")
    (folder / "index.html").write_text(
        f'<!doctype html><script src="{build.asset_base(name)}assets/{entry}"></script>')
    return folder


def test_old_builds_are_removed_by_what_the_stamp_says_at_that_moment(npm, portal, monkeypatch):
    """The stamp is switched again between one switch and its clean-up (no lock in the way).

    The clean-up must read the stamp on disk: with a list made before the other switch
    it would remove the build that is now in use.
    """
    source, client = portal
    one = _entry(client)
    static = _static(source)
    local = static / "dist-local"
    base = _stamp(source)["base_index_sha256"]
    a_ready = _ready(static, "aaaaaaaa-1", "index-A.js")
    b_ready = _ready(static, "bbbbbbbb-2", "index-B.js")
    prune = build._prune

    def another_switch_comes_first(folder):
        monkeypatch.setattr(build, "_prune", prune)
        build._publish(b_ready, local, {"build": "bbbbbbbb-2", "base_index_sha256": base})
        prune(folder)

    monkeypatch.setattr(build, "_prune", another_switch_comes_first)
    build._publish(a_ready, local, {"build": "aaaaaaaa-1", "base_index_sha256": base})

    stamp = _stamp(source)
    assert stamp["build"] == "bbbbbbbb-2" and stamp["kept"] == ["aaaaaaaa-1", _build_of(one)]
    b = _entry(client)
    assert "index-B.js" in b
    a = f"{build.asset_base('aaaaaaaa-1')}assets/index-A.js"
    assert [client.get(entry).status_code for entry in (one, a, b)] == [200, 200, 200]


# --- a command that outlives its update ---------------------------------------------------

# A real `npm` stand-in: a separate program, started by the real guard. `ci` starts a helper
# of its own (as npm starts install scripts), then waits for a file that never comes unless
# the test writes it. `run build` writes the bundle. It records which earlier processes
# were still alive when it started.
_REAL_NPM = r"""#!{python}
import json, os, pathlib, signal, subprocess, sys, time

marks, tag = pathlib.Path(os.environ["FAKE_NPM_MARKS"]), os.environ["FAKE_NPM_TAG"]

def alive(pid):
    try:
        os.kill(pid, 0)
    except OSError:
        return False
    return True

if sys.argv[1:] == ["helper"]:
    if os.environ.get("FAKE_NPM_DEAF") == "1":
        signal.signal(signal.SIGTERM, signal.SIG_IGN)      # only a forced stop ends it
    (marks / f"{{tag}}.helper.pid").write_text(str(os.getpid()))
    while True:
        time.sleep(0.05)

earlier = [int(f.read_text()) for f in marks.glob("*.pid") if not f.name.startswith(tag + ".")]
if sys.argv[1:] == ["ci"]:
    (marks / f"{{tag}}.ci.saw").write_text(json.dumps([pid for pid in earlier if alive(pid)]))
    if os.environ.get("FAKE_NPM_HANG") == "1":
        helper = subprocess.Popen([sys.executable, __file__, "helper"])
        (marks / f"{{tag}}.npm.pid").write_text(str(os.getpid()))
        while not (marks / f"{{tag}}.go").exists():
            time.sleep(0.02)
    modules = pathlib.Path("node_modules")
    modules.mkdir(exist_ok=True)
    (modules / ".package-lock.json").write_text(os.environ["FAKE_NPM_INSTALLED"])
    (marks / f"{{tag}}.ci.done").write_text("")
    sys.exit(int(os.environ.get("FAKE_NPM_CI_CODE", "0")))
if sys.argv[1:] == ["run", "build"]:
    out = pathlib.Path(os.environ["{out_env}"])
    (out / "assets").mkdir(parents=True)
    (out / "assets" / f"index-{{tag}}.js").write_text("console.log(1)")
    (out / "index.html").write_text(
        f'<!doctype html><script src="{{os.environ["{base_env}"]}}assets/index-{{tag}}.js"></script>')
    sys.exit(0)
sys.exit(2)
"""

# The real build step in a second process, with the real guard and the stand-in above.
_REAL_UPDATE_PROCESS = r"""
import argparse, pathlib, sys
from orcha_cli import cli_portal_build as build

source, bin_dir, result = pathlib.Path(sys.argv[1]), sys.argv[2], pathlib.Path(sys.argv[3])
outcome = build.build_for_update(
    argparse.Namespace(no_build=False), source_root=lambda: source,
    which=lambda name: f"{bin_dir}/{name}")
result.write_text(outcome)
"""


def _alive(pid: int) -> bool:
    try:
        os.kill(pid, 0)
    except OSError:
        return False
    return True


@pytest.fixture
def real_npm(tmp_path, monkeypatch):
    """A checkout that needs `npm ci`, a real `npm` stand-in on disk, and its marks folder."""
    monkeypatch.delenv(build.SKIP_ENV, raising=False)
    monkeypatch.delenv("ORCHA_SIDECAR", raising=False)
    source = _checkout(tmp_path, installed=None)
    marks, bin_dir = tmp_path / "marks", tmp_path / "bin"
    marks.mkdir()
    bin_dir.mkdir()
    program = bin_dir / "npm"
    program.write_text(_REAL_NPM.format(
        python=sys.executable, out_env=build.OUT_DIR_ENV, base_env=build.BASE_ENV))
    program.chmod(0o755)
    monkeypatch.setenv("FAKE_NPM_MARKS", str(marks))
    monkeypatch.setenv("FAKE_NPM_TAG", "ONE")
    monkeypatch.setenv("FAKE_NPM_INSTALLED", json.dumps(INSTALLED_ALL))
    started: list[int] = []
    yield source, marks, (lambda name: str(bin_dir / name)), started
    for mark in marks.glob("*.pid"):
        started.append(int(mark.read_text()))
    for pid in started:                                      # never leave a process behind
        try:
            os.kill(pid, 9)
        except OSError:
            pass


def test_real_guard_runs_npm_and_reports_how_it_ended(real_npm, monkeypatch, capsys):
    source, marks, which, _ = real_npm
    assert _run(source, which=which) == "built"              # real guard, real second program
    assert (marks / "ONE.ci.done").exists()
    assert "index-ONE.js" in (_current(source) / "index.html").read_text()

    _change_source(source, "// changed\n")
    (build.portal_dir(source) / "frontend" / "node_modules" / ".package-lock.json").unlink()
    monkeypatch.setenv("FAKE_NPM_CI_CODE", "3")
    assert _run(source, which=which) == "failed"             # the command's own exit code counts
    assert "`npm ci`" in capsys.readouterr().err
    assert "index-ONE.js" in (_current(source) / "index.html").read_text()


def test_npm_that_is_not_there_is_a_warning_through_the_real_guard(real_npm, capsys):
    source, _, _, _ = real_npm
    assert _run(source, which=lambda name: f"/nowhere/bin/{name}") == "failed"
    assert "the portal screens were NOT rebuilt" in capsys.readouterr().err


def test_killed_update_takes_npm_and_its_helpers_with_it_before_the_next_one_starts(
        real_npm, tmp_path, monkeypatch):
    """Kill only the update process while `npm ci` runs: the retry must never work in the
    checkout next to what the killed update left running (round 3 review)."""
    source, marks, which, started = real_npm
    env = {**os.environ, "PYTHONPATH": os.pathsep.join(e for e in sys.path if e),
           "FAKE_NPM_HANG": "1", "FAKE_NPM_DEAF": "1"}
    log = (marks / "first.log").open("w")
    first = subprocess.Popen(
        [sys.executable, "-c", _REAL_UPDATE_PROCESS, str(source), str(tmp_path / "bin"),
         str(marks / "first.result")], env=env, stdout=log, stderr=subprocess.STDOUT)
    try:
        _until(lambda: (marks / "ONE.npm.pid").exists() and (marks / "ONE.helper.pid").exists(),
               "npm ci and its helper to run")
        left = [int((marks / f"ONE.{who}.pid").read_text()) for who in ("npm", "helper")]
        started.extend(left)
        assert all(_alive(pid) for pid in left)
        first.kill()                                         # the update only, as `kill -9` does
        first.wait(10)
    finally:
        if first.poll() is None:
            first.kill()
        log.close()

    monkeypatch.setenv("FAKE_NPM_TAG", "TWO")
    assert _run(source, which=which) == "built"              # the retry, started at once
    assert json.loads((marks / "TWO.ci.saw").read_text()) == []   # nothing was left by then
    assert not any(_alive(pid) for pid in left)
    assert not (marks / "ONE.ci.done").exists()              # the first npm never went on
    assert not (marks / "first.result").exists()
    assert "index-TWO.js" in (_current(source) / "index.html").read_text()


def test_time_limit_stops_npm_and_its_helpers_before_the_lock_is_free(
        real_npm, monkeypatch, capsys):
    source, marks, which, started = real_npm
    monkeypatch.setenv("FAKE_NPM_HANG", "1")
    monkeypatch.setattr(build, "STEP_TIMEOUT_SECONDS", 1.5)
    assert _run(source, which=which) == "failed"
    left = [int((marks / f"ONE.{who}.pid").read_text()) for who in ("npm", "helper")]
    started.extend(left)
    assert not any(_alive(pid) for pid in left)              # gone when the step returns
    assert "did not finish" in capsys.readouterr().err
    assert not (marks / "ONE.ci.done").exists()

    monkeypatch.delenv("FAKE_NPM_HANG")
    monkeypatch.setenv("FAKE_NPM_TAG", "TWO")
    assert _run(source, which=which) == "built"              # and the next update just works
    assert json.loads((marks / "TWO.ci.saw").read_text()) == []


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
    monkeypatch.setattr(build, "_guarded",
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
