#!/usr/bin/env bash
# Audit D2-16: install.sh carries no workstation path and deploys from one checkout only (refusals happen before anything is copied).
# Audit D3-05: install.sh is executable, its Tomcat guard looks at the Tomcat of the TARGET workspace only, and it delivers all the module serves
# (classes, resources, schema, pages, help) into a fictitious workspace. Audit D3-02: a package/release version is refused from a modified tree.
# Nothing here touches a real workspace: every path is under a temporary folder.
set -uo pipefail
tools_dir="$(cd "$(dirname "$0")" && pwd)"
work="$(mktemp -d "${TMPDIR:-/tmp}/install-guard.XXXXXX")"
pids=()
trap 'for p in "${pids[@]:-}"; do [[ -n "$p" ]] && kill "$p" 2>/dev/null; done; rm -rf "$work"' EXIT
fail() { echo "FAIL: $*" >&2; exit 1; }
if grep -q '/Users/' "$tools_dir/install.sh"; then fail "install.sh still names a workstation path"; fi
out="$(env -u EBX_WORKSPACE bash "$tools_dir/install.sh" 2>&1)"; code=$?
[[ $code -eq 3 ]] || fail "no EBX_WORKSPACE must exit 3, got $code"
[[ "$out" == *CAT-INSTALL-1* ]] || fail "no EBX_WORKSPACE: message not coded: $out"
out="$(EBX_WORKSPACE="$work/missing" bash "$tools_dir/install.sh" 2>&1)"; code=$?
[[ $code -eq 3 ]] || fail "a missing workspace folder must exit 3, got $code"
mkdir -p "$work/ws"
printf 'source=/somewhere/else\ncommit=abc\n' > "$work/ws/.ebx-data-catalog-install-stamp"
out="$(EBX_WORKSPACE="$work/ws" bash "$tools_dir/install.sh" 2>&1)"; code=$?
[[ $code -eq 4 ]] || fail "a stamp of another checkout must exit 4, got $code"
[[ "$out" == *CAT-INSTALL-3* && "$out" == */somewhere/else* ]] || fail "stamp refusal: message must name the other source: $out"
out="$(EBX_INSTALL_TAKE_OVER=1 EBX_WORKSPACE="$work/ws" bash "$tools_dir/install.sh" "$work/none1" "$work/none2" 2>&1)"; code=$?
[[ $code -ne 3 && $code -ne 4 ]] || fail "EBX_INSTALL_TAKE_OVER=1 must pass the stamp guard, got $code"
printf 'source=%s\n' "$(cd "$tools_dir/.." && pwd -P)" > "$work/ws/.ebx-data-catalog-install-stamp"
out="$(EBX_WORKSPACE="$work/ws" bash "$tools_dir/install.sh" "$work/none1" "$work/none2" 2>&1)"; code=$?
[[ $code -ne 3 && $code -ne 4 ]] || fail "the same checkout must pass the stamp guard, got $code: $out"

# --- D3-05 (1): the script carries its execute bit (a fresh clone must be able to run it)
[[ -x "$tools_dir/install.sh" ]] || fail "install.sh is not executable"
if git -C "$tools_dir/.." rev-parse --git-dir >/dev/null 2>&1; then
	mode="$(git -C "$tools_dir/.." ls-files -s -- tools/install.sh | cut -c1-6)"
	[[ -z "$mode" || "$mode" == 100755 ]] || fail "install.sh is mode $mode in git, 100755 expected"
fi

# --- D3-05 (2): a fictitious workspace; the delivery and the Tomcat guard
repo="$(cd "$tools_dir/.." && pwd -P)"
ws="$work/ws2/ebx-ps-fasttrack"
mkdir -p "$ws/ebx-ps-fasttrack-server/conf/Catalina/localhost" "$work/classes/com/on/ebx/catalog" "$work/connclasses"
printf 'fake class\n' > "$work/classes/com/on/ebx/catalog/Marker.class"
printf 'version=test\ncommit=abc\n' > "$work/classes/com/on/ebx/catalog/version.properties"
printf 'fake connectors class\n' > "$work/connclasses/ConnMarker.class"
# stale content that the install must replace or remove
mkdir -p "$ws/ebx-data-catalog/src/main/webapp/WEB-INF/ebx/schemas" "$ws/ebx-data-catalog/target/classes"
printf 'OLD SCHEMA\n' > "$ws/ebx-data-catalog/src/main/webapp/WEB-INF/ebx/schemas/DataCatalog.xsd"
printf 'old\n' > "$ws/ebx-data-catalog/target/classes/Old.class"

# audit X3-08: the jars the install delivers. Fake jars with the NAMES of the real pin file and a pin file computed from them (the continuous integration has no real jar).
sum() { if command -v shasum >/dev/null 2>&1; then shasum -a 256 "$1" | cut -d' ' -f1; else sha256sum "$1" | cut -d' ' -f1; fi; }
mkdir -p "$work/jars"
: > "$work/pins.sha256"
real_names="$(grep -vE '^[[:space:]]*(#|$)' "$tools_dir/embedded-jars.sha256" | awk '{print $2}')"
[[ "$(printf '%s\n' "$real_names" | wc -l | tr -d ' ')" == "5" ]] || fail "the real pin file must list five jars"
for jar in $real_names; do
	printf 'fake %s\n' "$jar" > "$work/jars/$jar"
	printf '%s  %s\n' "$(sum "$work/jars/$jar")" "$jar" >> "$work/pins.sha256"
done
# without EBX_JAR_SOURCE_DIR: refused (exit 2, CAT-INSTALL-9) and nothing is written
out="$(env -u EBX_JAR_SOURCE_DIR EBX_PIN_FILE="$work/pins.sha256" EBX_WORKSPACE="$ws" bash "$tools_dir/install.sh" "" "$work/classes" 2>&1)"; code=$?
[[ $code -eq 2 && "$out" == *CAT-INSTALL-9* && "$(cat "$ws/ebx-data-catalog/src/main/webapp/WEB-INF/ebx/schemas/DataCatalog.xsd")" == "OLD SCHEMA" ]] || fail "no EBX_JAR_SOURCE_DIR must exit 2 / CAT-INSTALL-9 before writing, got $code: $out"
# against the REAL pin file the fake jars are refused (CAT-PACKAGE-4) and nothing is written: a jar that is not the pinned one never reaches the workspace
out="$(env -u EBX_PIN_FILE EBX_JAR_SOURCE_DIR="$work/jars" EBX_WORKSPACE="$ws" bash "$tools_dir/install.sh" "" "$work/classes" 2>&1)"; code=$?
[[ $code -eq 2 && "$out" == *CAT-PACKAGE-4* && "$out" == *CAT-INSTALL-9* && "$(cat "$ws/ebx-data-catalog/src/main/webapp/WEB-INF/ebx/schemas/DataCatalog.xsd")" == "OLD SCHEMA" && ! -e "$ws/ebx-data-catalog/src/main/webapp/WEB-INF/lib" ]] || fail "a jar that differs from the pin must refuse before writing, got $code: $out"
export EBX_JAR_SOURCE_DIR="$work/jars" EBX_PIN_FILE="$work/pins.sha256"

# a Tomcat of ANOTHER instance running on the machine does not stop the install...
bash -c 'sleep 120; :' sh org.apache.catalina.startup.Bootstrap "-Dcatalina.base=$work/ws-other/ebx-ps-fasttrack-server" start &
pids+=("$!"); disown "$!"
sleep 0.5
out="$(EBX_WORKSPACE="$ws" bash "$tools_dir/install.sh" "$work/connclasses" "$work/classes" 2>&1)"; code=$?
[[ $code -eq 0 ]] || fail "a Tomcat of another workspace must not block the install, got $code: $out"
# ... the Tomcat of THIS workspace does, and nothing is written
rm -rf "$ws/ebx-data-catalog" "$ws/ebx-connectors" "$ws/.ebx-data-catalog-install-stamp"
bash -c 'sleep 120; :' sh org.apache.catalina.startup.Bootstrap "-Dcatalina.base=$ws/ebx-ps-fasttrack-server" start &
pids+=("$!"); disown "$!"
sleep 0.5
out="$(EBX_WORKSPACE="$ws" bash "$tools_dir/install.sh" "$work/connclasses" "$work/classes" 2>&1)"; code=$?
[[ $code -eq 1 && "$out" == *CAT-INSTALL-5* ]] || fail "the Tomcat of the target workspace must refuse with exit 1 / CAT-INSTALL-5, got $code: $out"
[[ ! -e "$ws/ebx-data-catalog" ]] || fail "a refused install wrote into the workspace"
kill "${pids[1]}" 2>/dev/null; wait "${pids[1]}" 2>/dev/null
sleep 0.3

# the delivery (no ebx-connectors argument: ebx-connectors stays untouched)
mkdir -p "$ws/ebx-data-catalog/src/main/webapp/WEB-INF/ebx/schemas" "$ws/ebx-data-catalog/target/classes"
printf 'OLD SCHEMA\n' > "$ws/ebx-data-catalog/src/main/webapp/WEB-INF/ebx/schemas/DataCatalog.xsd"
printf 'old\n' > "$ws/ebx-data-catalog/target/classes/Old.class"
out="$(EBX_WORKSPACE="$ws" bash "$tools_dir/install.sh" "" "$work/classes" 2>&1)"; code=$?
[[ $code -eq 0 ]] || fail "install into a fictitious workspace failed ($code): $out"
mod="$ws/ebx-data-catalog"
cmp -s "$repo/ebx-data-catalog/src/main/webapp/WEB-INF/ebx/schemas/DataCatalog.xsd" "$mod/src/main/webapp/WEB-INF/ebx/schemas/DataCatalog.xsd" || fail "the XSD was not delivered (the old one is still there)"
cmp -s "$repo/ebx-data-catalog/src/main/webapp/WEB-INF/web.xml" "$mod/src/main/webapp/WEB-INF/web.xml" || fail "web.xml was not delivered"
for page in radial-lineage.html attribute-lineage.html; do
	cmp -s "$repo/ebx-data-catalog/src/main/webapp/www/common/$page" "$mod/src/main/webapp/www/common/$page" || fail "page $page was not delivered"
done
[[ -d "$repo/ebx-data-catalog/src/main/webapp/www/common/help" ]] && { diff -rq "$repo/ebx-data-catalog/src/main/webapp/www/common/help" "$mod/src/main/webapp/www/common/help" >/dev/null || fail "the help pages were not delivered"; }
diff -rq "$repo/ebx-data-catalog/src/main/java" "$mod/src/main/java" >/dev/null || fail "the Java sources (rebuilt by Eclipse at each start) were not delivered"
diff -rq "$repo/ebx-data-catalog/src/main/resources" "$mod/src/main/resources" >/dev/null || fail "src/main/resources was not delivered"
[[ -f "$mod/target/classes/com/on/ebx/catalog/Marker.class" && -f "$mod/target/classes/com/on/ebx/catalog/version.properties" ]] || fail "the classes were not delivered"
[[ ! -e "$mod/target/classes/Old.class" ]] || fail "a stale class survived (--delete)"
[[ ! -e "$ws/ebx-connectors" ]] || fail "ebx-connectors was touched without a first argument"
[[ -f "$ws/ebx-ps-fasttrack-server/conf/Catalina/localhost/ebx-data-catalog.xml" ]] || fail "the Tomcat context was not declared"
grep -q "^source=$repo\$" "$ws/.ebx-data-catalog-install-stamp" || fail "the stamp does not name this checkout"
[[ ! -e "$mod/.classpath" ]] || fail "a workspace without .classpath got one created"
grep -q 'no .*\.classpath' <<<"$out" || fail "the missing .classpath is not said: $out"
lib="$mod/src/main/webapp/WEB-INF/lib"
for jar in $real_names; do cmp -s "$work/jars/$jar" "$lib/$jar" || fail "pinned jar $jar was not delivered into WEB-INF/lib"; done
[[ "$(ls "$lib" | wc -l | tr -d ' ')" == "5" ]] || fail "a fresh workspace must get exactly the five pinned jars: $(ls "$lib")"
# bilan gap 8 (1.4.2): the copy of build.sh that the install left in the workspace (no tools/ beside it) compiles on its own, on the pinned jars of WEB-INF/lib.
# A stand-in javac records its class path: the point is which jars the installed script chooses, not the compilation itself.
mkdir -p "$work/fakejdk/bin" "$work/fakelib"
cat > "$work/fakejdk/bin/javac" <<'SH'
#!/usr/bin/env bash
while [[ $# -gt 0 ]]; do
	case "$1" in -cp) printf '%s\n' "$2" > "$FAKE_JAVAC_CP"; shift 2;; -d) mkdir -p "$2"; : > "$2/Compiled.class"; shift 2;; *) shift;; esac
done
SH
chmod +x "$work/fakejdk/bin/javac"
: > "$work/fakelib/ebx-lib.jar"
[[ ! -e "$ws/tools" ]] || fail "the fictitious workspace must have no tools/ folder for this check"
out="$(env -u EBX_JAR_SOURCE_DIR JAVA_HOME="$work/fakejdk" EBX_LIB_DIR="$work/fakelib" FAKE_JAVAC_CP="$work/javac.cp" bash "$mod/build.sh" "$work/ws-build" 2>&1)"; code=$?
[[ $code -eq 0 && -f "$work/ws-build/Compiled.class" ]] || fail "the installed build.sh must compile on its own from the pinned jars (got $code): $out"
grep -q "$lib/\*" "$work/javac.cp" || fail "the installed build.sh did not put WEB-INF/lib on the class path: $(cat "$work/javac.cp")"
[[ "$(cut -d: -f1 "$work/javac.cp")" == "$lib/*" ]] || fail "the pinned jars must come BEFORE the server lib/: $(cat "$work/javac.cp")"
# without the pinned jars in WEB-INF/lib it refuses with a coded message, not a cryptic 'No such file'
mv "$lib" "$lib.away"; mkdir -p "$lib"
out="$(env -u EBX_JAR_SOURCE_DIR JAVA_HOME="$work/fakejdk" EBX_LIB_DIR="$work/fakelib" FAKE_JAVAC_CP="$work/javac2.cp" bash "$mod/build.sh" "$work/ws-build2" 2>&1)"; code=$?
rmdir "$lib" 2>/dev/null || rm -rf "$lib"; mv "$lib.away" "$lib"
[[ $code -eq 2 && "$out" == *CAT-BUILD-2* ]] || fail "an installed build.sh without the pinned jars must refuse with CAT-BUILD-2, got $code: $out"
# an existing WEB-INF/lib: another version of a pinned artifact is replaced, a jar already right stays, a missing one is added, an unknown jar is never touched and is named
old_core="jackson-core-2.14.2.jar"; old_yaml="snakeyaml-1.33.jar"
right="$(printf '%s\n' "$real_names" | grep '^jackson-annotations-')"
yaml_name="$(printf '%s\n' "$real_names" | grep '^jackson-dataformat-yaml-')"
rm -f "$lib"/*.jar
printf 'old core\n' > "$lib/$old_core"; printf 'old yaml\n' > "$lib/$old_yaml"; printf 'old databind\n' > "$lib/jackson-databind-2.14.2.jar"
printf 'my extra\n' > "$lib/my-extra-1.0.jar"; printf 'asl\n' > "$lib/jackson-core-asl-1.9.13.jar"; printf 'sources\n' > "$lib/jackson-core-2.14.2-sources.jar"
cp "$work/jars/$right" "$lib/$right"
rm -f "$lib/$yaml_name"
out="$(EBX_WORKSPACE="$ws" bash "$tools_dir/install.sh" "" "$work/classes" 2>&1)"; code=$?
[[ $code -eq 0 ]] || fail "install over an existing WEB-INF/lib failed ($code): $out"
for jar in $real_names; do cmp -s "$work/jars/$jar" "$lib/$jar" || fail "pinned jar $jar is not the pinned one after the install"; done
[[ ! -e "$lib/$old_core" && ! -e "$lib/$old_yaml" && ! -e "$lib/jackson-databind-2.14.2.jar" ]] || fail "another version of a pinned artifact survived: $(ls "$lib")"
[[ "$(cat "$lib/my-extra-1.0.jar")" == "my extra" && "$(cat "$lib/jackson-core-asl-1.9.13.jar")" == "asl" && "$(cat "$lib/jackson-core-2.14.2-sources.jar")" == "sources" ]] || fail "a jar the script does not know was touched"
[[ "$out" == *"replaced $old_core"* && "$out" == *"replaced $old_yaml"* ]] || fail "the replaced versions are not named: $out"
[[ "$out" == *"$right already there"* && "$out" == *"$yaml_name installed"* ]] || fail "installed / already-there jars are not named: $out"
[[ "$out" == *"left alone"* && "$out" == *my-extra-1.0.jar* && "$out" == *jackson-core-asl-1.9.13.jar* && "$out" == *jackson-core-2.14.2-sources.jar* ]] || fail "unknown jars are not named as left alone: $out"
# a second run changes nothing
out="$(EBX_WORKSPACE="$ws" bash "$tools_dir/install.sh" "" "$work/classes" 2>&1)"; code=$?
[[ $code -eq 0 && "$out" != *"installed,"* && "$out" == *"already there"* && "$(grep -c 'already there' <<<"$out")" == "5" ]] || fail "a second install must find the five jars already there, got $code: $out"
# the Eclipse project of the workspace (.classpath): the pinned jars come BEFORE the server project, an old lib entry goes, the others stay, a backup is kept, a second pass changes nothing
cat > "$mod/.classpath" <<'XML'
<?xml version="1.0" encoding="UTF-8"?>
<classpath>
	<classpathentry kind="src" output="target/classes" path="src/main/java"/>
	<classpathentry kind="con" path="org.eclipse.jdt.launching.JRE_CONTAINER"/>
	<classpathentry kind="lib" path="src/main/webapp/WEB-INF/lib/jackson-core-2.14.2.jar"/>
	<classpathentry kind="lib" path="src/main/webapp/WEB-INF/lib/my-extra-1.0.jar"/>
	<classpathentry combineaccessrules="false" kind="src" path="/ebx-ps-fasttrack-server"/>
	<classpathentry kind="output" path="target/classes"/>
</classpath>
XML
cp "$mod/.classpath" "$work/classpath.original"
out="$(EBX_WORKSPACE="$ws" bash "$tools_dir/install.sh" "" "$work/classes" 2>&1)"; code=$?
[[ $code -eq 0 && "$out" == *"classpath:"*amended*"jackson-core-2.14.2.jar"* ]] || fail "the .classpath amendment is not reported with the removed version ($code): $out"
server_line="$(grep -n '/ebx-ps-fasttrack-server' "$mod/.classpath" | head -1 | cut -d: -f1)"
for jar in $real_names; do
	line="$(grep -n "WEB-INF/lib/$jar\"" "$mod/.classpath" | head -1 | cut -d: -f1)"
	[[ -n "$line" && "$line" -lt "$server_line" ]] || fail ".classpath: $jar is not listed before the server project"
done
[[ "$(grep -c 'kind="lib"' "$mod/.classpath")" == "6" ]] || fail ".classpath: expected the five pinned entries plus the unknown my-extra: $(cat "$mod/.classpath")"
grep -q 'jackson-core-2.14.2.jar' "$mod/.classpath" && fail ".classpath: the entry of the old version stayed"
grep -q 'my-extra-1.0.jar' "$mod/.classpath" || fail ".classpath: an entry the script does not know was removed"
grep -q 'JRE_CONTAINER' "$mod/.classpath" && grep -q 'kind="output"' "$mod/.classpath" || fail ".classpath: another entry was touched"
backup="$(ls "$mod"/.classpath.bak-* 2>/dev/null)"
[[ -n "$backup" && "$(ls "$mod"/.classpath.bak-* | wc -l | tr -d ' ')" == "1" ]] && cmp -s "$backup" "$work/classpath.original" || fail ".classpath: no backup of the original file"
cp "$mod/.classpath" "$work/classpath.after"
out="$(EBX_WORKSPACE="$ws" bash "$tools_dir/install.sh" "" "$work/classes" 2>&1)"; code=$?
[[ $code -eq 0 && "$out" == *"already lists"* ]] || fail "a second pass must report the .classpath as already right ($code): $out"
cmp -s "$mod/.classpath" "$work/classpath.after" || fail "a second pass changed the .classpath"
[[ "$(ls "$mod"/.classpath.bak-* | wc -l | tr -d ' ')" == "1" ]] || fail "a second pass changed the number of .classpath backups: $(ls -a "$mod")"
rm -f "$mod/.classpath" "$mod"/.classpath.bak-*
rm -f "$lib"/my-extra-1.0.jar "$lib"/jackson-core-asl-1.9.13.jar "$lib"/jackson-core-2.14.2-sources.jar
# with the first argument, ebx-connectors classes are installed (and only then)
out="$(EBX_WORKSPACE="$ws" bash "$tools_dir/install.sh" "$work/connclasses" "$work/classes" 2>&1)"; code=$?
[[ $code -eq 0 && -f "$ws/ebx-connectors/target/classes/ConnMarker.class" ]] || fail "the connectors classes asked for were not installed ($code): $out"
# a uncommitted tree is installed but says so in clear (when this checkout is itself modified; the scratch repo below proves the other half)

# --- D3-02: a release version / a package comes from a clean commit only
# The package.sh calls below each set exactly the variable they test and clear the other one: the continuous integration runs this suite with EBX_SKIP_JAVA=1 when it has
# no ON EBX jar, and package.sh refuses that variable (CAT-PACKAGE-2) before it looks at the tree, which is not what these two cases test.
scratch="$work/repo"
mkdir -p "$scratch/tools" "$scratch/ebx-data-catalog"
cp "$tools_dir/version.sh" "$tools_dir/package.sh" "$scratch/tools/"
printf 'x\n' > "$scratch/ebx-data-catalog/file.txt"
git -C "$scratch" init -q && git -C "$scratch" add -A && git -C "$scratch" -c user.name=t -c user.email=t@t commit -q -m init || fail "scratch repository"
v="$(bash "$scratch/tools/version.sh" release 2>&1)"; code=$?
[[ $code -eq 0 && "$v" == 0.0.0-* && "$v" != *dirty* ]] || fail "a clean tree must give a release version, got $code: $v"
printf 'changed\n' >> "$scratch/ebx-data-catalog/file.txt"
v="$(bash "$scratch/tools/version.sh" release 2>&1)"; code=$?
[[ $code -eq 1 && "$v" == *CAT-VERSION-1* ]] || fail "a modified tree must refuse a release version (CAT-VERSION-1), got $code: $v"
out="$(env -u EBX_SKIP_JAVA -u ALLOW_DIRTY bash "$scratch/tools/package.sh" 2>&1)"; code=$?
[[ $code -eq 1 && "$out" == *CAT-VERSION-1* && ! -e "$scratch/dist" ]] || fail "package.sh must refuse a modified tree before building anything, got $code: $out"
git -C "$scratch" checkout -q -- . && printf 'new\n' > "$scratch/ebx-data-catalog/untracked.txt"
out="$(env -u EBX_SKIP_JAVA -u ALLOW_DIRTY bash "$scratch/tools/package.sh" 2>&1)"; code=$?
[[ $code -eq 1 && "$out" == *CAT-VERSION-1* ]] || fail "package.sh must refuse an untracked file too, got $code: $out"
rm -f "$scratch/ebx-data-catalog/untracked.txt"
out="$(env -u EBX_SKIP_JAVA ALLOW_DIRTY=1 bash "$scratch/tools/package.sh" 2>&1)"; code=$?
[[ $code -eq 1 && "$out" == *CAT-PACKAGE-1* ]] || fail "ALLOW_DIRTY must no longer be honoured, got $code: $out"
out="$(env -u ALLOW_DIRTY EBX_SKIP_JAVA=1 bash "$scratch/tools/package.sh" 2>&1)"; code=$?
[[ $code -eq 1 && "$out" == *CAT-PACKAGE-2* ]] || fail "a partial gate (EBX_SKIP_JAVA=1) must refuse a package, got $code: $out"

# audit X3-08: the package needs the folder of the pinned jars (checked before the long gate)
out="$(env -u EBX_SKIP_JAVA -u ALLOW_DIRTY -u EBX_JAR_SOURCE_DIR bash "$scratch/tools/package.sh" 2>&1)"; code=$?
[[ $code -eq 1 && "$out" == *CAT-PACKAGE-7* ]] || fail "package.sh without EBX_JAR_SOURCE_DIR must refuse with CAT-PACKAGE-7, got $code: $out"

echo "PASS: install.sh guards (EBX_WORKSPACE required, one deploy source, target-workspace Tomcat guard, schema/pages/help/classes delivered, the five pinned jars delivered into WEB-INF/lib: added, replaced, unknown ones left alone and named) and the clean-commit and jar-folder rules of package.sh"
