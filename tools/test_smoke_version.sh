#!/usr/bin/env bash
# Audit D3-02 (1.4.2): tools/smoke.sh says on its own line when the installed version comes from a modified tree (WARN, or FAIL when EXPECT_VERSION is given
# and differs). A stand-in curl on the PATH answers the few routes smoke.sh reads; nothing talks to a server.
set -uo pipefail
tools_dir="$(cd "$(dirname "$0")" && pwd)"
work="$(mktemp -d "${TMPDIR:-/tmp}/smoke-version.XXXXXX")"
trap 'rm -rf "$work"' EXIT
fail() { echo "FAIL: $*" >&2; exit 1; }
mkdir -p "$work/bin"
cat > "$work/bin/curl" <<'SH'
#!/usr/bin/env bash
out=""; auth=0; url=""; data=""
while [[ $# -gt 0 ]]; do
	case "$1" in
	-o) out="$2"; shift 2;;
	-K) auth=1; shift 2;;
	--data-binary) data="$2"; shift 2;;
	-w|--max-time|-X|-H) shift 2;;
	-sS) shift;;
	*) url="$1"; shift;;
	esac
done
code=200; body='{}'
case "$url" in
*/ebx/) code=302;;
*/rest/v1/status)
	if [[ $auth -eq 0 ]]; then code=401; else
		body='{"module":"ebx-data-catalog","contractVersion":"1","datasetState":"ok","datasetPresent":true,"installerCompleted":true,"backgroundWork":{},"version":{"version":"'"$FAKE_VERSION"'","commit":"abc","buildTime":"2026-11-12T08:00:00Z","fromModifiedTree":'"$FAKE_DIRTY"'}}'
	fi;;
*/rest/v1/openlineage) body='{"ready":true}';;
*/rest/mcp)
	if [[ "$data" == *initialize* ]]; then body='{"result":{"serverInfo":{"version":"'"$FAKE_VERSION"'"}}}'; else body='{"result":{"tools":[{"name":"x"}]}}'; fi;;
esac
printf '%s' "$body" > "$out"
printf '%s' "$code"
SH
chmod +x "$work/bin/curl"
run() { env PATH="$work/bin:$PATH" EBX_AUTH="u:p" "$@" bash "$tools_dir/smoke.sh" http://localhost:1 2>&1; }

out="$(run FAKE_VERSION=1.4.2 FAKE_DIRTY=false)"; code=$?
[[ $code -eq 0 && "$out" != *WARN* ]] || fail "a clean version must pass without a warning, got $code: $out"
out="$(run FAKE_VERSION=1.4.2-dirty FAKE_DIRTY=true)"; code=$?
[[ $code -eq 0 && "$out" == *"WARN  the installed version 1.4.2-dirty comes from a tree with uncommitted changes"* ]] || fail "a modified tree must give a WARN line and still pass (no EXPECT_VERSION), got $code: $out"
[[ "$out" == *"1 warning(s)"* ]] || fail "the warning must be counted: $out"
out="$(run FAKE_VERSION=1.4.2-dirty FAKE_DIRTY=true EXPECT_VERSION=1.4.2)"; code=$?
[[ $code -eq 1 && "$out" == *"FAIL  version is 1.4.2-dirty, expected 1.4.2"* && "$out" == *WARN* ]] || fail "a modified tree with a different EXPECT_VERSION must FAIL and still warn, got $code: $out"
out="$(run FAKE_VERSION=1.4.2 FAKE_DIRTY=false EXPECT_VERSION=1.4.2)"; code=$?
[[ $code -eq 0 && "$out" != *WARN* ]] || fail "the expected clean version must pass, got $code: $out"
echo "PASS: smoke.sh reports a version from a modified tree on its own line (WARN, FAIL against EXPECT_VERSION)"
