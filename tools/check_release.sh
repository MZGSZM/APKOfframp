#!/usr/bin/env bash
# Checks that a tag is ready to be built and released. Stops at the first problem and says how to fix it.
# Usage: tools/check_release.sh REF_TYPE TAG OWNER/REPO
#   REF_TYPE  tag or branch: what the workflow was run on
# Run from the repo root with that tag checked out and all tags fetched. Needs gh, signed in.
set -euo pipefail
export LC_ALL=C

fail() {
  printf '::error::%s\n' "$1" >&2
  exit 1
}

[ "$#" -eq 3 ] || fail "usage: $0 REF_TYPE TAG OWNER/REPO"
for c in gh sed; do
  command -v "$c" >/dev/null 2>&1 || fail "missing command: $c"
done
ref_type=$1
tag=$2
repo=$3

[ "$ref_type" = tag ] ||
  fail "This ran on the branch $tag, not on a tag. Run it again and pick the tag under 'Use workflow from'."

# The number after -rc ends up in the version code, which has room for 1 to 98.
[[ $tag =~ ^v[0-9]+\.[0-9]{1,3}\.[0-9]{1,3}(-rc([1-9]|[1-8][0-9]|9[0-8]))?$ ]] ||
  fail "$tag is not a version tag. Use one like v1.2.0, or v1.2.0-rc1 for a test release."
version=${tag#v}
base=${version%%-*}

state=$(gh release view "$tag" --repo "$repo" --json isDraft,isPrerelease --jq '"\(.isDraft) \(.isPrerelease)"') ||
  fail "There is no published release for $tag yet. Draft one with that tag and publish it, then run this again."
want=false
[ "$version" = "$base" ] || want=true
case $state in
  "true "*) fail "The release for $tag is still a draft. Publish it, then run this again." ;;
  "false $want") ;;
  "false false") fail "$tag is a test release, but its release is not marked as one. Edit it on GitHub, tick 'Set as a pre-release', then run this again." ;;
  "false true") fail "$tag is a full release, but its release is marked as a pre-release. Edit it on GitHub, untick 'Set as a pre-release', then run this again." ;;
  *) fail "GitHub gave an unexpected answer about the release for $tag: $state" ;;
esac

code=$(sed -n 's/^offrampVersion=//p' gradle.properties)
[ "$code" = "$base" ] ||
  fail "gradle.properties says offrampVersion=$code, but $tag needs offrampVersion=$base. Fix it on main, then delete the release and its tag and make them again."

notes=$(tools/release_notes.sh notes "$tag" "$repo" 2>&1) ||
  fail "Fix CHANGELOG.md on main, then delete the release and its tag and make them again. $notes"

printf '%s is ready. Its notes will be:\n\n%s\n' "$(tools/release_notes.sh title "$tag" "$repo")" "$notes"
