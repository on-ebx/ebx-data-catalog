#!/usr/bin/env bash
# Compiles the module into target/classes with the jars of ebx-ps-fasttrack-server/lib (or the lib/ of a standard ON EBX, EBX_LIB_DIR) only (no Maven).
# Usage: ./build.sh            -> compiles into target/classes (Tomcat must be stopped, see README)
#        ./build.sh /tmp/out   -> compiles elsewhere (safe while Tomcat runs)
# Since 1.4.1 (audit X3-08) the module is compiled against the five jars it embeds (tools/embedded-jars.sha256: Jackson 2.18.12, SnakeYAML 2.3), which
# come FIRST on the classpath, before the Jackson 2.14.2 of the FastTrack server lib/. EBX_JAR_SOURCE_DIR must name the folder that holds them
# (checked against their SHA-256); without it the build REFUSES (CAT-BUILD-1) rather than fall back on 2.14.2: the code uses the read constraints of
# Jackson 2.15+ (JsonReadBounds), so a build against 2.14.2 would not compile, and a test run on 2.14.2 would prove nothing about what ships.
# Since 1.4.2 the copy of this script that install.sh leaves in a workspace (no tools/ next to it) compiles on the pinned jars install.sh put in WEB-INF/lib.
set -euo pipefail

module_dir="$(cd "$(dirname "$0")" && pwd)"
fasttrack_dir="$(cd "$module_dir/.." && pwd)"
server_lib="${EBX_LIB_DIR:-$fasttrack_dir/ebx-ps-fasttrack-server/lib}"
if [[ ! -d "$server_lib" && -d "$fasttrack_dir/../ebx-ps-fasttrack-server/lib" ]]; then
	server_lib="$fasttrack_dir/../ebx-ps-fasttrack-server/lib"
fi
out="${1:-$module_dir/target/classes}"

# audit X3-07: ebx-lib.jar (FastTrack's name) and ebx.jar (the standard distribution's) are the same jar: either is accepted
if [[ ! -f "$server_lib/ebx-lib.jar" && ! -f "$server_lib/ebx.jar" ]]; then
	printf 'Missing EBX runtime libraries: neither ebx-lib.jar (FastTrack) nor ebx.jar (standard ON EBX distribution) under %s (set EBX_LIB_DIR to the lib/ folder)\n' "$server_lib" >&2
	exit 2
fi

java_home="${JAVA_HOME:-}"
if [[ -z "$java_home" && -x /usr/libexec/java_home ]]; then
	java_home="$(/usr/libexec/java_home 2>/dev/null || true)"
fi
javac_bin="${java_home:+$java_home/bin/}javac"

sources=()
while IFS= read -r file; do
	sources+=("$file")
done < <(find "$module_dir/src/main/java" -name '*.java' -type f -print)

embed_script="$module_dir/../tools/embed_jars.sh"
if [[ -f "$embed_script" ]]; then
	# a checkout: the pinned jars are taken from EBX_JAR_SOURCE_DIR and checked against their SHA-256
	if [[ -z "${EBX_JAR_SOURCE_DIR:-}" ]]; then
		echo "CAT-BUILD-1: EBX_JAR_SOURCE_DIR is not set. The module compiles against the jars it embeds (Jackson 2.18.12, SnakeYAML 2.3: tools/embedded-jars.sha256), not against the Jackson 2.14.2 of $server_lib. Point it at a folder holding them (Maven Central coordinates and SHA-256 are in tools/embedded-jars.sha256)." >&2
		exit 2
	fi
	pinned="$(mktemp -d "${TMPDIR:-/tmp}/catalog-pinned.XXXXXX")"
	trap 'rm -rf "$pinned"' EXIT
	bash "$embed_script" "$EBX_JAR_SOURCE_DIR" "$pinned" >/dev/null
else
	# audit D3-02 / bilan gap 8 (1.4.2): the copy of this script that tools/install.sh leaves in a workspace has no tools/ next to it. The install has
	# already checked the five pinned jars against their SHA-256 and put them in WEB-INF/lib (the folder Tomcat reads): compile against those.
	pinned="$module_dir/src/main/webapp/WEB-INF/lib"
	missing=""
	for artifact in jackson-core jackson-databind jackson-annotations jackson-dataformat-yaml snakeyaml; do
		compgen -G "$pinned/$artifact-[0-9]*.jar" >/dev/null || missing="$missing $artifact"
	done
	if [[ -n "$missing" ]]; then
		echo "CAT-BUILD-2: no tools/ folder next to this script (an installed copy) and no pinned jar in $pinned for:$missing. Run tools/install.sh of the checkout (it puts the five pinned jars there), or build from the checkout with EBX_JAR_SOURCE_DIR set." >&2
		exit 2
	fi
fi

mkdir -p "$out"
"$javac_bin" --release 8 -encoding UTF-8 -nowarn -Xlint:none -cp "$pinned/*:$server_lib/*" -d "$out" "${sources[@]}"
if [[ -d "$module_dir/src/main/resources" ]]; then
	cp -R "$module_dir/src/main/resources/." "$out/"
fi
# Version stamp read by com.on.ebx.catalog.core.CatalogVersion (audit D-16): version, commit, build time from git.
# Absent when tools/version.sh is not next to the module (the module is then reported as "unknown").
version_script="$module_dir/../tools/version.sh"
if [[ -f "$version_script" ]]; then
	mkdir -p "$out/com/on/ebx/catalog"
	bash "$version_script" > "$out/com/on/ebx/catalog/version.properties"
fi
printf '%s classes -> %s\n' "$(find "$out" -name '*.class' | wc -l | tr -d ' ')" "$out"
