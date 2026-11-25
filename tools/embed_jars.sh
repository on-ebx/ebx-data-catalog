#!/usr/bin/env bash
# Copies the jars the war embeds into <dest>, after checking each against its SHA-256 recorded in tools/embedded-jars.sha256 (audit X3-07).
# Usage: tools/embed_jars.sh <source folder> <dest folder> [pin file]
# The pin file lists "<hash>  <versioned jar name>  <Maven coordinates>" (e.g. jackson-core-2.18.12.jar); '#' lines are comments and the third column
# is optional here (tools/deps_check.sh reads it). A jar is looked up in the source folder under its versioned name, else under its name without
# the version, and is written to <dest> under the versioned name. Since 1.4.1 (X3-08) the source folder is mandatory: the FastTrack server lib/
# carries Jackson 2.14.2, which is NOT the pinned version. Exit 3 with a coded message when a jar is missing (CAT-PACKAGE-3) or differs (CAT-PACKAGE-4).
set -euo pipefail

src="${1:-}"
dest="${2:-}"
pin_file="${3:-$(cd "$(dirname "$0")" && pwd)/embedded-jars.sha256}"
[[ -n "$src" && -n "$dest" ]] || { echo "CAT-PACKAGE-5: usage: embed_jars.sh <source folder> <dest folder> [pin file]" >&2; exit 2; }
[[ -f "$pin_file" ]] || { echo "CAT-PACKAGE-5: pin file '$pin_file' not found." >&2; exit 2; }

sha256() {
	if command -v shasum >/dev/null 2>&1; then shasum -a 256 -- "$1" | cut -d' ' -f1; else sha256sum -- "$1" | cut -d' ' -f1; fi
}

mkdir -p "$dest"
count=0
while read -r pinned name coordinates; do
	[[ -n "$pinned" && "$pinned" != \#* ]] || continue
	plain="$(printf '%s' "$name" | sed -E 's/-[0-9][0-9A-Za-z.]*\.jar$/.jar/')"
	found=""
	for candidate in "$src/$name" "$src/$plain"; do
		if [[ -f "$candidate" ]]; then found="$candidate"; break; fi
	done
	if [[ -z "$found" ]]; then
		echo "CAT-PACKAGE-3: $name not found in '$src'. The module embeds it and compiles and tests against it. Point EBX_JAR_SOURCE_DIR at a folder that holds it: download it from Maven Central (https://repo1.maven.org/maven2/, coordinates ${coordinates:-in tools/embedded-jars.sha256}, SHA-256 $pinned); the FastTrack server lib/ has Jackson 2.14.2, not this version." >&2
		exit 3
	fi
	actual="$(sha256 "$found")"
	if [[ "$actual" != "$pinned" ]]; then
		echo "CAT-PACKAGE-4: $found has SHA-256 $actual, the pinned one for $name is $pinned (tools/embedded-jars.sha256). Use the pinned jar; moving to another version is a decision: edit the pin file in its own commit, then rerun the delivery gate." >&2
		exit 3
	fi
	cp "$found" "$dest/$name"
	count=$((count + 1))
done < "$pin_file"
printf 'embedded %s pinned jar(s) into %s\n' "$count" "$dest"
