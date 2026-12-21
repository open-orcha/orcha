#!/usr/bin/env bash
#
# Build a SIGNED + NOTARIZED Embodent .dmg/.zip — Apple Silicon by default (the
# release build, carrying the bundled orcha runtime, GH #258; see
# scripts/build-orcha-runtime.mjs), or `universal` for a future Intel build (no runtime).
#
# Signing and notarization credentials are read from environment variables that
# this script loads from `.env.signing.local` (gitignored). Copy
# `.env.signing.example` to `.env.signing.local`, fill it in, then run:
#
#   ./scripts/dist-mac-signed.sh             # Apple Silicon + bundled orcha runtime
#   ./scripts/dist-mac-signed.sh universal   # Intel + Apple Silicon, no runtime
#
# To sign with one named keychain identity (required when the keychain holds more
# than one Developer ID Application certificate), set CSC_NAME without the
# "Developer ID Application: " prefix; it wins over CSC_LINK in the settings file:
#
#   CSC_NAME="Quantal Labs LLC (FX6LQ4M698)" ./scripts/dist-mac-signed.sh
#
# The DMG is always signed with the same identity as the app.
#
# Notarization uploads the app to Apple and waits for their malware scan, so a
# clean run takes a few minutes and needs network access.
set -euo pipefail

cd "$(dirname "$0")/.."

ARCH="${1:-arm64}"
case "$ARCH" in
  universal) DIST_SCRIPT="dist:mac" ;;
  arm64) DIST_SCRIPT="dist:mac:arm64" ;;
  *) echo "error: unknown arch '$ARCH' (expected universal or arm64)" >&2; exit 1 ;;
esac

ENV_FILE="${SIGN_ENV_FILE:-.env.signing.local}"
if [[ ! -f "$ENV_FILE" ]]; then
  echo "error: $ENV_FILE not found." >&2
  echo "Copy .env.signing.example to .env.signing.local and fill in your credentials." >&2
  exit 1
fi

# A CSC_NAME given by the caller wins over anything in the settings file.
CALLER_CSC_NAME="${CSC_NAME:-}"

# shellcheck disable=SC1090
set -a; source "$ENV_FILE"; set +a

if [[ -n "$CALLER_CSC_NAME" ]]; then CSC_NAME="$CALLER_CSC_NAME"; fi

# --- Choose the signing identity before the long build ------------------------
# CSC_NAME names a Developer ID Application identity in the login keychain, e.g.
#   CSC_NAME="Quantal Labs LLC (FX6LQ4M698)" ./scripts/dist-mac-signed.sh
# When it is set it wins over a CSC_LINK .p12 from the settings file: CSC_LINK and
# CSC_KEY_PASSWORD are dropped so electron-builder signs with the named identity.
# CSC_LINK is optional: leave it (and CSC_KEY_PASSWORD) unset to sign with the
# Developer ID identity already in the login keychain. On recent macOS its
# temporary-keychain import of a .p12 can fail with
# "SecKeychainUnlock: The user name or passphrase you entered is not correct."
DEV_ID_PREFIX="Developer ID Application: "
list_dev_ids() {
  security find-identity -v -p codesigning \
    | sed -n "s/.*\"\(${DEV_ID_PREFIX}.*\)\"/\1/p" | sort -u
}
if [[ -n "${CSC_NAME:-}" ]]; then
  CSC_NAME="${CSC_NAME#"$DEV_ID_PREFIX"}"   # electron-builder rejects the prefix
  unset CSC_LINK CSC_KEY_PASSWORD
  export CSC_NAME
  if ! list_dev_ids | grep -xF "${DEV_ID_PREFIX}${CSC_NAME}" >/dev/null; then
    echo "error: CSC_NAME='$CSC_NAME' but no valid '${DEV_ID_PREFIX}${CSC_NAME}' identity is in the keychain." >&2
    echo "Valid Developer ID Application identities:" >&2
    list_dev_ids | sed 's/^/  /' >&2
    exit 1
  fi
  echo "Signing identity: ${DEV_ID_PREFIX}${CSC_NAME} (CSC_NAME)"
elif [[ -z "${CSC_LINK:-}" ]]; then
  # No name and no .p12: electron-builder would pick a keychain identity by itself,
  # which is a guess when more than one Developer ID Application identity exists.
  if (( $(list_dev_ids | grep -c .) > 1 )); then
    echo "error: more than one Developer ID Application identity is in the keychain." >&2
    echo "Set CSC_NAME to the one to sign with (without the '${DEV_ID_PREFIX}' prefix):" >&2
    list_dev_ids | sed "s/^${DEV_ID_PREFIX}/  /" >&2
    exit 1
  fi
fi

# Sanity-check that the credential files actually exist before a long build.
required=(APPLE_API_KEY)
[[ -n "${CSC_LINK:-}" ]] && required+=(CSC_LINK)
for var in "${required[@]}"; do
  path="${!var:-}"
  if [[ -z "$path" || ! -f "$path" ]]; then
    echo "error: $var points to a missing file: '${path:-<unset>}'" >&2
    exit 1
  fi
done

echo "Building signed + notarized $ARCH Embodent app…"
npm run "$DIST_SCRIPT"

# --- Sign + notarize + staple the DMG itself --------------------------------
# electron-builder signs and notarizes the .app (and the .app inside the .zip),
# but it does NOT code-sign, notarize, or staple the .dmg *container*. Without
# this, a freshly-downloaded .dmg still trips Gatekeeper on mount ("Apple could
# not verify…") even though the app inside is fine. So we finish the DMG here.
DMG="$(ls -t dist/Embodent-*-"$ARCH".dmg 2>/dev/null | head -1)"
if [[ -z "$DMG" ]]; then
  echo "error: no $ARCH .dmg found in dist/ after build." >&2
  exit 1
fi

# Sign the DMG with exactly the identity that signed the app — no keychain guess.
# Its leaf certificate's SHA-1 is the keychain identity's hash, so codesign gets an
# unambiguous identity even when several Developer ID certificates share a team.
APP="dist/mac-$ARCH/Embodent.app"
if [[ ! -d "$APP" ]]; then
  echo "error: built app not found at $APP." >&2
  exit 1
fi
app_authority() { codesign -dvv "$1" 2>&1 | sed -n 's/^Authority=//p' | head -1; }
APP_AUTHORITY="$(app_authority "$APP")"
if [[ -n "${CSC_NAME:-}" && "$APP_AUTHORITY" != "${DEV_ID_PREFIX}${CSC_NAME}" ]]; then
  echo "error: the app is signed by '${APP_AUTHORITY:-<nothing>}', not '${DEV_ID_PREFIX}${CSC_NAME}'." >&2
  exit 1
fi
CERT_DIR="$(mktemp -d)"
trap 'rm -rf "$CERT_DIR"' EXIT
codesign -d --extract-certificates="$CERT_DIR/cert" "$APP" 2>/dev/null
SIGN_HASH="$(shasum -a 1 "$CERT_DIR/cert0" | awk '{print toupper($1)}')"
if ! security find-identity -v -p codesigning | grep -F " $SIGN_HASH " >/dev/null; then
  echo "error: the app's signing identity '$APP_AUTHORITY' ($SIGN_HASH) is not a valid identity in the keychain, so the DMG cannot be signed with it." >&2
  exit 1
fi

echo "Code-signing the DMG with the app's identity: $APP_AUTHORITY ($SIGN_HASH)"
codesign --sign "$SIGN_HASH" --timestamp "$DMG"
DMG_AUTHORITY="$(app_authority "$DMG")"
if [[ "$DMG_AUTHORITY" != "$APP_AUTHORITY" ]]; then
  echo "error: the DMG is signed by '${DMG_AUTHORITY:-<nothing>}', not '$APP_AUTHORITY'." >&2
  exit 1
fi

echo "Notarizing the DMG (waits for Apple's scan)…"
xcrun notarytool submit "$DMG" \
  --key "$APPLE_API_KEY" --key-id "$APPLE_API_KEY_ID" --issuer "$APPLE_API_ISSUER" \
  --wait

echo "Stapling the notarization ticket to the DMG…"
xcrun stapler staple "$DMG"

echo ""
echo "Verifying Gatekeeper acceptance…"
spctl -a -vvv -t open --context context:primary-signature "$DMG"

echo ""
echo "Done. Signed + notarized artifacts in dist/:"
ls -1 dist/Embodent-*-"$ARCH".dmg dist/Embodent-*-"$ARCH"-mac.zip 2>/dev/null
echo ""
echo "sha256 (for the Homebrew formula / release notes):"
shasum -a 256 dist/Embodent-*-"$ARCH".dmg dist/Embodent-*-"$ARCH"-mac.zip 2>/dev/null
