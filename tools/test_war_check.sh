#!/usr/bin/env bash
# Tests of the war delivery helpers (audit X3-07): tools/check_war_selfcontained.sh and tools/embed_jars.sh, on tiny fixtures built here.
# Offline; needs a JDK (javac, jar, jdeps). Fails with the first wrong answer.
set -euo pipefail
# the cases below decide for themselves which providers the check sees
unset EBX_STANDARD_JAR CATALINA_LIB_DIR
tools_dir="$(cd "$(dirname "$0")" && pwd)"
java_home="${JAVA_HOME:-}"
if [[ -z "$java_home" && -x /usr/libexec/java_home ]]; then java_home="$(/usr/libexec/java_home 2>/dev/null || true)"; fi
javac_bin="${java_home:+$java_home/bin/}javac"
jar_bin="${java_home:+$java_home/bin/}jar"
work="$(mktemp -d "${TMPDIR:-/tmp}/catalog-warcheck-test.XXXXXX")"
trap 'rm -rf "$work"' EXIT
fail() { echo "FAIL: $*" >&2; exit 1; }

# a class (app.A) that needs another one (dep.B) that the war may or may not hold, and one that needs a package ON EBX provides
mkdir -p "$work/src/app" "$work/src/dep" "$work/src/com/orchestranetworks/stub"
cat > "$work/src/dep/B.java" <<'JAVA'
package dep;
public class B { public static String hello() { return "hi"; } }
JAVA
cat > "$work/src/app/A.java" <<'JAVA'
package app;
public class A { public String run() { return dep.B.hello(); } }
JAVA
"$javac_bin" --release 8 -nowarn -d "$work/classes-all" "$work/src/dep/B.java" "$work/src/app/A.java" 2>/dev/null
"$javac_bin" --release 8 -nowarn -d "$work/classes-a" -cp "$work/classes-all" "$work/src/app/A.java" 2>/dev/null

# 1. A references dep.B and the war has no B: the check must fail (exit 1, CAT-WAR-1) and name the class
mkdir -p "$work/war-missing/WEB-INF/classes"
cp -R "$work/classes-a/." "$work/war-missing/WEB-INF/classes/"
if bash "$tools_dir/check_war_selfcontained.sh" "$work/war-missing" > "$work/out1.txt" 2>&1; then fail "a war missing dep.B passed the self-sufficiency check"; fi
grep -q 'CAT-WAR-1' "$work/out1.txt" || fail "no CAT-WAR-1 code for a missing class: $(cat "$work/out1.txt")"
grep -q 'dep.B' "$work/out1.txt" || fail "the missing class dep.B is not named: $(cat "$work/out1.txt")"

# 2. B in the war's own classes: pass
mkdir -p "$work/war-classes/WEB-INF/classes"
cp -R "$work/classes-all/." "$work/war-classes/WEB-INF/classes/"
bash "$tools_dir/check_war_selfcontained.sh" "$work/war-classes" > "$work/out2.txt" 2>&1 || fail "a self-sufficient war was refused: $(cat "$work/out2.txt")"

# 3. B in a jar of WEB-INF/lib, and the war given as a .war file: pass
mkdir -p "$work/war-jar/WEB-INF/classes" "$work/war-jar/WEB-INF/lib" "$work/classes-b"
cp -R "$work/classes-a/." "$work/war-jar/WEB-INF/classes/"
mkdir -p "$work/classes-b/dep" && cp "$work/classes-all/dep/B.class" "$work/classes-b/dep/"
"$jar_bin" cf "$work/war-jar/WEB-INF/lib/dep.jar" -C "$work/classes-b" .
(cd "$work/war-jar" && "$jar_bin" cf "$work/test.war" .)
bash "$tools_dir/check_war_selfcontained.sh" "$work/test.war" > "$work/out3.txt" 2>&1 || fail "a war with the class in WEB-INF/lib was refused: $(cat "$work/out3.txt")"

# a war given by a relative path
(cd "$work" && bash "$tools_dir/check_war_selfcontained.sh" test.war > "$work/out3b.txt" 2>&1) || fail "a war given by a relative path was refused: $(cat "$work/out3b.txt")"

# 4. a class that ON EBX provides is found in EBX_STANDARD_JAR (class by class), and a lookalike that the jar does not hold is not
mkdir -p "$work/ebxsrc/com/orchestranetworks/stub" "$work/ebxjar"
cat > "$work/ebxsrc/com/orchestranetworks/stub/Known.java" <<'JAVA'
package com.orchestranetworks.stub;
public class Known { }
JAVA
"$javac_bin" --release 8 -nowarn -d "$work/ebxjar" "$work/ebxsrc/com/orchestranetworks/stub/Known.java"
"$jar_bin" cf "$work/ebx.jar" -C "$work/ebxjar" .
cat > "$work/src/app/C.java" <<'JAVA'
package app;
public class C { public Object run() { return new com.orchestranetworks.stub.Known(); } }
JAVA
"$javac_bin" --release 8 -nowarn -d "$work/classes-c" -cp "$work/ebx.jar" "$work/src/app/C.java"
mkdir -p "$work/war-ebx/WEB-INF/classes" && cp -R "$work/classes-c/." "$work/war-ebx/WEB-INF/classes/"
EBX_STANDARD_JAR="$work/ebx.jar" bash "$tools_dir/check_war_selfcontained.sh" "$work/war-ebx" > "$work/out4.txt" 2>&1 || fail "a class held by EBX_STANDARD_JAR was refused: $(cat "$work/out4.txt")"
# same war, an ebx.jar that lacks Known: refused although the package prefix is ON EBX's
"$jar_bin" cf "$work/ebx-empty.jar" -C "$work/classes-b" .
if EBX_STANDARD_JAR="$work/ebx-empty.jar" bash "$tools_dir/check_war_selfcontained.sh" "$work/war-ebx" > "$work/out5.txt" 2>&1; then fail "a class absent from EBX_STANDARD_JAR passed"; fi
# without the jar the prefix list answers, and says so
bash "$tools_dir/check_war_selfcontained.sh" "$work/war-ebx" > "$work/out6.txt" 2>&1 || fail "the prefix fallback refused an ON EBX package: $(cat "$work/out6.txt")"
grep -q 'by package name only' "$work/out6.txt" || fail "the prefix fallback did not say it is a package-name check"

# 5. embed_jars.sh: pinned jars are copied under their versioned name; a missing or a different jar refuses with a coded message
mkdir -p "$work/jars"
printf 'one' > "$work/jars/x-lib.jar"
printf 'two' > "$work/jars/y-lib-1.2.jar"
sum() { if command -v shasum >/dev/null 2>&1; then shasum -a 256 "$1" | cut -d' ' -f1; else sha256sum "$1" | cut -d' ' -f1; fi; }
printf '%s  x-lib-1.0.jar\n%s  y-lib-1.2.jar\n' "$(sum "$work/jars/x-lib.jar")" "$(sum "$work/jars/y-lib-1.2.jar")" > "$work/pins.sha256"
bash "$tools_dir/embed_jars.sh" "$work/jars" "$work/dest" "$work/pins.sha256" > "$work/out7.txt" 2>&1 || fail "embed_jars.sh refused matching jars: $(cat "$work/out7.txt")"
[[ -f "$work/dest/x-lib-1.0.jar" && -f "$work/dest/y-lib-1.2.jar" ]] || fail "embed_jars.sh did not write the versioned names"
printf 'changed' > "$work/jars/x-lib.jar"
if bash "$tools_dir/embed_jars.sh" "$work/jars" "$work/dest2" "$work/pins.sha256" > "$work/out8.txt" 2>&1; then fail "embed_jars.sh accepted a jar whose hash differs"; fi
grep -q 'CAT-PACKAGE-4' "$work/out8.txt" || fail "no CAT-PACKAGE-4 for a different jar: $(cat "$work/out8.txt")"
rm "$work/jars/x-lib.jar"
if bash "$tools_dir/embed_jars.sh" "$work/jars" "$work/dest3" "$work/pins.sha256" > "$work/out9.txt" 2>&1; then fail "embed_jars.sh accepted a missing jar"; fi
grep -q 'CAT-PACKAGE-3' "$work/out9.txt" || fail "no CAT-PACKAGE-3 for a missing jar: $(cat "$work/out9.txt")"

# 6. the real pin file lists five jars with a 64-hex hash and the Maven coordinates each (audit X3-08: tools/deps_check.sh asks OSV about them), and
#    pins no Jackson 2.14.x, no SnakeYAML 1.x
[[ "$(grep -cE '^[0-9a-f]{64}  [A-Za-z0-9._-]+\.jar  [A-Za-z0-9._-]+:[A-Za-z0-9._-]+:[0-9][A-Za-z0-9._-]*$' "$tools_dir/embedded-jars.sha256")" == "5" ]] || fail "tools/embedded-jars.sha256 is not five 'hash  name.jar  group:artifact:version' lines"
if grep -vE '^#' "$tools_dir/embedded-jars.sha256" | grep -qE 'jackson-[a-z-]+-2\.14|snakeyaml-1\.'; then fail "tools/embedded-jars.sha256 pins a Jackson 2.14.x or a SnakeYAML 1.x (audit X3-08)"; fi
# the missing-jar message names where to find the jar (Maven Central, coordinates, hash) now that the server lib/ is no source
mkdir -p "$work/emptysrc"
if bash "$tools_dir/embed_jars.sh" "$work/emptysrc" "$work/dest4" > "$work/out10.txt" 2>&1; then fail "embed_jars.sh accepted an empty source"; fi
grep -q 'repo1.maven.org' "$work/out10.txt" && grep -q 'com.fasterxml.jackson.core:jackson-core:2.18.12' "$work/out10.txt" || fail "CAT-PACKAGE-3 does not say where to find the jar: $(cat "$work/out10.txt")"
printf 'PASS: war self-sufficiency check and jar pinning (9 cases).\n'
