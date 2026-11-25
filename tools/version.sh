#!/usr/bin/env bash
# Prints the version of the module as "key=value" lines (version, commit, buildTime) from git (audit D-16).
# version = `git describe --tags --always --dirty` with a leading "v" removed; with no tag in the history it is
# 0.0.0-<short hash>[-dirty]. CATALOG_VERSION overrides the version (a release built from an exported tree).
# Usage: tools/version.sh            -> three lines, safe to append to a .properties file
#        tools/version.sh version    -> the version alone
#        tools/version.sh release    -> the version alone, but ONLY from a clean commit: exit 1 (CAT-VERSION-1) when a tracked file is
#                                       modified, an untracked file is not ignored, or the version ends in -dirty (audit D3-02: a delivery
#                                       package must be rebuildable from the commit it names). tools/package.sh uses it.
set -euo pipefail

tools_dir="$(cd "$(dirname "$0")" && pwd)"
repo_dir="$(cd "$tools_dir/.." && pwd)"

version="${CATALOG_VERSION:-}"
commit="unknown"
if git -C "$repo_dir" rev-parse --git-dir >/dev/null 2>&1; then
	commit="$(git -C "$repo_dir" rev-parse --short=10 HEAD 2>/dev/null || echo unknown)"
	if [[ -z "$version" ]]; then
		described="$(git -C "$repo_dir" describe --tags --always --dirty 2>/dev/null || true)"
		described="${described#v}"
		if [[ "$described" =~ ^[0-9]+\.[0-9]+ ]]; then
			version="$described"
		elif [[ -n "$described" ]]; then
			# no tag reachable: describe printed only a hash (maybe followed by -dirty)
			version="0.0.0-$described"
		fi
	fi
fi
version="${version:-0.0.0-unknown}"
# keep the value usable in a file name and in a .properties line
version="${version//[^A-Za-z0-9._+-]/_}"

if [[ "${1:-}" == "release" ]]; then
	if [[ "$commit" == "unknown" ]]; then
		echo "CAT-VERSION-2: not a git checkout: a release version names a commit, and there is none." >&2
		exit 1
	fi
	changes="$(git -C "$repo_dir" status --porcelain 2>/dev/null || true)"
	if [[ -n "$changes" || "$version" == *-dirty ]]; then
		echo "CAT-VERSION-1: the working tree is not clean (version $version): a package is built only from a committed, clean tree. Commit or stash these, then run again:" >&2
		printf '%s\n' "$changes" | sed -n '1,10p' | sed 's/^/  /' >&2
		exit 1
	fi
	printf '%s\n' "$version"
	exit 0
fi
if [[ "${1:-}" == "version" ]]; then
	printf '%s\n' "$version"
	exit 0
fi
printf 'version=%s\n' "$version"
printf 'commit=%s\n' "$commit"
printf 'buildTime=%s\n' "$(date -u '+%Y-%m-%dT%H:%M:%SZ')"
