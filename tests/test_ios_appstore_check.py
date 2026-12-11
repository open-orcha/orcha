"""The content checks on an iPhone App Store build (ios/scripts/check_appstore_build.py)."""
import importlib.util
import plistlib
import shutil
from pathlib import Path

import pytest

IOS = Path(__file__).resolve().parent.parent / "ios"

spec = importlib.util.spec_from_file_location("check_appstore_build", IOS / "scripts" / "check_appstore_build.py")
check = importlib.util.module_from_spec(spec)
spec.loader.exec_module(check)


def info(bundle_id, **changes):
    values = {
        "CFBundleIdentifier": bundle_id,
        "CFBundleShortVersionString": "0.1.0",
        "CFBundleVersion": "1",
        "ITSAppUsesNonExemptEncryption": False,
    }
    values.update(changes)
    return {k: v for k, v in values.items() if v is not None}


@pytest.fixture
def app(tmp_path):
    """A made-up app folder that uses the real privacy manifests of the repository."""
    app = tmp_path / "Orcha.app"
    widget = app / "PlugIns" / "OrchaWidgetsExt.appex"
    widget.mkdir(parents=True)
    for bundle, bundle_id, source in ((app, check.APP_ID, "Orcha"), (widget, check.WIDGET_ID, "Widgets")):
        (bundle / "Info.plist").write_bytes(plistlib.dumps(info(bundle_id)))
        (bundle / "PrivacyInfo.xcprivacy").write_bytes((IOS / source / "PrivacyInfo.xcprivacy").read_bytes())
    return app


def run(app, capsys):
    code = check.main(["--unsigned", str(app)])
    return code, [line for line in capsys.readouterr().out.splitlines() if line.startswith("PROBLEM")]


def test_good_build_passes(app, capsys):
    assert run(app, capsys) == (0, [])


@pytest.mark.parametrize("changes, words", [
    ({"CFBundleVersion": "2"}, "different versions"),
    ({"CFBundleShortVersionString": "$(MARKETING_VERSION)"}, "version is '$(MARKETING_VERSION)'"),
    ({"ITSAppUsesNonExemptEncryption": None}, "encryption answer"),
    ({"CFBundleIdentifier": "io.example.other"}, "id is 'io.example.other'"),
])
def test_wrong_widget_info_is_reported(app, capsys, changes, words):
    widget = app / "PlugIns" / "OrchaWidgetsExt.appex"
    (widget / "Info.plist").write_bytes(plistlib.dumps(info(check.WIDGET_ID, **changes)))
    code, problems = run(app, capsys)
    assert code == 1
    assert any(words in p for p in problems), problems


def test_missing_privacy_manifest_is_reported(app, capsys):
    (app / "PrivacyInfo.xcprivacy").unlink()
    code, problems = run(app, capsys)
    assert code == 1
    assert any("no readable privacy manifest" in p for p in problems)


def test_missing_widget_is_reported(app, capsys):
    shutil.rmtree(app / "PlugIns")
    code, problems = run(app, capsys)
    assert code == 1
    assert any("expected one widget" in p for p in problems)


def test_build_script_cannot_change_the_apple_account():
    lines = (IOS / "scripts" / "appstore-build.sh").read_text().splitlines()
    commands = "\n".join(line for line in lines if not line.lstrip().startswith("#"))
    for forbidden in ("-allowProvisioningUpdates", "-allowProvisioningDeviceRegistration", "altool", "upload</string>"):
        assert forbidden not in commands
