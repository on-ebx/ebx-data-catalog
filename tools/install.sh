#!/usr/bin/env bash
# Installs this checkout of the data catalog into an Eclipse workspace: sources, web application (XSD, pages, help), classes, resources.
# RUN ONLY WHILE THE TOMCAT OF THAT WORKSPACE IS STOPPED: a class replaced under a running Tomcat gives NoSuchMethodError
# on already-loaded classes, and a context touched during a boot can freeze it (CLAUDE.md sec 10). Redirect the output to a file, never pipe it into head.
# Usage: EBX_WORKSPACE=<.../Workspace/ebx-ps-fasttrack> tools/install.sh [connectors-classes-dir [catalog-classes-dir]]
#   connectors-classes-dir  optional: classes of ebx-connectors compiled elsewhere, copied into <workspace>/ebx-connectors/target/classes.
#                           Without it ebx-connectors is NOT touched (audit D3-05: this script installs the data catalog).
#   catalog-classes-dir     optional: classes of the catalog that were compiled elsewhere (an offline test uses it). Without it the
#                           script compiles THIS checkout with the jars of the workspace, so the version stamp (version.properties)
#                           names the commit that is installed.
# What it delivers (audit D3-05, all of what the module serves):
#   <workspace>/ebx-data-catalog/                      the module sources, docs, build.sh (the Eclipse builder recompiles target/classes from them
#                                                      at every Tomcat start, so they must be the installed ones), minus .project/.classpath/.settings/target
#   <workspace>/ebx-data-catalog/src/main/webapp/      DataCatalog.xsd (WEB-INF/ebx/schemas), web.xml, the pages and the help pages (www/common)
#   <workspace>/ebx-data-catalog/target/classes/       the classes, the message bundles and scripts (src/main/resources), version.properties
#   <workspace>/ebx-ps-fasttrack-server/conf/Catalina/localhost/ebx-data-catalog.xml   declared only when it does not exist
#   <workspace>/ebx-data-catalog/src/main/webapp/WEB-INF/lib/   (audit X3-08, 1.4.1) the five jars of tools/embedded-jars.sha256 (Jackson 2.18.12, SnakeYAML 2.3), the same
#                                                      the package's war embeds: the module is compiled and tested on them, so it must RUN on them, not on the Jackson
#                                                      2.14.2 of the server lib/ (Tomcat reads WEB-INF/lib of the module before the common lib/). A missing jar is added,
#                                                      another version of the same artifact is replaced, a jar this script does not know is NEVER touched (and is named).
#                                                      <workspace>/ebx-data-catalog/.classpath, when it exists, gets a lib entry per jar BEFORE the server project (tools/amend_classpath.py;
#                                                      backup .classpath.bak-<date>); it is never created.
#                                                      The jars are read from EBX_JAR_SOURCE_DIR (mandatory, CAT-INSTALL-9) and checked against their SHA-256 before anything is written.
# Audit D2-16: no workstation path is built in. EBX_WORKSPACE is mandatory (exit 3 without it), and ONE source installs at a time:
# the workspace keeps a stamp of the checkout that installed last (.ebx-data-catalog-install-stamp); a script run from another
# checkout (another worktree) refuses (exit 4) until EBX_INSTALL_TAKE_OVER=1 says that checkout is now the deploy source.
# Exit codes: 1 Tomcat of the workspace is running, 2 not a workspace / nothing to install / build failed, 3 EBX_WORKSPACE missing or wrong, 4 other checkout.
# A tree with uncommitted changes MAY be installed on a development machine (the version then ends in -dirty and this script says so);
# a delivery package never is: tools/package.sh refuses it (audit D3-02).
set -euo pipefail
if [[ -z "${EBX_WORKSPACE:-}" ]]; then
	echo "CAT-INSTALL-1: EBX_WORKSPACE is not set. Export it to the Eclipse workspace project folder that holds ebx-data-catalog/ (the one whose Tomcat you stop), then run again." >&2
	exit 3
fi
ws="${EBX_WORKSPACE%/}"
if [[ ! -d "$ws" ]]; then
	echo "CAT-INSTALL-2: EBX_WORKSPACE '$ws' is not a directory. Fix the variable, then run again." >&2
	exit 3
fi
source_root="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd -P)"
stamp="$ws/.ebx-data-catalog-install-stamp"
if [[ -f "$stamp" && "${EBX_INSTALL_TAKE_OVER:-}" != "1" ]]; then
	last_source="$(sed -n 's/^source=//p' "$stamp" | head -n 1)"
	if [[ -n "$last_source" && "$last_source" != "$source_root" ]]; then
		echo "CAT-INSTALL-3: this workspace was last installed from '$last_source' (see $stamp), not from '$source_root'. Only one checkout deploys: install from that one, or set EBX_INSTALL_TAKE_OVER=1 to make this checkout the deploy source." >&2
		exit 4
	fi
fi

# Only the Tomcat of THIS workspace matters (its -Dcatalina.base is <workspace>/ebx-ps-fasttrack-server): another instance on the
# machine (a 6.2.3 demo, a second RC) may keep running. audit D3-05: the old guard looked at any Bootstrap on the machine.
running=""
for pid in $(pgrep -f "org.apache.catalina.startup.Bootstrap" 2>/dev/null || true); do
	cmd="$(ps -o command= -p "$pid" 2>/dev/null || true)"
	if [[ "$cmd" == *"-Dcatalina.base=$ws/"* ]]; then
		running="$pid"
		break
	fi
done
if [[ -n "$running" ]]; then
	echo "CAT-INSTALL-5: the Tomcat of $ws is running (pid $running): stop it first." >&2
	exit 1
fi

module_src="$source_root/ebx-data-catalog"
module_dst="$ws/ebx-data-catalog"
server_lib="$ws/ebx-ps-fasttrack-server/lib"
conn_src="${1:-}"
cat_src="${2:-}"
[[ -d "$module_src/src/main/webapp/WEB-INF/ebx/schemas" ]] || { echo "CAT-INSTALL-6: no module sources under $module_src." >&2; exit 2; }
if [[ -z "$cat_src" && ! -f "$server_lib/ebx-lib.jar" && ! -f "$server_lib/ebx.jar" ]]; then
	echo "CAT-INSTALL-4: neither ebx-lib.jar nor ebx.jar (same jar, FastTrack and standard names) under '$server_lib': '$ws' is not an ebx-ps-fasttrack workspace (or pass the compiled catalog classes as the second argument)." >&2
	exit 2
fi
[[ -z "$conn_src" || -d "$conn_src" ]] || { echo "CAT-INSTALL-7: ebx-connectors classes folder '$conn_src' does not exist." >&2; exit 2; }
[[ -z "$cat_src" || -d "$cat_src" ]] || { echo "CAT-INSTALL-7: catalog classes folder '$cat_src' does not exist." >&2; exit 2; }

# audit X3-08: the pinned jars are found and checked BEFORE anything is written to the workspace (EBX_PIN_FILE: the pin file, for the offline test of this script only)
if [[ -z "${EBX_JAR_SOURCE_DIR:-}" ]]; then
	echo "CAT-INSTALL-9: EBX_JAR_SOURCE_DIR is not set. The module runs on the jars it embeds (Jackson 2.18.12, SnakeYAML 2.3: tools/embedded-jars.sha256), not on the Jackson 2.14.2 of the server lib/: point it at a folder holding them (Maven Central coordinates and SHA-256 are in the pin file). Nothing was installed." >&2
	exit 2
fi
pin_file="${EBX_PIN_FILE:-$source_root/tools/embedded-jars.sha256}"
pinned_dir="$(mktemp -d "${TMPDIR:-/tmp}/catalog-install-jars.XXXXXX")"
trap 'rm -rf "$pinned_dir" "${work:-}"' EXIT
bash "$source_root/tools/embed_jars.sh" "$EBX_JAR_SOURCE_DIR" "$pinned_dir" "$pin_file" >/dev/null || { echo "CAT-INSTALL-9: the pinned jars could not be taken from '$EBX_JAR_SOURCE_DIR' (see the message above). Nothing was installed." >&2; exit 2; }

version="$(bash "$source_root/tools/version.sh" version)"
commit="$(git -C "$source_root" rev-parse HEAD 2>/dev/null || echo unknown)"
printf 'workspace  %s\nversion    %s (commit %s)\n' "$ws" "$version" "$commit"
if [[ "$version" == *-dirty || -n "$(git -C "$source_root" status --porcelain --untracked-files=no 2>/dev/null || true)" ]]; then
	echo "WARNING: the working tree has uncommitted changes: what is installed is NOT reproducible from commit $commit (the version says -dirty). Fine on a development machine; a delivery package is built only from a clean commit (tools/package.sh refuses otherwise)." >&2
fi

work="$(mktemp -d "${TMPDIR:-/tmp}/catalog-install.XXXXXX")"
if [[ -z "$cat_src" ]]; then
	# compiled before anything is written to the workspace: a compile error leaves the previous install untouched
	EBX_LIB_DIR="$server_lib" bash "$module_src/build.sh" "$work/classes" || { echo "CAT-INSTALL-8: the build failed: nothing was installed." >&2; exit 2; }
	cat_src="$work/classes"
fi

mkdir -p "$module_dst"
# sources, docs and the web application: Eclipse's own settings and the build output are not ours; the module ships no jar of its own
rsync -a --delete --exclude '/target' --exclude '/.settings' --exclude '/.project' --exclude '/.classpath' --exclude '/.classpath.bak-*' --exclude '.DS_Store' \
	--exclude '/src/main/webapp/WEB-INF/lib' "$module_src/" "$module_dst/"
printf '%s: %s file(s) of the web application (schema, pages, help)\n' "$module_dst/src/main/webapp" "$(find "$module_dst/src/main/webapp" -type f ! -name '.DS_Store' | wc -l | tr -d ' ')"

# audit X3-08: the jars the module runs on. rsync above kept WEB-INF/lib out of its --delete: what is there is not ours except the artifacts named in the pin file.
lib_dst="$module_dst/src/main/webapp/WEB-INF/lib"
mkdir -p "$lib_dst"
artifact_of() { printf '%s' "$1" | sed -E 's/-[0-9][0-9A-Za-z.]*\.jar$/.jar/'; }
for jar in "$pinned_dir"/*.jar; do
	name="$(basename "$jar")"
	artifact="$(artifact_of "$name")"
	replaced=""
	for existing in "$lib_dst"/*.jar; do
		[[ -e "$existing" ]] || continue
		existing_name="$(basename "$existing")"
		if [[ "$existing_name" != "$name" && "$(artifact_of "$existing_name")" == "$artifact" ]]; then
			rm -f "$existing"
			replaced="$replaced $existing_name"
		fi
	done
	if [[ -f "$lib_dst/$name" ]] && cmp -s "$jar" "$lib_dst/$name"; then
		printf 'WEB-INF/lib: %s already there%s\n' "$name" "${replaced:+ (replaced$replaced)}"
	else
		cp "$jar" "$lib_dst/$name"
		if [[ -n "$replaced" ]]; then printf 'WEB-INF/lib: %s installed, replaced%s\n' "$name" "$replaced"; else printf 'WEB-INF/lib: %s installed\n' "$name"; fi
	fi
done
unknown=""
for existing in "$lib_dst"/*.jar; do
	[[ -e "$existing" ]] || continue
	[[ -f "$pinned_dir/$(basename "$existing")" ]] || unknown="$unknown $(basename "$existing")"
done
if [[ -n "$unknown" ]]; then
	printf 'WEB-INF/lib: left alone, not known to this script (it may be wanted, or may shadow a pinned jar under another name - check):%s\n' "$unknown"
fi

# audit X3-08: the Eclipse project of the workspace compiles target/classes at its own start, on the classpath of its .classpath, whose server project carries
# Jackson 2.14.2; the pinned jars must come BEFORE it or Eclipse would write "Unresolved compilation problem" classes. The workspace's file stays the workspace's:
# it is only amended (a copy .classpath.bak-<date> is kept the first time it changes), and not created when the workspace has none.
cp_file="$module_dst/.classpath"
if [[ -f "$cp_file" ]]; then
	cp_names=()
	while IFS= read -r jar; do cp_names+=("$(basename "$jar")"); done < <(ls "$pinned_dir"/*.jar)
	cp_backup="$cp_file.bak-$(date +%Y%m%d)"
	cp "$cp_file" "$work/classpath.before"
	cp_code=0
	python3 -I "$source_root/tools/amend_classpath.py" "$cp_file" "${cp_names[@]}" || cp_code=$?
	if [[ $cp_code -eq 10 ]]; then
		[[ -e "$cp_backup" ]] || cp "$work/classpath.before" "$cp_backup"
	elif [[ $cp_code -ne 0 ]]; then
		echo "CAT-INSTALL-10: amending $cp_file failed (exit $cp_code)." >&2
		exit 2
	fi
else
	echo "classpath: no $cp_file (an installation without Eclipse): none created; refresh nothing in Eclipse"
fi

# classes and resources (the build copied src/main/resources next to the classes)
mkdir -p "$module_dst/target/classes"
rsync -a --delete "$cat_src/" "$module_dst/target/classes/"
printf '%s: %s classes\n' "$module_dst/target/classes" "$(find "$module_dst/target/classes" -name '*.class' | wc -l | tr -d ' ')"
if [[ -n "$conn_src" ]]; then
	mkdir -p "$ws/ebx-connectors/target/classes"
	rsync -a --delete "$conn_src/" "$ws/ebx-connectors/target/classes/"
	printf '%s: %s classes (ebx-connectors, as asked)\n' "$ws/ebx-connectors/target/classes" "$(find "$ws/ebx-connectors/target/classes" -name '*.class' | wc -l | tr -d ' ')"
fi

context="$ws/ebx-ps-fasttrack-server/conf/Catalina/localhost/ebx-data-catalog.xml"
if [[ -d "$ws/ebx-ps-fasttrack-server/conf/Catalina/localhost" && ! -f "$context" ]]; then
	cat > "$context" <<'XML'
<Context path="/ebx-data-catalog" docBase="${catalina.base}/../ebx-data-catalog/src/main/webapp" reloadable="false">
    <Resources>
        <PostResources className="org.apache.catalina.webresources.DirResourceSet" webAppMount="/WEB-INF/classes" base="${catalina.base}/../ebx-data-catalog/target/classes"/>
    </Resources>
</Context>
XML
	echo "context declared: $context"
fi

# the stamp is written last, once the install succeeded
{
	printf 'source=%s\n' "$source_root"
	printf 'commit=%s\n' "$commit"
	printf 'version=%s\n' "$version"
	printf 'installed=%s\n' "$(date -u +%Y-%m-%dT%H:%M:%SZ)"
} > "$stamp"
echo "installed in $module_dst - refresh the project in Eclipse (F5), then start Tomcat"
