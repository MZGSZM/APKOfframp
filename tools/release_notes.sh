#!/usr/bin/env bash
# Writes a release's notes to stdout: the CHANGELOG.md entry for the version, a line on top if it
# is a pre-release, and a link to everything since the previous release.
#
# Usage: tools/release_notes.sh TAG REPO    (from the repo root, with all tags fetched)
#   TAG   v1.2.3, or v1.2.3-rc1 for a pre-release, which uses the 1.2.3 entry
#   REPO  owner/name, for the link
set -euo pipefail
export LC_ALL=C

die() {
	printf '%s\n' "$1" >&2
	exit 1
}

missing=""
for c in awk git; do
	command -v "$c" >/dev/null 2>&1 || missing="$missing $c"
done
[ -z "$missing" ] || die "Missing commands:$missing"

[ $# -eq 2 ] || die "Usage: $0 TAG REPO"
tag=$1
repo=$2

version=${tag#v}
[[ $version =~ ^[0-9]+\.[0-9]+\.[0-9]+(-[0-9A-Za-z.]+)?$ ]] || die "$tag is not like v1.2.3 or v1.2.3-rc1."
base=${version%%-*}
[ -f CHANGELOG.md ] || die "There is no CHANGELOG.md here."

# From the "## [1.2.3] - 2027-01-15" heading down to the next version or the link list at the end.
# The brackets come off the heading, since the link they point to is not in the notes.
entry=$(awk -v ver="$base" '
	/^## / || /^\[[^]]+\]: / {
		if (found) exit
		if (index($0, "## [" ver "] - ") == 1) {
			found = 1
			print "## " ver substr($0, length(ver) + 6)
		}
		next
	}
	found { print }
' CHANGELOG.md)
[ -n "$entry" ] || die "CHANGELOG.md has no entry for $base. Add one headed like '## [$base] - 2027-01-15'."
[[ $entry == *$'\n- '* ]] || die "The CHANGELOG.md entry for $base is empty."

if [ "$version" != "$base" ]; then
	printf '**Pre-release** of APK Offramp %s, for testing. The notes below are for %s as it stands right now.\n\n' "$base" "$base"
fi
printf '%s\n' "$entry"

# The previous release by version order. versionsort.suffix puts 1.2.3-rc1 before 1.2.3. A final
# release links back to the last final release, a pre-release to whichever tag came right before it.
final=0
[ "$version" != "$base" ] || final=1
prev=$(git -c versionsort.suffix=- tag --list 'v[0-9]*.[0-9]*.[0-9]*' --sort=-v:refname |
	awk -v t="$tag" -v final="$final" '
		!done && seen && !(final && index($0, "-")) { print; done = 1 }
		$0 == t { seen = 1 }
	')
if [ -n "$prev" ]; then
	printf '\n**Full changelog**: https://github.com/%s/compare/%s...%s\n' "$repo" "$prev" "$tag"
fi
