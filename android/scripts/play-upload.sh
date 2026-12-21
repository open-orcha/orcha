#!/usr/bin/env bash
# Build the signed release bundle and upload it to the Google Play internal testing track.
#
#   android/scripts/play-upload.sh                      # normal upload
#   android/scripts/play-upload.sh --release-status draft   # extra flags go to Gradle Play Publisher
#
# Needs release.properties (default ~/Embodent-Android-Keys/release.properties, or set
# EMBODENT_RELEASE_PROPERTIES; a relative path is read from the current folder) with the
# signing keys and playServiceAccountJson.
# See the Release section in android/README.md.
set -euo pipefail

script_dir="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
android_dir="$(dirname "$script_dir")"
props="${EMBODENT_RELEASE_PROPERTIES:-$HOME/Embodent-Android-Keys/release.properties}"

fail() {
  echo "play-upload: $*" >&2
  echo "play-upload: see the Release section in android/README.md." >&2
  exit 1
}

[[ -f "$props" ]] || fail "release settings file not found: $props"
# Make the path absolute now: the script changes folder before it starts Gradle.
props="$(cd "$(dirname "$props")" && pwd)/$(basename "$props")"

prop() {
  # Last value wins, like java.util.Properties; surrounding spaces are trimmed.
  sed -n "s/^[[:space:]]*$1[[:space:]]*[=:][[:space:]]*//p" "$props" | tail -n 1 | sed 's/[[:space:]]*$//'
}

resolve() {
  case "$1" in
    /*) printf '%s\n' "$1" ;;
    *) printf '%s/%s\n' "$(dirname "$props")" "$1" ;;
  esac
}

store_file="$(prop storeFile)"
[[ -n "$store_file" ]] || fail "storeFile is not set in $props"
[[ -f "$(resolve "$store_file")" ]] || fail "upload keystore not found: $(resolve "$store_file")"

credentials="$(prop playServiceAccountJson)"
[[ -n "$credentials" ]] || fail "playServiceAccountJson is not set in $props"
[[ -f "$(resolve "$credentials")" ]] ||
  fail "no Play credentials: service-account JSON not found at $(resolve "$credentials")"

cd "$android_dir"
exec ./gradlew -Pembodent.releaseProperties="$props" :app:publishReleaseBundle "$@"
