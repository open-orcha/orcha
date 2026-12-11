#!/usr/bin/env bash
# Build the App Store archive and .ipa of the iPhone app from one named commit.
#
#   ios/scripts/appstore-build.sh <commit> <output-folder>
#   ios/scripts/appstore-build.sh --unsigned <commit> <output-folder>   # no certificate: archive and content checks only
#
# It builds a clean copy of the commit, so uncommitted files never get into a release.
# It signs with a certificate and two store profiles that are already on this Mac. It never
# talks to the Apple account and never uploads: do not add -allowProvisioningUpdates here,
# because that flag lets Xcode create certificates and register ids by itself.
#
# Optional settings:
#   EMBODENT_SIGN_IDENTITY    full certificate name in the login keychain
#   EMBODENT_APP_PROFILE      store profile name for the app
#   EMBODENT_WIDGET_PROFILE   store profile name for the widget
# See ios/README.md.
set -euo pipefail

identity="${EMBODENT_SIGN_IDENTITY:-Apple Distribution: Quantal Labs LLC (FX6LQ4M698)}"
app_profile="${EMBODENT_APP_PROFILE:-Embodent App Store}"
widget_profile="${EMBODENT_WIDGET_PROFILE:-Embodent Widgets App Store}"
app_id="io.openorcha.mobile.ios"
widget_id="io.openorcha.mobile.ios.widgets"

fail() { echo "appstore-build: $*" >&2; exit 1; }

signed=1
if [[ "${1:-}" == "--unsigned" ]]; then signed=0; shift; fi
[[ $# -eq 2 ]] || fail "usage: appstore-build.sh [--unsigned] <commit> <output-folder>"

script_dir="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
repo="$(git -C "$script_dir" rev-parse --show-toplevel)"
commit="$(git -C "$repo" rev-parse --verify --quiet "$1^{commit}")" || fail "commit not found: $1"
mkdir -p "$2"
out="$(cd "$2" && pwd)"
[[ -z "$(ls -A "$out")" ]] || fail "output folder is not empty: $out"
command -v xcodegen >/dev/null || fail "xcodegen is not installed (brew install xcodegen)"

# The team id is the part in brackets at the end of the certificate name.
team="$(sed -n 's/.*(\([A-Z0-9]\{10\}\))$/\1/p' <<<"$identity")"
if [[ $signed -eq 1 ]]; then
  [[ -n "$team" ]] || fail "no team id at the end of the certificate name: $identity"
  found="$(security find-identity -v -p codesigning | grep -cF "\"$identity\"" || true)"
  [[ "$found" -eq 1 ]] || fail "need exactly one valid certificate \"$identity\" in the keychain, found $found"
fi

work="$(mktemp -d "${TMPDIR:-/tmp}/embodent-appstore.XXXXXX")"
trap 'rm -rf "$work"' EXIT
mkdir "$work/src" "$work/ref"
git -C "$repo" archive "$commit" ios | tar -x -C "$work/src"
git -C "$repo" archive "$commit" ios | tar -x -C "$work/ref"

# XcodeGen wants this file even though project.yml calls it optional. Empty = no local settings.
echo "{}" > "$work/src/ios/project.local.yml"
(cd "$work/src/ios" && xcodegen generate --quiet)
diff -r -x Orcha.xcodeproj -x project.local.yml "$work/ref/ios" "$work/src/ios" ||
  fail "generated files differ from the commit: run 'xcodegen generate' in ios/ and commit the result"

settings="$work/release.xcconfig"
if [[ $signed -eq 1 ]]; then
  # A setting given to xcodebuild applies to every target, so the profile is looked up by
  # target name. The app and the widget each get their own one.
  cat > "$settings" <<XC
CODE_SIGNING_ALLOWED = YES
CODE_SIGN_STYLE = Manual
CODE_SIGN_IDENTITY = $identity
DEVELOPMENT_TEAM = $team
STORE_PROFILE_Orcha = $app_profile
STORE_PROFILE_OrchaWidgetsExt = $widget_profile
PROVISIONING_PROFILE_SPECIFIER = \$(STORE_PROFILE_\$(TARGET_NAME))
XC
else
  echo "CODE_SIGNING_ALLOWED = NO" > "$settings"
fi

archive="$out/Embodent.xcarchive"
echo "appstore-build: archive of $commit (log: $out/archive.log)"
xcodebuild archive -project "$work/src/ios/Orcha.xcodeproj" -scheme Orcha -configuration Release \
  -destination 'generic/platform=iOS' -archivePath "$archive" -derivedDataPath "$work/dd" \
  -xcconfig "$settings" > "$out/archive.log" 2>&1 ||
  { grep -E 'error:|errSec' "$out/archive.log" | sort -u | head -20 >&2; fail "archive failed"; }

if [[ $signed -eq 0 ]]; then
  /usr/bin/python3 "$script_dir/check_appstore_build.py" --unsigned "$archive/Products/Applications/Orcha.app"
  echo "appstore-build: unsigned archive is OK. It cannot go to Apple."
  exit 0
fi

cat > "$work/export.plist" <<PL
<?xml version="1.0" encoding="UTF-8"?>
<!DOCTYPE plist PUBLIC "-//Apple//DTD PLIST 1.0//EN" "http://www.apple.com/DTDs/PropertyList-1.0.dtd">
<plist version="1.0"><dict>
  <key>method</key><string>app-store-connect</string>
  <key>destination</key><string>export</string>
  <key>teamID</key><string>$team</string>
  <key>signingStyle</key><string>manual</string>
  <key>signingCertificate</key><string>$identity</string>
  <key>provisioningProfiles</key><dict>
    <key>$app_id</key><string>$app_profile</string>
    <key>$widget_id</key><string>$widget_profile</string>
  </dict>
  <key>manageAppVersionAndBuildNumber</key><false/>
  <key>uploadSymbols</key><true/>
</dict></plist>
PL
echo "appstore-build: export (log: $out/export.log)"
xcodebuild -exportArchive -archivePath "$archive" -exportPath "$work/export" \
  -exportOptionsPlist "$work/export.plist" > "$out/export.log" 2>&1 ||
  { grep -E 'error:|errSec' "$out/export.log" | sort -u | head -20 >&2; fail "export failed"; }
ipas=("$work/export"/*.ipa)
[[ ${#ipas[@]} -eq 1 && -f "${ipas[0]}" ]] || fail "expected one .ipa in the export"
mv "${ipas[0]}" "$out/Embodent.ipa"

{
  echo "commit: $commit"
  xcodebuild -version | paste -sd ' ' -
  /usr/bin/python3 "$script_dir/check_appstore_build.py" --identity "$identity" "$out/Embodent.ipa"
  echo "sha256: $(shasum -a 256 "$out/Embodent.ipa" | cut -d' ' -f1)"
} | tee "$out/build-info.txt"
echo "appstore-build: done. Nothing was uploaded."
