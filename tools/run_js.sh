#!/usr/bin/env bash
# Runs one of the offline JavaScript checks (tools/test_*.cjs) with whatever engine the machine has (audit D3-04).
# Usage: tools/run_js.sh <script.cjs> [args...]
#   node        when it is on the PATH (GitHub's runners, a developer machine that installed it)
#   osascript   otherwise, with tools/js_shim.js: macOS's JavaScriptCore, which every Mac has, so the workstation that builds
#               the packages needs nothing installed. The shim provides only what the checks use; the result of a check is the same.
# With neither engine the script FAILS (exit 3, JS-RUN-1): a check that cannot run is never skipped silently.
# JS_ENGINE=node|osascript forces the engine (to compare the two); the engine used is the first line printed on stderr unless JS_QUIET=1.
set -euo pipefail
tools_dir="$(cd "$(dirname "$0")" && pwd)"
engine="${JS_ENGINE:-}"
if [[ -z "$engine" ]]; then
	if command -v node >/dev/null 2>&1; then engine=node
	elif command -v osascript >/dev/null 2>&1; then engine=osascript
	else
		echo "JS-RUN-1: neither node nor osascript is available: the JavaScript checks CANNOT RUN here ($1 not executed). Install node, or run on a Mac." >&2
		exit 3
	fi
fi
case "$engine" in
	node) command -v node >/dev/null 2>&1 || { echo "JS-RUN-2: JS_ENGINE=node but node is not on the PATH ($1 not executed)." >&2; exit 3; }
		[[ "${JS_QUIET:-}" == "1" ]] || echo "[js:node] $(basename "$1")" >&2
		exec node "$@" ;;
	osascript) command -v osascript >/dev/null 2>&1 || { echo "JS-RUN-2: JS_ENGINE=osascript but osascript is not available ($1 not executed)." >&2; exit 3; }
		[[ "${JS_QUIET:-}" == "1" ]] || echo "[js:osascript] $(basename "$1")" >&2
		exec osascript -l JavaScript "$tools_dir/js_shim.js" "$@" ;;
	*) echo "JS-RUN-3: JS_ENGINE must be node or osascript, not '$engine'." >&2; exit 3 ;;
esac
