#!/usr/bin/env bash
# Checks a signed release APK before it goes out: package, version name, version code, signature and certificate.
# Usage: tools/check_release_apk.sh APK VERSION CERT_SHA256
#   VERSION      without the v, like 1.2.0-rc1
#   CERT_SHA256  the release certificate's digest. Colons and case do not matter.
# Needs ANDROID_HOME with build-tools in it.
set -euo pipefail
export LC_ALL=C

package=com.mzgszm.apkofframp

fail() {
  printf '::error::%s\n' "$1" >&2
  exit 1
}

[ "$#" -eq 3 ] || fail "usage: $0 APK VERSION CERT_SHA256"
for c in awk sed sort tail tr; do
  command -v "$c" >/dev/null 2>&1 || fail "missing command: $c"
done
apk=$1
version=$2
plain_digest() { printf '%s' "$1" | tr -d ': \r' | tr '[:upper:]' '[:lower:]'; }
want_cert=$(plain_digest "$3")

[ -f "$apk" ] || fail "There is no APK at $apk. Without a signing key, Gradle names it app-release-unsigned.apk."
[[ $want_cert =~ ^[0-9a-f]{64}$ ]] || fail "The expected certificate digest is missing or not a SHA-256. Set the repository variable OFFRAMP_CERT_SHA256."

# The newest build-tools on this machine.
tools=""
for d in "${ANDROID_HOME:?is not set}"/build-tools/*/; do
  d=${d%/}
  [ -x "$d/aapt2" ] && [ -x "$d/apksigner" ] && tools+="${d##*/}"$'\n'
done
[ -n "$tools" ] || fail "There are no build-tools with aapt2 and apksigner in $ANDROID_HOME."
tools=$ANDROID_HOME/build-tools/$(printf '%s' "$tools" | sort -t . -k 1,1n -k 2,2n -k 3,3n | tail -n 1)

# The same sum as versionCodeOf in app/build.gradle.kts. Change both together.
[[ $version =~ ^([0-9]+)\.([0-9]{1,3})\.([0-9]{1,3})(-rc([1-9][0-9]?))?$ ]] || fail "$version is not a version like 1.2.0 or 1.2.0-rc1."
want_code=$(((10#${BASH_REMATCH[1]} * 1000000 + 10#${BASH_REMATCH[2]} * 1000 + 10#${BASH_REMATCH[3]}) * 100 + ${BASH_REMATCH[5]:-99}))

badging=$("$tools/aapt2" dump badging "$apk") || fail "aapt2 could not read $apk."
field() { printf '%s\n' "$badging" | sed -n "s/^package:.*$1='\([^']*\)'.*/\1/p"; }
expect() { [ "$2" = "$3" ] || fail "The APK's $1 is '$2', expected '$3'."; }
expect "package name" "$(field ' name')" "$package"
expect "version name" "$(field ' versionName')" "$version"
expect "version code" "$(field ' versionCode')" "$want_code"
[[ $'\n'$badging != *$'\n'application-debuggable* ]] || fail "The APK is debuggable, so this is not a release build."

certs=$("$tools/apksigner" verify --print-certs "$apk" 2>&1) || fail "The signature does not verify: $certs"
# One line per signer. What comes before the label differs between apksigner versions.
found=$(printf '%s\n' "$certs" | awk 'tolower($0) ~ /certificate sha-256 digest: / { print $NF }' | sort -u)
[ -n "$found" ] || fail "apksigner printed no certificate digest: $certs"
[ "$(plain_digest "$found")" = "$want_cert" ] || fail "The APK is signed with the wrong key. Expected $want_cert, found: $found"

printf 'APK OK: %s %s (%s), signed by %s\n' "$package" "$version" "$want_code" "$want_cert"
