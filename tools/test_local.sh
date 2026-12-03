#!/usr/bin/env bash
# Account-free regressions; always uses fresh temporary classes, never deployed output.
set -euo pipefail
tools_dir="$(cd "$(dirname "$0")" && pwd)"
repo_dir="$(cd "$tools_dir/.." && pwd)"
server_lib="${EBX_LIB_DIR:-$repo_dir/../ebx-ps-fasttrack-server/lib}"
test_output="$(mktemp -d "${TMPDIR:-/tmp}/catalog-regression.XXXXXX")"
printf 'Isolated test output: %s\n' "$test_output"
# audit D2-16: install.sh refuses without EBX_WORKSPACE and from a second checkout
bash "$tools_dir/test_install_guard.sh"
# audit X3-08: the advisory check (tools/deps_check.sh), on recorded OSV answers: offline
bash "$tools_dir/test_deps_check.sh"
# audit D3-02 (1.4.2): smoke.sh says when the installed version comes from a modified tree, on a stand-in curl
bash "$tools_dir/test_smoke_version.sh"
python3 "$tools_dir/test_schema_generation.py"
python3 "$tools_dir/perspective/test_perspective.py"
# audit D3-04: the eight JavaScript checks go through tools/run_js.sh - node when the machine has it (CI), macOS's JavaScriptCore
# (osascript + tools/js_shim.js) otherwise; with neither the run STOPS (JS-RUN-1) instead of skipping them. js_check counts what ran.
js_run=0
js_check() {
	bash "$tools_dir/run_js.sh" "$@" || { echo "FAIL: JavaScript check $(basename "$1") (exit $?): NOT a pass; $js_run of 8 JavaScript checks had passed before it." >&2; exit 1; }
	js_run=$((js_run + 1))
}
# audit D-17: the pure parts of the integration suite (tools/itest.sh); nothing here talks to an EBX instance
python3 "$tools_dir/itest/test_itest_lib.py"
python3 -m py_compile "$tools_dir/itest/run.py" "$tools_dir/itest/itest_lib.py"
js_check "$tools_dir/test_glossary.cjs" "$repo_dir/ebx-data-catalog/src/main/resources/com/on/ebx/catalog/ebx/ui/glossary.js"
js_check "$tools_dir/test_journey_controls.cjs" "$repo_dir/ebx-data-catalog/src/main/resources/com/on/ebx/catalog/ebx/ui/journey.js"
js_check "$tools_dir/test_preview_modes.cjs" "$repo_dir/ebx-data-catalog/src/main/resources/com/on/ebx/catalog/ebx/ui/preview.js"
# the model diagram of a source: the part of its script that computes (columns of a card, layout, relation lines)
js_check "$tools_dir/test_source_model.cjs" "$repo_dir/ebx-data-catalog/src/main/resources/com/on/ebx/catalog/ebx/ui/source-model.js"
# browser storage of the screens is keyed by the EBX user, and nothing but ftdcStore touches it (reads the module sources)
js_check "$tools_dir/test_user_storage.cjs" "$repo_dir/ebx-data-catalog"
js_check "$tools_dir/test_lineage_pages.cjs" "$repo_dir/ebx-data-catalog/src/main/webapp/www/common"
# audit D-26: the perspective's colours - static pages apply them (ebx-theme.js), no brand colour outside a var() fallback
js_check "$tools_dir/test_theme_tokens.cjs" "$repo_dir/ebx-data-catalog/src/main/webapp/www/common"
python3 "$tools_dir/test_theme_colours.py" "$repo_dir/ebx-data-catalog"
# audit D-23: every text a script, page or screen asks for exists in both bundles
js_check "$tools_dir/test_messages_coverage.cjs" "$repo_dir"
[[ "$js_run" == "8" ]] || { echo "FAIL: only $js_run of the 8 JavaScript checks ran (NOT EXECUTED: the others); the delivery gate does not pass." >&2; exit 1; }
printf 'JavaScript checks: %s of 8 ran and passed (engine: %s).\n' "$js_run" "$(command -v node >/dev/null 2>&1 && echo node || echo 'osascript / JavaScriptCore')"
# audit D-25: the help pages served by the module are the current user guide
python3 "$tools_dir/build_help.py" --check
# audit D2-16: CI without the proprietary ebx-lib.jar stops here (EBX_SKIP_JAVA=1): the Python and node checks above are the offline part
if [[ "${EBX_SKIP_JAVA:-}" == "1" ]]; then
  printf 'PASS (partial): Python and JavaScript checks only; the Java build and tests were skipped (EBX_SKIP_JAVA=1).\n'
  exit 0
fi
# audit X3-07: the war self-sufficiency check and the jar pinning, on fixtures (needs a JDK, no EBX jar)
bash "$tools_dir/test_war_check.sh"
# audit X3-08: the tests compile and run against the jars the war embeds (Jackson 2.18.12, SnakeYAML 2.3), placed AHEAD of the server lib/, whose Jackson is
# 2.14.2. They are read from EBX_JAR_SOURCE_DIR and checked against tools/embedded-jars.sha256 (CAT-PACKAGE-3 / CAT-PACKAGE-4); without them the run STOPS:
# a green run on Jackson 2.14.2 would say nothing about what the war ships. PinnedJarsTest prints which Jackson the tests really loaded.
if [[ -z "${EBX_JAR_SOURCE_DIR:-}" ]]; then
  echo "CAT-TEST-1: EBX_JAR_SOURCE_DIR is not set: the Java tests run on the pinned jars (tools/embedded-jars.sha256: Jackson 2.18.12, SnakeYAML 2.3), not on the Jackson 2.14.2 of $server_lib. Point it at a folder holding them (Maven Central coordinates and SHA-256 are in the pin file), or run with EBX_SKIP_JAVA=1 for the Python and JavaScript checks only." >&2
  exit 2
fi
pinned_jars="$test_output/pinned-jars"
bash "$tools_dir/embed_jars.sh" "$EBX_JAR_SOURCE_DIR" "$pinned_jars"
EBX_LIB_DIR="$server_lib" bash "$repo_dir/ebx-data-catalog/build.sh" "$test_output/classes"
java_home="${JAVA_HOME:-}"
if [[ -z "$java_home" && -x /usr/libexec/java_home ]]; then
  java_home="$(/usr/libexec/java_home)"
fi
javac_bin="${java_home:+$java_home/bin/}javac"
java_bin="${java_home:+$java_home/bin/}java"
tests=()
while IFS= read -r source; do tests+=("$source"); done < <(find "$repo_dir/ebx-data-catalog/src/test/java" -name '*.java' -type f)
mkdir -p "$test_output/test-classes"
"$javac_bin" --release 8 -encoding UTF-8 -cp "$test_output/classes:$pinned_jars/*:$server_lib/*" -d "$test_output/test-classes" "${tests[@]}"
# the build stamps its version next to the classes (audit D-16)
test -s "$test_output/classes/com/on/ebx/catalog/version.properties" || { echo "FAIL: build.sh did not write version.properties" >&2; exit 1; }
# audit D2-16: ONE JVM, ONE entry point: TestRunner finds every *Test class of the test directory, runs it, counts passes and
# failures and stops with a non-zero status at the first failure. A test that reads sources or the model gets them as Name=path.
src_java="$repo_dir/ebx-data-catalog/src/main/java"
ui_src="$src_java/com/on/ebx/catalog/ebx/ui"
schema="$repo_dir/ebx-data-catalog/src/main/webapp/WEB-INF/ebx/schemas/DataCatalog.xsd"
# audit D-18: the ebx-connectors structures are checked against its model when a checkout of ebx-connectors is next to this one
connectors_xsd="${EBX_CONNECTORS_XSD:-$repo_dir/../ebx-connectors/ebx-connectors/src/main/webapp/WEB-INF/ebx/schemas/Connectors.xsd}"
"$java_bin" -cp "$test_output/test-classes:$test_output/classes:$pinned_jars/*:$server_lib/*" com.on.ebx.catalog.TestRunner "$test_output/test-classes" \
  "LineageSessionTest=$ui_src" "ScreenReadsTest=$ui_src" "ExplorerRightsTest=$ui_src" "GlossaryWordsTest=$ui_src" \
  "PermissionsSecondPassTest=$src_java/com/on/ebx/catalog" \
  "NaturalKeysTest=$src_java" "SchemaTriggerBindingTest=$schema" "AccessRequestsTest=$schema" "CatalogTableRightsTest=$schema" "PromotionModelTest=$schema" \
  "ConnectorsContractTest=$src_java" "ConnectorsContractTest=$connectors_xsd" \
  "PinnedJarsTest=$tools_dir/embedded-jars.sha256" "JsonReadBoundsTest=$src_java" \
  "FieldAccessTest=$src_java" "RawValuesFormTest=$ui_src/CatalogForm.java" "TrustScoreStoreTest=$src_java" "AlertRenderReadersTest=$src_java" "AlertDispatchTextTest=$src_java" "LogCategoryTest=$src_java" \
  "PerspectiveDefinitionTest=$repo_dir/tools/perspective/DataMarketplace.json" "PerspectiveDefinitionTest=$repo_dir/ebx-data-catalog/src/main/resources/com/on/ebx/catalog/ebx/perspective/DataMarketplace.json" \
  "GlossaryViewToggleTest=$repo_dir/ebx-data-catalog/src/main/webapp/www/common/stylesheets/catalog/glossary.css" \
  "FormGridNativeRowsTest=$repo_dir/ebx-data-catalog/src/main/webapp/www/common/stylesheets/catalog/record-form.css" "FormGridNativeRowsTest=$ui_src/CatalogForm.java" "FormGridNativeRowsTest=$repo_dir/ebx-data-catalog/src/main/webapp/www/common/stylesheets/catalog/tag-review.css"
printf 'PASS: Catalog schema generation, compilation and local regression tests (not live EBX migration).\n'
