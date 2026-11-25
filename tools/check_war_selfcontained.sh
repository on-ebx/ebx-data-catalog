#!/usr/bin/env bash
# Self-sufficiency check of a war (audit X3-07): every class referenced by the classes and the jars of the war must be found
#   1. in the war itself (WEB-INF/classes, WEB-INF/lib/*.jar),
#   2. in the JDK,
#   3. in what ON EBX provides: the jar named by EBX_STANDARD_JAR (the standard distribution's ebx.jar, the same jar that FastTrack
#      calls ebx-lib.jar) - or, without it, the packages ON EBX is known to provide (EBX_PROVIDED_PREFIXES below), and the check SAYS so,
#   4. in Tomcat: the jars of CATALINA_LIB_DIR - or, without it, the prefixes TOMCAT_PROVIDED_PREFIXES, and it says so.
# Usage: tools/check_war_selfcontained.sh <war file | exploded war folder>
# Exit 0: nothing missing. Exit 1 (CAT-WAR-1): classes missing, listed with the class that needs them. Exit 2: usage or tool missing.
# It reads class references only (jdeps): a class loaded by name from a string is not seen.
set -euo pipefail

# no exclusion list beyond what ON EBX and Tomcat document as theirs
EBX_PROVIDED_PREFIXES="com.orchestranetworks. com.onwbp. jakarta.ws.rs."
TOMCAT_PROVIDED_PREFIXES="jakarta.servlet. jakarta.el. jakarta.websocket. jakarta.annotation."

target="${1:-}"
[[ -n "$target" && -e "$target" ]] || { echo "CAT-WAR-2: usage: check_war_selfcontained.sh <war file | exploded war folder>" >&2; exit 2; }
java_home="${JAVA_HOME:-}"
if [[ -z "$java_home" && -x /usr/libexec/java_home ]]; then java_home="$(/usr/libexec/java_home 2>/dev/null || true)"; fi
jdeps_bin="${java_home:+$java_home/bin/}jdeps"
jar_bin="${java_home:+$java_home/bin/}jar"
command -v "$jdeps_bin" >/dev/null 2>&1 || { echo "CAT-WAR-2: jdeps (JDK) not found." >&2; exit 2; }

work="$(mktemp -d "${TMPDIR:-/tmp}/catalog-warcheck.XXXXXX")"
trap 'rm -rf "$work"' EXIT
if [[ -d "$target" ]]; then
	root="$target"
else
	root="$work/war"
	mkdir -p "$root"
	war_abs="$(cd "$(dirname "$target")" && pwd)/$(basename "$target")"
	(cd "$root" && "$jar_bin" xf "$war_abs")
fi
[[ -d "$root/WEB-INF/classes" ]] || { echo "CAT-WAR-2: '$target' has no WEB-INF/classes." >&2; exit 2; }
jars=()
if [[ -d "$root/WEB-INF/lib" ]]; then
	while IFS= read -r j; do jars+=("$j"); done < <(find "$root/WEB-INF/lib" -name '*.jar' -type f | LC_ALL=C sort)
fi

# classes of the provided jars, as a sorted list of dotted names (inner classes keep their $)
provided="$work/provided.txt"
: > "$provided"
ebx_mode="prefixes ($EBX_PROVIDED_PREFIXES)"
tomcat_mode="prefixes ($TOMCAT_PROVIDED_PREFIXES)"
# a jar with no class (Tomcat's i18n jars) is not an error: grep finds nothing
list_jar() { { "$jar_bin" tf "$1" | grep '\.class$' | grep -v '^META-INF/' || true; } | sed 's|\.class$||; s|/|.|g' >> "$provided"; }
if [[ -n "${EBX_STANDARD_JAR:-}" ]]; then
	[[ -f "$EBX_STANDARD_JAR" ]] || { echo "CAT-WAR-2: EBX_STANDARD_JAR '$EBX_STANDARD_JAR' is not a file." >&2; exit 2; }
	list_jar "$EBX_STANDARD_JAR"
	ebx_mode="the classes of $(basename "$EBX_STANDARD_JAR")"
fi
if [[ -n "${CATALINA_LIB_DIR:-}" ]]; then
	[[ -d "$CATALINA_LIB_DIR" ]] || { echo "CAT-WAR-2: CATALINA_LIB_DIR '$CATALINA_LIB_DIR' is not a folder." >&2; exit 2; }
	for j in "$CATALINA_LIB_DIR"/*.jar; do list_jar "$j"; done
	tomcat_mode="the classes of the jars in $CATALINA_LIB_DIR"
fi
LC_ALL=C sort -u "$provided" -o "$provided"

printf 'war check: %s\n  jars in the war: %s\n  ON EBX provides: %s\n  Tomcat provides: %s\n' "$target" "${#jars[@]}" "$ebx_mode" "$tomcat_mode"
[[ -n "${EBX_STANDARD_JAR:-}" ]] || echo "  NOTE: EBX_STANDARD_JAR not set: classes of ON EBX are accepted by package name only; set it to the standard ebx.jar for a class-by-class check."
[[ -n "${CATALINA_LIB_DIR:-}" ]] || echo "  NOTE: CATALINA_LIB_DIR not set: servlet classes are accepted by package name only."

refs="$work/refs.txt"
"$jdeps_bin" -verbose:class --multi-release base "$root/WEB-INF/classes" ${jars[@]+"${jars[@]}"} > "$refs" 2>&1 || { echo "CAT-WAR-2: jdeps failed:" >&2; tail -20 "$refs" >&2; exit 2; }

missing="$work/missing.txt"
awk -v pe="$EBX_PROVIDED_PREFIXES" -v pt="$TOMCAT_PROVIDED_PREFIXES" -v usejar="${EBX_STANDARD_JAR:+1}" -v usetc="${CATALINA_LIB_DIR:+1}" -v provided="$provided" '
BEGIN {
	if (usejar != "" || usetc != "") { while ((getline line < provided) > 0) have[line] = 1 }
	n = split(pe, ae, " "); m = split(pt, at, " ")
}
function starts(s, p) { return substr(s, 1, length(p)) == p }
$NF == "found" && $(NF-1) == "not" && $(NF-2) != "->" {
	src = $1; dst = $3
	if (dst in have) next
	if (usejar == "") { for (i = 1; i <= n; i++) if (starts(dst, ae[i])) next }
	if (usetc == "") { for (i = 1; i <= m; i++) if (starts(dst, at[i])) next }
	print dst "\t" src
}' "$refs" | LC_ALL=C sort -u > "$missing"

cut -f1 "$missing" | LC_ALL=C sort -u > "$work/missing-classes.txt"
count="$(wc -l < "$work/missing-classes.txt" | tr -d ' ')"
if [[ "$count" == "0" ]]; then
	echo "PASS: no class referenced by the war is missing (checked with jdeps)."
	exit 0
fi
echo "CAT-WAR-1: $count class(es) referenced by the war are in neither the war, the JDK, ON EBX nor Tomcat:" >&2
# per package, with one example of the class that needs it
awk -F'\t' '!seen[$1]++ { c = $1; sub(/\.[^.]*$/, "", c); pk[c]++; if (!(c in ex)) ex[c] = $1 " (needed by " $2 ")" } END { for (k in pk) printf "  %-48s %3d class(es), e.g. %s\n", k, pk[k], ex[k] }' "$missing" | LC_ALL=C sort >&2
echo "Embed the jar that holds them in WEB-INF/lib (pinned in tools/embedded-jars.sha256), or name them as a prerequisite in docs/OPERATIONS.md section 2.6 - never hide them." >&2
exit 1
