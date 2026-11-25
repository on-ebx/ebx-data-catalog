#!/usr/bin/env bash
# Post-install smoke test of the data catalog module (audit D-17, part). Read requests only: nothing is created or changed.
# Usage: tools/smoke.sh <base-url>        e.g. tools/smoke.sh http://localhost:8080
# Environment:
#   EBX_AUTH         user:password of an account that holds the catalog right ADMINISTER (an EBX administrator, or a member of
#                    CatalogAdmin or of a role given ADMINISTER in the table Access rights; audit D-09). REQUIRED.
#   EBX_AUTH_NOROLE  user:password of an account WITHOUT any catalog right (optional): it must be refused (403) on
#                    POST /rest/v1/openlineage?dryRun=true (answers before reading the body, writes nothing), on GET /rest/v1/status
#                    and on GET /rest/v1/lineage/neighbors, and see an empty MCP tools/list (audit D-09).
#   EXPECT_VERSION   when set, the version reported by /rest/v1/status must be exactly this one. A version that comes from a tree with
#                    uncommitted changes (status version.fromModifiedTree, a "-dirty" version) is a FAIL when EXPECT_VERSION is set and
#                    differs, and a WARN line otherwise (audit D3-02): it is fine on a development machine, not for a production instance.
# The credentials never go on a command line or in the output: curl reads them from a private (mode 600) temporary
# configuration file that is removed when the script ends (same technique as the MDM Factory's tools/deliver.sh).
# Exit status: 0 all checks passed, 1 at least one FAIL, 2 usage or missing credentials.
set -euo pipefail

base="${1:-}"
if [[ -z "$base" ]]; then
	sed -n 2,11p "$0"
	exit 2
fi
base="${base%/}"
case "$base" in
http://*|https://*) ;;
*) echo "the base URL must start with http:// or https://" >&2; exit 2 ;;
esac
command -v curl >/dev/null 2>&1 || { echo "smoke.sh needs curl." >&2; exit 2; }
command -v python3 >/dev/null 2>&1 || { echo "smoke.sh needs python3 (JSON checks)." >&2; exit 2; }

tmp_files=()
cleanup() { if [[ ${#tmp_files[@]} -gt 0 ]]; then rm -f "${tmp_files[@]}"; fi; }
trap cleanup EXIT
umask 077
body_file="$(mktemp)"
tmp_files+=("$body_file")

# make_curlrc <user:password> -> path of a curl config file; the value sits between double quotes with backslash and
# quote escaped, so nothing in a password is read as syntax
make_curlrc() {
	local auth="$1" escaped rc
	case "$auth" in
	?*:*) ;;
	*) echo "the credentials must look like user:password" >&2; exit 2 ;;
	esac
	rc="$(mktemp)"
	tmp_files+=("$rc")
	escaped="${auth//\\/\\\\}"
	escaped="${escaped//\"/\\\"}"
	printf 'user = "%s"\n' "$escaped" > "$rc"
	printf '%s' "$rc"
}

pass=0; fail=0; skip=0; warn=0
ok()   { printf 'PASS  %s\n' "$1"; pass=$((pass + 1)); }
bad()  { printf 'FAIL  %s\n' "$1"; fail=$((fail + 1)); }
skp()  { printf 'SKIP  %s\n' "$1"; skip=$((skip + 1)); }
wrn()  { printf 'WARN  %s\n' "$1"; warn=$((warn + 1)); }

# http <curlrc or ""> <method> <path> [json body] -> sets $code, body in $body_file
code=""
http() {
	local rc="$1" method="$2" path="$3" data="${4:-}"
	local args=(-sS --max-time 30 -o "$body_file" -w '%{http_code}' -X "$method" -H 'Accept: application/json')
	if [[ -n "$rc" ]]; then args+=(-K "$rc"); fi
	if [[ -n "$data" ]]; then args+=(-H 'Content-Type: application/json' --data-binary "$data"); fi
	code="$(curl "${args[@]}" "$base$path" 2>/dev/null || true)"
	[[ -n "$code" ]] || code="000"
}

# json_get <python expression on d> -> prints the value or nothing (never fails the script)
json_get() {
	python3 - "$body_file" "$1" <<'PY' 2>/dev/null || true
import json, sys
try:
    d = json.load(open(sys.argv[1], encoding="utf-8"))
    v = eval(sys.argv[2], {"d": d, "len": len})
    print("" if v is None else v)
except Exception:
    pass
PY
}

printf 'Smoke test of %s\n' "$base"

# 1. EBX itself answers (no credentials)
http "" GET "/ebx/"
case "$code" in
2??|3??) ok "/ebx/ answers ($code)" ;;
*) bad "/ebx/ answers $code (is the server up, and is the base URL the one of the EBX web application?)" ;;
esac

# 2. the status route is not open to anonymous callers
http "" GET "/ebx-data-catalog/rest/v1/status"
case "$code" in
401|403) ok "GET /rest/v1/status without credentials is refused ($code)" ;;
404) bad "GET /rest/v1/status answers 404: the module is not deployed under /ebx-data-catalog, or this build has no status route" ;;
*) bad "GET /rest/v1/status without credentials answers $code (expected 401 or 403)" ;;
esac

if [[ -z "${EBX_AUTH:-}" ]]; then
	bad "EBX_AUTH (user:password) is not set: the authenticated checks were NOT run"
	printf '\n%d passed, %d failed, %d skipped\n' "$pass" "$fail" "$skip"
	exit 2
fi
reader_rc="$(make_curlrc "$EBX_AUTH")"

# 3. status: 200 and the fields an operator reads
http "$reader_rc" GET "/ebx-data-catalog/rest/v1/status"
status_version=""
if [[ "$code" != "200" ]]; then
	bad "GET /rest/v1/status answers $code (expected 200)"
else
	missing="$(json_get '" ".join(k for k in ("module","contractVersion","datasetState","datasetPresent","installerCompleted","backgroundWork","version") if k not in d)')"
	if [[ -n "$missing" ]]; then bad "GET /rest/v1/status lacks: $missing"; else ok "GET /rest/v1/status answers 200 with the expected fields"; fi
	if [[ "$(json_get 'd.get("module")')" == "ebx-data-catalog" ]]; then ok "status module is ebx-data-catalog"; else bad "status module is not ebx-data-catalog"; fi
	if [[ "$(json_get 'd.get("datasetPresent")')" == "True" ]]; then ok "dataset DataCatalog is present and verified"; else bad "dataset not present (datasetState=$(json_get 'd.get("datasetState")'))"; fi
	if [[ "$(json_get 'd.get("installerCompleted")')" == "True" ]]; then ok "installer completed"; else bad "installer has not completed (see the [data-catalog] lines of kernel.log)"; fi
	status_version="$(json_get 'd.get("version",{}).get("version")')"
	if [[ -z "$status_version" || "$status_version" == "unknown" ]]; then
		bad "the module reports no version (version=${status_version:-absent}): a build that was not stamped by build.sh, or an older build"
	elif [[ -n "${EXPECT_VERSION:-}" && "$status_version" != "$EXPECT_VERSION" ]]; then
		bad "version is $status_version, expected $EXPECT_VERSION"
	else
		ok "version $status_version (commit $(json_get 'd.get("version",{}).get("commit")'), built $(json_get 'd.get("version",{}).get("buildTime")'))"
	fi
	# audit D3-02 (1.4.2): said apart from the version check above, on its own line
	if [[ "$(json_get 'd.get("version",{}).get("fromModifiedTree")')" == "True" || "$status_version" == *-dirty ]]; then
		wrn "the installed version $status_version comes from a tree with uncommitted changes: the commit it names is not exactly what runs. Reinstall from a tagged release before a production use."
	fi
fi

# 4. the OpenLineage health route
http "$reader_rc" GET "/ebx-data-catalog/rest/v1/openlineage"
if [[ "$code" == "200" ]]; then
	if [[ "$(json_get 'd.get("ready")')" == "True" ]]; then ok "GET /rest/v1/openlineage answers 200, ready"; else bad "GET /rest/v1/openlineage answers 200 but ready is not true (datasetState=$(json_get 'd.get("datasetState")'))"; fi
else
	bad "GET /rest/v1/openlineage answers $code (expected 200)"
fi

# 5. the MCP endpoint lists tools, and says the same version as the status route
http "$reader_rc" POST "/ebx-data-catalog/rest/mcp" '{"jsonrpc":"2.0","id":1,"method":"tools/list"}'
case "$code" in
200)
	count="$(json_get 'len(d["result"]["tools"])')"
	if [[ -n "$count" && "$count" -gt 0 ]]; then ok "MCP tools/list answers $count tool(s)"; else bad "MCP tools/list answers 200 with no tool"; fi ;;
404) bad "MCP endpoint answers 404 (switched off with -Debx.catalog.mcp=false, or not deployed)" ;;
*) bad "MCP tools/list answers $code (expected 200)" ;;
esac
http "$reader_rc" POST "/ebx-data-catalog/rest/mcp" '{"jsonrpc":"2.0","id":2,"method":"initialize","params":{"protocolVersion":"2025-06-18"}}'
if [[ "$code" == "200" ]]; then
	mcp_version="$(json_get 'd["result"]["serverInfo"]["version"]')"
	if [[ -n "$status_version" && "$mcp_version" == "$status_version" ]]; then ok "MCP serverInfo.version equals the status version"; else bad "MCP serverInfo.version is '$mcp_version', the status says '${status_version:-none}'"; fi
else
	bad "MCP initialize answers $code (expected 200)"
fi

# 6. an account without write access is refused before anything is read (writes nothing, even with dryRun)
if [[ -n "${EBX_AUTH_NOROLE:-}" ]]; then
	norole_rc="$(make_curlrc "$EBX_AUTH_NOROLE")"
	http "$norole_rc" POST "/ebx-data-catalog/rest/v1/openlineage?dryRun=true" '[]'
	if [[ "$code" == "403" ]]; then ok "POST /rest/v1/openlineage?dryRun=true is refused (403) for the account without a role"; else bad "POST /rest/v1/openlineage?dryRun=true answers $code for the account without a role (expected 403)"; fi
	# audit D-09: no catalog right, no read either
	http "$norole_rc" GET "/ebx-data-catalog/rest/v1/status"
	if [[ "$code" == "403" ]]; then ok "GET /rest/v1/status is refused (403) for the account without a role"; else bad "GET /rest/v1/status answers $code for the account without a role (expected 403)"; fi
	http "$norole_rc" GET "/ebx-data-catalog/rest/v1/lineage/neighbors?asset=smoke:test&direction=down"
	if [[ "$code" == "403" ]]; then ok "GET /rest/v1/lineage/neighbors is refused (403) for the account without a role"; else bad "GET /rest/v1/lineage/neighbors answers $code for the account without a role (expected 403)"; fi
	http "$norole_rc" POST "/ebx-data-catalog/rest/mcp" '{"jsonrpc":"2.0","id":3,"method":"tools/list"}'
	if [[ "$code" == "200" && "$(json_get 'len(d["result"]["tools"])')" == "0" ]]; then ok "MCP tools/list is empty for the account without a role"
	elif [[ "$code" == "404" ]]; then skp "MCP endpoint switched off: the empty tool list was not checked"
	else bad "MCP tools/list answers $code with tools for the account without a role (expected 200 and no tool)"; fi
else
	skp "EBX_AUTH_NOROLE not set: the refusal of an account without a role was not checked"
fi

printf '\n%d passed, %d failed, %d skipped, %d warning(s)\n' "$pass" "$fail" "$skip" "$warn"
[[ "$fail" -eq 0 ]]
