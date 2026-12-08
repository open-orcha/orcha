"""android/scripts/play-upload.sh hands Gradle a release.properties path that still works
after the script changes into android/ (PR #462 review round 1).

The script runs from a copied android/ tree with a stub gradlew, so no Gradle, keys or
network are needed. The stub records its arguments and fails when the settings path it
receives does not point at a real file from inside android/.
"""
from __future__ import annotations

import os
import shutil
import subprocess
from pathlib import Path

import pytest

REPO = Path(__file__).resolve().parent.parent
SCRIPT = REPO / "android" / "scripts" / "play-upload.sh"

STUB_GRADLEW = """#!/usr/bin/env bash
printf '%s\\n' "$@" > "$STUB_ARGS_FILE"
for arg in "$@"; do
  case "$arg" in
    -Pembodent.releaseProperties=*)
      path="${arg#-Pembodent.releaseProperties=}"
      [[ -f "$path" ]] || { echo "stub gradlew: settings missing: $path" >&2; exit 19; }
      ;;
  esac
done
"""

bash = shutil.which("bash")
pytestmark = pytest.mark.skipif(bash is None, reason="bash is not installed")


@pytest.fixture()
def tree(tmp_path: Path) -> dict[str, Path]:
    root = tmp_path / "repo"
    scripts = root / "android" / "scripts"
    scripts.mkdir(parents=True)
    shutil.copy2(SCRIPT, scripts / "play-upload.sh")
    gradlew = root / "android" / "gradlew"
    gradlew.write_text(STUB_GRADLEW)
    gradlew.chmod(0o755)

    keys = root / "keys"
    keys.mkdir()
    (keys / "upload.jks").write_bytes(b"not a real keystore")
    (keys / "play.json").write_text("{}")
    # Relative paths inside the file are read from the file's own folder.
    (keys / "release.properties").write_text(
        "storeFile=upload.jks\nplayServiceAccountJson=play.json\n"
    )
    return {"root": root, "keys": keys, "args": tmp_path / "gradlew-args.txt"}


def run(tree: dict[str, Path], props: str) -> subprocess.CompletedProcess[str]:
    env = {
        "PATH": os.environ.get("PATH", "/usr/bin:/bin"),
        "HOME": str(tree["root"]),
        "EMBODENT_RELEASE_PROPERTIES": props,
        "STUB_ARGS_FILE": str(tree["args"]),
    }
    return subprocess.run(
        [bash, "android/scripts/play-upload.sh", "--release-status", "draft"],
        cwd=tree["root"],
        env=env,
        capture_output=True,
        text=True,
        timeout=30,
    )


def gradle_props_arg(tree: dict[str, Path]) -> str:
    args = tree["args"].read_text().splitlines()
    flagged = [a for a in args if a.startswith("-Pembodent.releaseProperties=")]
    assert len(flagged) == 1, args
    assert ":app:publishReleaseBundle" in args
    assert args[-2:] == ["--release-status", "draft"]
    return flagged[0].split("=", 1)[1]


@pytest.mark.parametrize("relative", [False, True], ids=["absolute", "relative"])
def test_override_path_reaches_gradle_as_existing_absolute_file(tree, relative):
    expected = (tree["keys"] / "release.properties").resolve()
    props = "keys/release.properties" if relative else str(expected)

    result = run(tree, props)

    assert result.returncode == 0, result.stderr
    passed = Path(gradle_props_arg(tree))
    assert passed.is_absolute()
    assert passed.resolve() == expected


def test_missing_override_file_fails_before_gradle(tree):
    result = run(tree, "keys/nope.properties")

    assert result.returncode == 1
    assert "release settings file not found: keys/nope.properties" in result.stderr
    assert not tree["args"].exists()


def test_missing_service_account_json_fails_before_gradle(tree):
    (tree["keys"] / "play.json").unlink()

    result = run(tree, "keys/release.properties")

    assert result.returncode == 1
    assert "no Play credentials: service-account JSON not found at" in result.stderr
    assert not tree["args"].exists()
