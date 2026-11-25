#!/usr/bin/env bash
# Audit X3-08: tests of tools/deps_check.sh on RECORDED OSV answers (tools/testdata/): offline, no network (the unreachable cases use a closed local port).
set -uo pipefail
tools_dir="$(cd "$(dirname "$0")" && pwd)"
work="$(mktemp -d "${TMPDIR:-/tmp}/catalog-deps-test.XXXXXX")"
trap 'rm -rf "$work"' EXIT
fail() { echo "FAIL: $*" >&2; exit 1; }
check="$tools_dir/deps_check.sh"
data="$tools_dir/testdata"
old_pins="$data/pins-1.4.0.sha256"
none="$work/none.txt"; : > "$none"

# 1. the jars of 1.4.0: 15 advisories (3 jackson-core, 11 jackson-databind, 1 snakeyaml), none accepted -> exit 1, each one listed, details read where recorded
out="$(bash "$check" --pins "$old_pins" --known "$none" --osv-response "$data/osv-querybatch-1.4.0.json" --details-dir "$data/vulns" 2>&1)"; code=$?
[[ $code -eq 1 ]] || fail "the 1.4.0 jars must fail the check, got $code: $out"
[[ "$(printf '%s\n' "$out" | grep -c '^  ADVISORY ')" == "15" ]] || fail "15 advisories expected: $out"
[[ "$out" == *"GHSA-h46c-h94j-95f3 CVE-2025-52999 [HIGH] jackson-core"* && "$out" == *"fixed: 2.15.0"* ]] || fail "the recorded detail (CVE, severity, fixed version) is not read: $out"
[[ "$out" == *"GHSA-mjmj-j48q-9wg2 CVE-2022-1471 [HIGH] snakeyaml"* && "$out" == *"15 not accepted"* && "$out" == *FAIL* ]] || fail "snakeyaml advisory or verdict missing: $out"

# 2. accepting each with a reason and a date: exit 0 and the lines say ACCEPTED; one left out -> exit 1
ids="$(printf '%s\n' "$out" | grep '^  ADVISORY ' | awk '{print $2}')"
coords_of() { case "$1" in
	GHSA-mjmj-j48q-9wg2) echo "org.yaml:snakeyaml:1.33" ;;
	GHSA-7hhh-6rmp-j9qf|GHSA-h46c-h94j-95f3|GHSA-r7wm-3cxj-wff9) echo "com.fasterxml.jackson.core:jackson-core:2.14.2" ;;
	*) echo "com.fasterxml.jackson.core:jackson-databind:2.14.2" ;;
esac; }
: > "$work/all.txt"
for id in $ids; do printf '%s %s | test acceptance: the module never calls that code | 2026-11-12\n' "$id" "$(coords_of "$id")" >> "$work/all.txt"; done
out2="$(bash "$check" --pins "$old_pins" --known "$work/all.txt" --osv-response "$data/osv-querybatch-1.4.0.json" 2>&1)"; code=$?
[[ $code -eq 0 && "$out2" == *"15 accepted"* && "$out2" == *ACCEPTED* && "$out2" != *"  ADVISORY "* ]] || fail "15 accepted advisories must pass (got $code): $out2"
grep -v 'GHSA-mjmj-j48q-9wg2' "$work/all.txt" > "$work/minus-one.txt"
bash "$check" --pins "$old_pins" --known "$work/minus-one.txt" --osv-response "$data/osv-querybatch-1.4.0.json" >/dev/null 2>&1; code=$?
[[ $code -eq 1 ]] || fail "one advisory left unaccepted must fail, got $code"
# an acceptance holds for that jar version only
sed 's/2.14.2/2.99.9/' "$work/all.txt" > "$work/other-version.txt"
bash "$check" --pins "$old_pins" --known "$work/other-version.txt" --osv-response "$data/osv-querybatch-1.4.0.json" >/dev/null 2>&1; code=$?
[[ $code -eq 1 ]] || fail "an acceptance written for another version must not count, got $code"

# 3. an acceptance without a date, or without a reason, is no acceptance: the file is refused (exit 2, CAT-DEPS-3)
printf 'GHSA-h46c-h94j-95f3 com.fasterxml.jackson.core:jackson-core:2.14.2 | why |\n' > "$work/nodate.txt"
out3="$(bash "$check" --pins "$old_pins" --known "$work/nodate.txt" --osv-response "$data/osv-querybatch-1.4.0.json" 2>&1)"; code=$?
[[ $code -eq 2 && "$out3" == *CAT-DEPS-3* ]] || fail "a dateless acceptance must be refused with CAT-DEPS-3, got $code: $out3"

# 4. the jars of 1.4.1 (the real pin file) against the recorded answer of the same day: no advisory, and a stale acceptance is reported without failing
out4="$(bash "$check" --osv-response "$data/osv-querybatch-1.4.1.json" --report-file "$work/report.txt" 2>&1)"; code=$?
[[ $code -eq 0 && "$out4" == *"0 not accepted"* && "$out4" == *"OK: no advisory"* ]] || fail "the 1.4.1 jars must pass on the recorded answer (got $code): $out4"
grep -q 'Advisory check of the embedded jars against OSV' "$work/report.txt" || fail "no report file written"
out5="$(bash "$check" --known "$work/all.txt" --osv-response "$data/osv-querybatch-1.4.1.json" 2>&1)"; code=$?
[[ $code -eq 0 && "$out5" == *STALE* ]] || fail "a stale acceptance must be reported (STALE) without failing, got $code: $out5"

# 5. the query sent to OSV holds package names and versions only, for the five pinned jars
query="$(python3 -I "$tools_dir/deps_check.py" query --pins "$tools_dir/embedded-jars.sha256")" || fail "query body"
[[ "$(printf '%s' "$query" | grep -o '"ecosystem": "Maven"' | wc -l | tr -d ' ')" == "5" && "$query" == *'"com.fasterxml.jackson.core:jackson-core"'* && "$query" == *'"version": "2.18.12"'* && "$query" == *'"org.yaml:snakeyaml"'* ]] || fail "query body: $query"
if printf '%s' "$query" | grep -Eq '[0-9a-f]{64}|/Users/'; then fail "the query holds a hash or a path: $query"; fi

# 6. OSV unreachable (a closed local port): refused (exit 3, CAT-DEPS-2) unless a NAMED waiver is given, which is written into the report
out6="$(EBX_OSV_URL=http://127.0.0.1:9 bash "$check" 2>&1)"; code=$?
[[ $code -eq 3 && "$out6" == *CAT-DEPS-2* && "$out6" == *EBX_DEPS_OFFLINE_WAIVER* ]] || fail "unreachable OSV without a waiver must exit 3 with CAT-DEPS-2, got $code: $out6"
out7="$(EBX_OSV_URL=http://127.0.0.1:9 EBX_DEPS_OFFLINE_WAIVER="test: no network" bash "$check" --report-file "$work/waived.txt" 2>&1)"; code=$?
[[ $code -eq 0 && "$out7" == *WAIVED* ]] || fail "the waiver must pass and say so, got $code: $out7"
grep -q 'were NOT checked' "$work/waived.txt" || fail "the waiver is not written into the report: $(cat "$work/waived.txt")"
grep -q 'test: no network' "$work/waived.txt" || fail "the waiver reason is not written into the report"

# 7. an answer that cannot be trusted refuses (exit 3, CAT-DEPS-4): paged, truncated, not JSON
printf '{"results":[{"vulns":[]},{"vulns":[]},{"vulns":[],"next_page_token":"x"},{"vulns":[]},{"vulns":[]}]}\n' > "$work/paged.json"
out8="$(bash "$check" --osv-response "$work/paged.json" 2>&1)"; code=$?
[[ $code -eq 3 && "$out8" == *CAT-DEPS-4* ]] || fail "a paged answer must refuse, got $code: $out8"
printf '{"results":[{"vulns":[]}]}\n' > "$work/short.json"
out9="$(bash "$check" --osv-response "$work/short.json" 2>&1)"; code=$?
[[ $code -eq 3 && "$out9" == *CAT-DEPS-4* ]] || fail "a short answer must refuse, got $code: $out9"
printf 'not json\n' > "$work/bad.json"
out10="$(bash "$check" --osv-response "$work/bad.json" 2>&1)"; code=$?
[[ $code -eq 3 && "$out10" == *CAT-DEPS-4* ]] || fail "an unreadable answer must refuse, got $code: $out10"

echo "PASS: tools/deps_check.sh (the 15 advisories of the 1.4.0 jars fail, acceptances need a reason, a date and the version, the 1.4.1 jars pass, unreachable OSV refuses unless waived by name, untrustworthy answers refuse)"
