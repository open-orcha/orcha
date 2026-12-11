"""The checks on an iPhone App Store build (ios/scripts/check_appstore_build.py)."""
import datetime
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


TEAM = "ABCDE12345"
CERTIFICATE = b"signing certificate"


def signed(bundle_id):
    """Rights and profile as Xcode makes them for a store build, its Keychain group included."""
    app_id = "%s.%s" % (TEAM, bundle_id)
    rights = {
        "application-identifier": app_id,
        "com.apple.developer.team-identifier": TEAM,
        "com.apple.security.application-groups": [check.APP_GROUP],
        "keychain-access-groups": [app_id],
        "beta-reports-active": True,
        "get-task-allow": False,
    }
    profile = {
        "TeamIdentifier": [TEAM],
        "DeveloperCertificates": [CERTIFICATE],
        "ExpirationDate": datetime.datetime.utcnow() + datetime.timedelta(days=300),
        "Entitlements": dict(rights, **{"keychain-access-groups": [TEAM + ".*", "com.apple.token"]}),
    }
    return rights, profile


def rights_problems(rights, profile, bundle_id=check.APP_ID, certificate=CERTIFICATE):
    problems = []
    check.check_rights("Orcha.app", bundle_id, TEAM, rights, profile, certificate, problems)
    return problems


@pytest.mark.parametrize("bundle_id", [check.APP_ID, check.WIDGET_ID])
def test_normal_store_signature_passes(bundle_id):
    assert rights_problems(*signed(bundle_id), bundle_id=bundle_id) == []


@pytest.mark.parametrize("key, value, words", [
    ("com.apple.developer.team-identifier", "ZZZZZ99999", "team-identifier is 'ZZZZZ99999'"),
    ("com.apple.developer.team-identifier", None, "team-identifier is None"),
    ("application-identifier", TEAM + ".io.example.other", "application-identifier is"),
    ("com.apple.security.application-groups", ["group.example"], "application-groups is"),
    ("keychain-access-groups", [TEAM + "." + check.APP_ID, TEAM + ".shared"], "keychain-access-groups is"),
    ("get-task-allow", True, "get-task-allow is True"),
    ("aps-environment", "production", "rights that are not expected: aps-environment"),
])
def test_wrong_rights_are_reported(key, value, words):
    rights, profile = signed(check.APP_ID)
    rights[key] = value
    if value is None:
        del rights[key]
    assert any(words in p for p in rights_problems(rights, profile))


@pytest.mark.parametrize("key", ["beta-reports-active", "keychain-access-groups",
                                 "com.apple.security.application-groups"])
def test_right_that_the_profile_does_not_allow_is_reported(key):
    rights, profile = signed(check.APP_ID)
    del profile["Entitlements"][key]
    assert any("profile does not allow %s" % key in p for p in rights_problems(rights, profile))


@pytest.mark.parametrize("in_profile, signer", [([], CERTIFICATE), ([b"older certificate"], CERTIFICATE),
                                                ([CERTIFICATE], None)])
def test_profile_for_another_certificate_is_reported(in_profile, signer):
    rights, profile = signed(check.APP_ID)
    profile["DeveloperCertificates"] = in_profile
    assert any("not in the profile" in p for p in rights_problems(rights, profile, certificate=signer))


@pytest.mark.parametrize("changes, words", [
    ({"TeamIdentifier": ["ZZZZZ99999"]}, "profile team"),
    ({"ProvisionedDevices": ["one phone"]}, "not an App Store profile"),
    ({"ExpirationDate": datetime.datetime(2020, 1, 1)}, "profile ended"),
])
def test_wrong_profile_is_reported(changes, words):
    rights, profile = signed(check.APP_ID)
    profile.update(changes)
    assert any(words in p for p in rights_problems(rights, profile))
