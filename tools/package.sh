#!/usr/bin/env bash
# Builds a release of the module (audit D-16): runs the local regression, compiles, and writes into dist/
#   ebx-data-catalog-<version>.war   the web application (WEB-INF/classes, src/main/webapp, WEB-INF/lib: the five pinned jars of tools/embedded-jars.sha256, META-INF/licenses)
#   ebx-data-catalog-<version>.zip   the war, docs/OPERATIONS.md, docs/UPGRADE.md, docs/RELEASE-NOTES.md (hand-written), RELEASE-NOTES.md (from git), licenses/ (Apache 2.0 text, NOTICE files, THIRD-PARTY-NOTICES.md), LICENSE, the workflow models and
#                                    perspective files to import by hand, tools/smoke.sh, tools/itest.sh and tools/itest/ (audit D-17), and SHA256SUMS of all of it
#   ebx-data-catalog-<version>.zip.sha256
# dist/ is git-ignored: nothing built is committed. The war is NOT deployed by this script and has never been deployed by it.
# Usage: tools/package.sh [since]    since = a tag or commit for the release notes (default: the latest v* tag, else the whole history)
# Environment: EBX_LIB_DIR (server lib folder, as for build.sh), EBX_JAR_SOURCE_DIR (MANDATORY since 1.4.1: the folder that holds the five pinned jars, Jackson
# 2.18.12 and SnakeYAML 2.3 - the server lib/ has Jackson 2.14.2, which is not pinned; coordinates and SHA-256 in tools/embedded-jars.sha256),
# EBX_DEPS_OFFLINE_WAIVER (the named waiver for a build without network access, see tools/deps_check.sh; written into the package),
# EBX_STANDARD_JAR and CATALINA_LIB_DIR (for the war check, see tools/check_war_selfcontained.sh), JAVA_HOME, CATALOG_VERSION (override, see tools/version.sh).
# A package is built ONLY from a clean commit (audit D3-02): a modified or untracked file refuses (CAT-VERSION-1, exit 1), and there is no
# switch to override that (ALLOW_DIRTY is gone). The gate runs in full: EBX_SKIP_JAVA=1 (a partial run) is refused too (audit D3-04).
# Audit X3-08: the gate also asks OSV about the five embedded jars (tools/deps_check.sh) and refuses an advisory that tools/DEPS-KNOWN.txt does not accept;
# without network access it refuses too, unless EBX_DEPS_OFFLINE_WAIVER names the reason. The outcome is written into the package (DEPS-CHECK.txt, release notes).
set -euo pipefail

tools_dir="$(cd "$(dirname "$0")" && pwd)"
repo_dir="$(cd "$tools_dir/.." && pwd)"
module_dir="$repo_dir/ebx-data-catalog"
dist_dir="$repo_dir/dist"

command -v unzip >/dev/null 2>&1 || { echo "package.sh needs the unzip command." >&2; exit 2; }
command -v zip >/dev/null 2>&1 || { echo "package.sh needs the zip command." >&2; exit 2; }
git -C "$repo_dir" rev-parse --git-dir >/dev/null 2>&1 || { echo "package.sh must run inside the git repository (version and release notes come from it)." >&2; exit 2; }

if [[ -n "${ALLOW_DIRTY:-}" ]]; then
	echo "CAT-PACKAGE-1: ALLOW_DIRTY is no longer honoured: a package is built only from a clean commit. Unset it." >&2
	exit 1
fi
if [[ "${EBX_SKIP_JAVA:-}" == "1" ]]; then
	echo "CAT-PACKAGE-2: EBX_SKIP_JAVA=1 skips the Java build and tests: a package needs the whole gate. Unset it." >&2
	exit 1
fi
# refuses a modified or untracked tree (before the long gate, and again after it: nothing may change while it runs)
version="$(bash "$tools_dir/version.sh" release)"
commit="$(git -C "$repo_dir" rev-parse HEAD)"
name="ebx-data-catalog-$version"
if [[ -z "${EBX_JAR_SOURCE_DIR:-}" ]]; then
	echo "CAT-PACKAGE-7: EBX_JAR_SOURCE_DIR is not set. The package embeds Jackson 2.18.12 and SnakeYAML 2.3 (tools/embedded-jars.sha256), which the server lib/ does not have: point it at the folder that holds them (Maven Central coordinates and SHA-256 are in the pin file)." >&2
	exit 1
fi

java_home="${JAVA_HOME:-}"
if [[ -z "$java_home" && -x /usr/libexec/java_home ]]; then
	java_home="$(/usr/libexec/java_home 2>/dev/null || true)"
fi
jar_bin="${java_home:+$java_home/bin/}jar"

sha256() {
	if command -v shasum >/dev/null 2>&1; then shasum -a 256 -- "$1"; else sha256sum -- "$1"; fi
}

work="$(mktemp -d "${TMPDIR:-/tmp}/catalog-package.XXXXXX")"
trap 'rm -rf "$work"' EXIT

printf '== advisories of the embedded jars (tools/deps_check.sh)\n'
bash "$tools_dir/deps_check.sh" --report-file "$work/DEPS-CHECK.txt"

printf '== regression (tools/test_local.sh)\n'
bash "$tools_dir/test_local.sh"

[[ "$(bash "$tools_dir/version.sh" release)" == "$version" ]] || { echo "CAT-VERSION-1: the tree or the version changed while the gate ran." >&2; exit 1; }

printf '== compile\n'
lib_dir="${EBX_LIB_DIR:-$repo_dir/../ebx-ps-fasttrack-server/lib}"
EBX_LIB_DIR="$lib_dir" bash "$module_dir/build.sh" "$work/classes"
[[ -s "$work/classes/com/on/ebx/catalog/version.properties" ]] || { echo "build.sh wrote no version.properties." >&2; exit 1; }

printf '== war\n'
war_root="$work/war"
mkdir -p "$war_root"
cp -R "$module_dir/src/main/webapp/." "$war_root/"
find "$war_root" -name '.DS_Store' -type f -delete
mkdir -p "$war_root/WEB-INF/classes"
cp -R "$work/classes/." "$war_root/WEB-INF/classes/"
# audit X3-07, X3-08: the war embeds the jars a standard ON EBX lib/ does not offer (Jackson 2.18.12, SnakeYAML 2.3), pinned by SHA-256
# (tools/embedded-jars.sha256). They are read from EBX_JAR_SOURCE_DIR and refused if missing (CAT-PACKAGE-3) or different (CAT-PACKAGE-4).
# Nothing is committed: no jar is tracked in git.
bash "$tools_dir/embed_jars.sh" "$EBX_JAR_SOURCE_DIR" "$war_root/WEB-INF/lib"
# the war holds exactly the pinned jars, nothing older beside them
pinned_names="$(grep -vE '^[[:space:]]*(#|$)' "$tools_dir/embedded-jars.sha256" | awk '{print $2}' | LC_ALL=C sort)"
shipped_names="$(cd "$war_root/WEB-INF/lib" && ls | LC_ALL=C sort)"
[[ "$pinned_names" == "$shipped_names" ]] || { echo "CAT-PACKAGE-8: WEB-INF/lib holds [$(printf '%s' "$shipped_names" | tr '\n' ' ')] but the pin file lists [$(printf '%s' "$pinned_names" | tr '\n' ' ')]." >&2; exit 1; }
printf 'WEB-INF/lib: %s jar(s) shipped\n' "$(find "$war_root/WEB-INF/lib" -name '*.jar' | wc -l | tr -d ' ')"
# licences travel with the jars: the Apache 2.0 text and the NOTICE files are taken from the jars themselves
licenses_dir="$work/licenses"
mkdir -p "$licenses_dir"
core_jar="$(ls "$war_root"/WEB-INF/lib/jackson-core-*.jar)"
unzip -p "$core_jar" META-INF/LICENSE > "$licenses_dir/LICENSE-APACHE-2.0.txt"
[[ -s "$licenses_dir/LICENSE-APACHE-2.0.txt" ]] || { echo "CAT-PACKAGE-6: no META-INF/LICENSE in $(basename "$core_jar"): the Apache licence text cannot travel with the war." >&2; exit 1; }
for jar in "$war_root"/WEB-INF/lib/jackson-*.jar; do
	unzip -p "$jar" META-INF/NOTICE > "$licenses_dir/NOTICE-$(basename "$jar" .jar).txt" 2>/dev/null || rm -f "$licenses_dir/NOTICE-$(basename "$jar" .jar).txt"
done
cp "$repo_dir/THIRD-PARTY-NOTICES.md" "$licenses_dir/THIRD-PARTY-NOTICES.md"
mkdir -p "$war_root/META-INF/licenses"
cp "$licenses_dir"/* "$war_root/META-INF/licenses/"
manifest="$work/MANIFEST.MF"
{
	printf 'Manifest-Version: 1.0\n'
	printf 'Implementation-Title: ebx-data-catalog\n'
	printf 'Implementation-Version: %s\n' "$version"
	printf 'Implementation-Build: %s\n' "$commit"
} > "$manifest"
mkdir -p "$dist_dir"
war_file="$dist_dir/$name.war"
rm -f "$war_file"
"$jar_bin" cfm "$war_file" "$manifest" -C "$war_root" .

# audit X3-07: the war must find every class it references in itself, the JDK, ON EBX or Tomcat. EBX_STANDARD_JAR defaults to the ebx.jar /
# ebx-lib.jar of the lib/ the build used (the same jar); CATALINA_LIB_DIR, when set, makes the servlet classes a class-by-class check too.
printf '== war self-sufficiency\n'
standard_jar="${EBX_STANDARD_JAR:-}"
if [[ -z "$standard_jar" ]]; then
	for candidate in "$lib_dir/ebx.jar" "$lib_dir/ebx-lib.jar"; do
		if [[ -f "$candidate" ]]; then standard_jar="$candidate"; break; fi
	done
fi
EBX_STANDARD_JAR="$standard_jar" bash "$tools_dir/check_war_selfcontained.sh" "$war_file"

printf '== release notes\n'
since="${1:-}"
if [[ -z "$since" ]]; then
	since="$(git -C "$repo_dir" describe --tags --abbrev=0 --match 'v[0-9]*' 2>/dev/null || true)"
fi
stage="$work/$name"
mkdir -p "$stage/workflows" "$stage/perspective" "$stage/docs"
{
	printf '# ebx-data-catalog %s\n\n' "$version"
	printf 'Built from commit `%s` on %s.\n\n' "$commit" "$(date -u '+%Y-%m-%d')"
	if [[ -n "$since" ]]; then
		printf '## Changes since `%s`\n\n' "$since"
		range="$since..HEAD"
	else
		printf '## Changes\n\nNo earlier tag: the whole history of this branch, newest first.\n\n'
		range="HEAD"
	fi
	# a commit that loses data says so on a line of its body starting with "Data loss:" (audit D-07 was the first):
	# those lines come first, before the list of changes, so that nobody installs without reading them
	loss="$(git -C "$repo_dir" log --no-merges --format='%B' "$range" | grep '^Data loss:' || true)"
	if [[ -n "$loss" ]]; then
		printf '### Read before upgrading: changes that lose data\n\n'
		printf '%s\n' "$loss" | sed 's/^Data loss: */- /'
		printf '\nBack up first; the procedure, the rescan and the rollback are in docs/UPGRADE.md section 3.\n\n### All changes\n\n'
	fi
	git -C "$repo_dir" log --no-merges --pretty=format:'- %s (%h)' "$range"
	printf '\n\n## Advisory check of the embedded jars\n\n'
	printf 'Done by tools/deps_check.sh against OSV before this package was built (copy in DEPS-CHECK.txt):\n\n'
	sed 's/^/    /' "$work/DEPS-CHECK.txt"
	printf '\n\n## Install and upgrade\n\n'
	printf 'See docs/OPERATIONS.md (install, configuration) and docs/UPGRADE.md (upgrade, backup, rollback). After the start run `smoke.sh`; on a disposable or staging instance also `itest.sh` (writes and removes scratch rows, docs/OPERATIONS.md section 2.5).\n'
	printf 'The workflow models in `workflows/` and the perspective in `perspective/` are not part of the war: import them by hand.\n'
} > "$stage/RELEASE-NOTES.md"

printf '== zip\n'
cp "$war_file" "$stage/$name.war"
mkdir -p "$stage/licenses"
cp "$licenses_dir"/* "$stage/licenses/"
cp "$work/DEPS-CHECK.txt" "$stage/DEPS-CHECK.txt"
cp "$module_dir/docs/RELEASE-NOTES.md" "$stage/docs/RELEASE-NOTES.md"
cp "$repo_dir/LICENSE" "$stage/LICENSE"
cp "$module_dir/docs/OPERATIONS.md" "$stage/docs/OPERATIONS.md"
cp "$module_dir/docs/UPGRADE.md" "$stage/docs/UPGRADE.md"
cp "$repo_dir"/tools/workflows/*.json "$stage/workflows/"
cp "$repo_dir/tools/perspective/DataMarketplace.json" "$repo_dir/tools/perspective/perspective.py" "$repo_dir/tools/perspective/HOME-ROLLOUT.md" "$stage/perspective/"
cp "$tools_dir/smoke.sh" "$stage/smoke.sh"
chmod +x "$stage/smoke.sh"
# the integration suite (audit D-17), for a disposable or staging instance: itest.sh finds its python files next to itself
cp "$tools_dir/itest.sh" "$stage/itest.sh"
chmod +x "$stage/itest.sh"
mkdir -p "$stage/itest"
cp "$tools_dir/itest/run.py" "$tools_dir/itest/itest_lib.py" "$stage/itest/"
(
	cd "$stage"
	: > SHA256SUMS
	find . -type f ! -name SHA256SUMS | sed 's|^\./||' | LC_ALL=C sort | while IFS= read -r file; do
		sha256 "$file" >> SHA256SUMS
	done
)
zip_file="$dist_dir/$name.zip"
rm -f "$zip_file"
(cd "$work" && zip -q -X -r "$zip_file" "$name")
(cd "$dist_dir" && sha256 "$name.zip" > "$name.zip.sha256")

printf '== done\n'
printf 'war: %s\nzip: %s\nsha256: %s\n' "$war_file" "$zip_file" "$dist_dir/$name.zip.sha256"
printf 'Not deployed anywhere: copy the war to a server by hand (docs/OPERATIONS.md).\n'
