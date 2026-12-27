#!/usr/bin/env bash
# Runs ./gradlew with the given arguments, and tries again if a download from a package
# repository failed. Maven Central rate-limits GitHub's shared runners (HTTP 429), so a good
# build can fail through no fault of its own. Now and then it also says "not found" for a file it
# has. Gradle remembers that answer, so the next try has to ask again (--refresh-dependencies).
#
# Anything else, such as a compile error or a failed test, fails straight away.
#
# Usage: tools/gradle_retry.sh ARGS...    (from the repo root)
# GRADLE_RETRY_WAIT sets the seconds between tries. Default 60.
set -euo pipefail

tries=3
delay=${GRADLE_RETRY_WAIT:-60}

missing=""
for c in grep mktemp rm sleep tee; do
	command -v "$c" >/dev/null 2>&1 || missing="$missing $c"
done
if [ -n "$missing" ]; then
	printf 'Missing commands:%s\n' "$missing" >&2
	exit 1
fi

log=$(mktemp "${TMPDIR:-/tmp}/gradle_retry.XXXXXX")
trap 'rm -f -- "$log"' EXIT

refused="Could not (GET|HEAD) 'https?://|Received status code (429|5[0-9][0-9]) from server"
not_found='could not resolve plugin artifact|Could not find [^ :]+:[^ :]+:[^ :]+\.$'

n=1
refresh=()
while :; do
	status=0
	./gradlew "$@" ${refresh[@]+"${refresh[@]}"} 2>&1 | tee -- "$log" || status=$?
	[ "$status" -ne 0 ] || exit 0

	if LC_ALL=C grep -Eq "$not_found" "$log"; then
		refresh=(--refresh-dependencies)
	elif ! LC_ALL=C grep -Eq "$refused" "$log"; then
		exit "$status"
	fi
	if [ "$n" -ge "$tries" ]; then
		printf 'Downloads still failing after %s tries. Giving up.\n' "$tries" >&2
		exit "$status"
	fi
	n=$((n + 1))
	printf '\nA download failed. Waiting %s seconds, then try %s of %s.\n\n' "$delay" "$n" "$tries" >&2
	sleep "$delay"
done
