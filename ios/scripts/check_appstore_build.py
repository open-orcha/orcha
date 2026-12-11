#!/usr/bin/env python3
"""Check an App Store build of the iPhone app before it goes to Apple.

  check_appstore_build.py --identity "Apple Distribution: NAME (TEAMID)" Embodent.ipa
  check_appstore_build.py --unsigned Orcha.app      # content checks only

Prints what it found, then one line for each problem. Exit code 1 when there is a problem.
Uses only what a Mac with Xcode has.
"""
import argparse
import datetime
import os
import plistlib
import re
import subprocess
import sys
import tempfile

APP_ID = "io.openorcha.mobile.ios"
WIDGET_ID = "io.openorcha.mobile.ios.widgets"
APP_GROUP = "group.io.openorcha.mobile"
USER_DEFAULTS = "NSPrivacyAccessedAPICategoryUserDefaults"
REASONS = {APP_ID: {"CA92.1", "1C8F.1"}, WIDGET_ID: {"1C8F.1"}}
GROUPS_KEY = "com.apple.security.application-groups"
# What a store-signed build carries by itself. Anything else is a right nobody asked for.
EXPECTED_RIGHTS = {"application-identifier", "com.apple.developer.team-identifier",
                   "beta-reports-active", "get-task-allow", GROUPS_KEY}


def load(path):
    try:
        with open(path, "rb") as f:
            return plistlib.load(f)
    except (OSError, plistlib.InvalidFileException, ValueError):
        return None


def run(*cmd):
    return subprocess.run(cmd, stdout=subprocess.PIPE, stderr=subprocess.PIPE)


def check_content(bundle, bundle_id, problems):
    """Info.plist and privacy manifest. Returns (version, build)."""
    info = load(os.path.join(bundle, "Info.plist")) or {}
    name = os.path.basename(bundle)
    if info.get("CFBundleIdentifier") != bundle_id:
        problems.append("%s: id is %r, expected %r" % (name, info.get("CFBundleIdentifier"), bundle_id))
    if info.get("ITSAppUsesNonExemptEncryption") is not False:
        problems.append("%s: the encryption answer (ITSAppUsesNonExemptEncryption = false) is missing" % name)
    version, build = info.get("CFBundleShortVersionString"), info.get("CFBundleVersion")
    for label, value in (("version", version), ("build number", build)):
        if not re.fullmatch(r"\d+(\.\d+){0,2}", str(value or "")):
            problems.append("%s: %s is %r" % (name, label, value))

    manifest = load(os.path.join(bundle, "PrivacyInfo.xcprivacy"))
    if manifest is None:
        problems.append("%s: no readable privacy manifest" % name)
    else:
        if manifest.get("NSPrivacyTracking") is not False:
            problems.append("%s: privacy manifest does not say tracking = false" % name)
        found = {a.get("NSPrivacyAccessedAPIType"): set(a.get("NSPrivacyAccessedAPITypeReasons", []))
                 for a in manifest.get("NSPrivacyAccessedAPITypes", [])}
        if found != {USER_DEFAULTS: REASONS[bundle_id]}:
            problems.append("%s: privacy manifest reasons are %s" % (name, found))
    print("%s: %s, version %s, build %s" % (name, info.get("CFBundleIdentifier"), version, build))
    return version, build


def check_signature(bundle, bundle_id, identity, problems):
    """Certificate, rights and store profile of one bundle."""
    name = os.path.basename(bundle)
    team = identity[-11:-1]
    verify = run("codesign", "--verify", "--strict", "--verbose=2", bundle)
    if verify.returncode != 0:
        problems.append("%s: signature is not valid: %s" % (name, verify.stderr.decode().strip()))
    detail = run("codesign", "-d", "--verbose=4", bundle).stderr.decode()
    signers = re.findall(r"^Authority=(.*)$", detail, re.M)
    signer_team = re.findall(r"^TeamIdentifier=(.*)$", detail, re.M)
    print("%s: signed by %s, team %s" % (name, signers[0] if signers else None, signer_team[0] if signer_team else None))
    if signers[:1] != [identity]:
        problems.append("%s: signed by %s, expected %r" % (name, signers[:1], identity))
    if signer_team != [team]:
        problems.append("%s: signing team is %s, expected %s" % (name, signer_team, team))

    raw = run("codesign", "-d", "--entitlements", "-", "--xml", bundle).stdout
    rights = plistlib.loads(raw) if raw else {}
    if rights.get("get-task-allow"):
        problems.append("%s: debug access (get-task-allow) is on" % name)
    if rights.get(GROUPS_KEY) != [APP_GROUP]:
        problems.append("%s: app groups are %s" % (name, rights.get(GROUPS_KEY)))
    if rights.get("application-identifier") != "%s.%s" % (team, bundle_id):
        problems.append("%s: application-identifier is %s" % (name, rights.get("application-identifier")))
    extra = sorted(set(rights) - EXPECTED_RIGHTS)
    if extra:
        problems.append("%s: rights that are not expected: %s" % (name, ", ".join(extra)))

    cms = run("security", "cms", "-D", "-i", os.path.join(bundle, "embedded.mobileprovision")).stdout
    if not cms:
        problems.append("%s: no readable store profile" % name)
        return
    profile = plistlib.loads(cms)
    allowed = profile.get("Entitlements", {})
    print("%s: profile %r, team %s, valid to %s" % (name, profile.get("Name"), profile.get("TeamIdentifier"),
                                                    profile.get("ExpirationDate")))
    if profile.get("TeamIdentifier") != [team]:
        problems.append("%s: profile team is %s" % (name, profile.get("TeamIdentifier")))
    if allowed.get("application-identifier") != "%s.%s" % (team, bundle_id):
        problems.append("%s: profile is for %s" % (name, allowed.get("application-identifier")))
    if allowed.get("get-task-allow") or "ProvisionedDevices" in profile or profile.get("ProvisionsAllDevices"):
        problems.append("%s: profile is not an App Store profile" % name)
    if APP_GROUP not in allowed.get(GROUPS_KEY, []):
        problems.append("%s: profile does not allow the app group" % name)
    expires = profile.get("ExpirationDate")
    if not expires or expires <= datetime.datetime.utcnow():
        problems.append("%s: profile ended on %s" % (name, expires))


def check_app(app, identity, problems):
    plugins = os.path.join(app, "PlugIns")
    widgets = sorted(os.listdir(plugins)) if os.path.isdir(plugins) else []
    if len(widgets) != 1:
        problems.append("expected one widget in the app, found %s" % widgets)
    bundles = [(app, APP_ID)] + [(os.path.join(plugins, w), WIDGET_ID) for w in widgets]
    versions = set()
    for bundle, bundle_id in bundles:
        versions.add(check_content(bundle, bundle_id, problems))
        if identity:
            check_signature(bundle, bundle_id, identity, problems)
    if len(versions) > 1:
        problems.append("the app and the widget have different versions: %s" % sorted(versions, key=str))


def main(argv=None):
    parser = argparse.ArgumentParser(description="Check an App Store build of the iPhone app.")
    mode = parser.add_mutually_exclusive_group(required=True)
    mode.add_argument("--identity", help="full certificate name, team id in brackets at the end")
    mode.add_argument("--unsigned", action="store_true", help="content checks only")
    parser.add_argument("build", help=".ipa file or .app folder")
    args = parser.parse_args(argv)
    if args.identity and not re.search(r"\([A-Z0-9]{10}\)$", args.identity):
        parser.error("the certificate name must end with the team id in brackets")

    problems = []
    with tempfile.TemporaryDirectory() as tmp:
        app = args.build
        if app.endswith(".ipa"):
            if run("ditto", "-x", "-k", app, tmp).returncode != 0:
                sys.exit("cannot open %s" % app)
            payload = os.path.join(tmp, "Payload")
            apps = [a for a in os.listdir(payload) if a.endswith(".app")] if os.path.isdir(payload) else []
            if len(apps) != 1:
                sys.exit("expected one app in %s, found %s" % (args.build, apps))
            app = os.path.join(payload, apps[0])
        if not os.path.isdir(app):
            sys.exit("not found: %s" % app)
        check_app(app, args.identity, problems)
    for problem in problems:
        print("PROBLEM " + problem)
    print("checks: %s" % ("%d problem(s)" % len(problems) if problems else "OK"))
    return 1 if problems else 0


if __name__ == "__main__":
    sys.exit(main())
