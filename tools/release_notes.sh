#!/usr/bin/env bash
# Prints a release's title or notes from CHANGELOG.md, in Better Changelogs format.
# Usage: tools/release_notes.sh title|notes TAG OWNER/REPO
# Run from the repo root with all tags fetched.
set -euo pipefail
export LC_ALL=C

die() {
  printf '%s\n' "$1" >&2
  exit 1
}

usage="usage: $0 title|notes TAG OWNER/REPO"
[ "$#" -eq 3 ] || die "$usage"
[[ $1 = title || $1 = notes ]] || die "$usage"
for c in awk git; do
  command -v "$c" >/dev/null 2>&1 || die "missing command: $c"
done
mode=$1
tag=$2
repo=$3

# Only a release has three or more parts in its header: date, version,
# description. A version with no -suffix is a full release.
# title: the header without its date and link. entry: this release's own text.
# notes: that, plus every entry below it down to the last full release.
changelog() {
  awk -v tag="$tag" -v want="$1" '
    { sub(/\r$/, "") }
    /^## / {
      parts = split(substr($0, 4), part, " - ")
      version = parts >= 3 ? part[2] : ""
      if (++entries == 1) {
        if (version != tag) exit
        if (want == "title") { print version " - " part[3]; exit }
        next
      }
      if (want == "entry" || (version != "" && !index(version, "-"))) exit
    }
    entries && (text || $0 != "") { text = 1; print }
  ' CHANGELOG.md
}

# It has to be the newest entry, since anything above it would ship without
# being in the notes.
title=$(changelog title)
[ -n "$title" ] || die "The newest entry in CHANGELOG.md isn't for $tag. Its header has to look like: ## 2027.10.01 - $tag - Short description"
[[ $'\n'$(changelog entry) = *$'\n* '* ]] || die "The entry for $tag in CHANGELOG.md is empty."

if [ "$mode" = title ]; then
  printf '%s\n' "$title"
  exit
fi

if [[ $tag = *-* ]]; then
  base=${tag%%-*}
  printf '**Pre-release** of %s, for testing.\n\n' "${base#v}"
fi
printf '%s\n' "$(changelog notes)"

# versionsort.suffix puts 1.2.0-rc1 before 1.2.0. A full release skips the
# candidates and compares against the last full release.
prev=$(git -c versionsort.suffix=- tag --sort=-v:refname | awk -v t="$tag" '
  !/^v?[0-9]+\.[0-9]+\.[0-9]+/ { next }
  seen && !done && (index(t, "-") || !index($0, "-")) { print; done = 1 }
  $0 == t { seen = 1 }
')
if [ -n "$prev" ]; then
  printf '\n**Full changelog**: https://github.com/%s/compare/%s...%s\n' "$repo" "$prev" "$tag"
fi
