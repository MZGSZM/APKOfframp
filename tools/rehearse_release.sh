#!/usr/bin/env bash
# Builds the release APK the way the Release workflow does, but with a throwaway key, and runs the same APK check on it.
# A release that would fail there fails here first, while nothing is public yet.
# Usage: tools/rehearse_release.sh
# Run from the repo root. Needs ANDROID_HOME and a JDK.
set -euo pipefail
export LC_ALL=C

die() {
  printf '%s\n' "$1" >&2
  exit 1
}

for c in awk keytool mktemp sed; do
  command -v "$c" >/dev/null 2>&1 || die "missing command: $c"
done

dir=$(mktemp -d "${TMPDIR:-/tmp}/rehearse_release.XXXXXX")
trap 'rm -rf -- "$dir"' EXIT

version=$(sed -n 's/^offrampVersion=//p' gradle.properties)-rc1
export OFFRAMP_KEYSTORE=$dir/throwaway.jks OFFRAMP_KEYSTORE_PASSWORD=throwaway OFFRAMP_KEY_ALIAS=throwaway OFFRAMP_KEY_PASSWORD=throwaway
keytool -genkeypair -keystore "$OFFRAMP_KEYSTORE" -storepass throwaway -keypass throwaway -alias throwaway \
  -keyalg RSA -keysize 2048 -validity 2 -dname "CN=Throwaway key" >"$dir/keytool.log" 2>&1 || die "$(cat -- "$dir/keytool.log")"
cert=$(keytool -list -v -keystore "$OFFRAMP_KEYSTORE" -storepass throwaway -alias throwaway 2>&1 | awk '$1 == "SHA256:" { print $2 }')

tools/gradle_retry.sh --stacktrace :app:assembleRelease "-PofframpVersion=$version"

apk=app/build/outputs/apk/release/app-release.apk
tools/check_release_apk.sh "$apk" "$version" "$cert"

# A check that lets everything through is worse than none, so make sure that it does say no.
refuses() {
  if tools/check_release_apk.sh "$apk" "$2" "$3" >"$dir/check.log" 2>&1; then
    die "The APK check passed with $1."
  fi
  printf 'Refused with %s, as it should: %s\n' "$1" "$(sed 's/^::error:://' "$dir/check.log")"
}
refuses "another certificate" "$version" "$(printf '%064d' 0)"
refuses "another version" "${version%-rc1}" "$cert"
refuses "no certificate" "$version" ""
