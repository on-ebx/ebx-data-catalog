#!/usr/bin/env bash
# Asks OSV (https://osv.dev, the public vulnerability database) for the advisories published against each jar the war embeds (audit X3-08) and fails on
# any that tools/DEPS-KNOWN.txt does not accept. Only the Maven coordinates and versions of the jars are sent, nothing else.
#
# Usage: tools/deps_check.sh [--pins FILE] [--known FILE] [--report-file FILE] [--osv-response FILE [--details-dir DIR]]
#   --pins FILE          the pin file whose third column holds the coordinates (default tools/embedded-jars.sha256)
#   --known FILE         the accepted advisories (default tools/DEPS-KNOWN.txt)
#   --report-file FILE   also writes the outcome there (tools/package.sh puts it in the package)
#   --osv-response FILE  use a RECORDED answer of POST /v1/querybatch instead of the network (the offline test of this script; the package never does)
#   --details-dir DIR    with --osv-response: recorded GET /v1/vulns/<id> answers, DIR/<id>.json, for the severity and the fixed versions
# Environment: EBX_OSV_URL (default https://api.osv.dev), EBX_DEPS_OFFLINE_WAIVER="<reason>": the NAMED waiver that lets a run without network pass.
# Exit codes: 0 no advisory that is not accepted (or the waiver was used: the output says so), 1 an advisory that is not accepted, 2 usage or a malformed
# file, 3 OSV could not be reached (CAT-DEPS-2) and no waiver was given, or its answer cannot be read in full (CAT-DEPS-4).
# curl does the HTTPS (the Python of a workstation may have no root certificates); Python only reads files.
set -euo pipefail

tools_dir="$(cd "$(dirname "$0")" && pwd)"
pins="$tools_dir/embedded-jars.sha256"
known="$tools_dir/DEPS-KNOWN.txt"
report_file=""
recorded=""
details_dir=""
while [[ $# -gt 0 ]]; do
	case "$1" in
		--pins) pins="${2:-}"; shift 2 ;;
		--known) known="${2:-}"; shift 2 ;;
		--report-file) report_file="${2:-}"; shift 2 ;;
		--osv-response) recorded="${2:-}"; shift 2 ;;
		--details-dir) details_dir="${2:-}"; shift 2 ;;
		*) echo "CAT-DEPS-1: unknown argument '$1' (see the header of tools/deps_check.sh)." >&2; exit 2 ;;
	esac
done
[[ -f "$pins" ]] || { echo "CAT-DEPS-1: pin file '$pins' not found." >&2; exit 2; }
command -v python3 >/dev/null 2>&1 || { echo "CAT-DEPS-1: deps_check.sh needs python3 (it reads files; curl does the network)." >&2; exit 2; }
py() { python3 -I "$tools_dir/deps_check.py" "$@"; }

work="$(mktemp -d "${TMPDIR:-/tmp}/catalog-deps.XXXXXX")"
trap 'rm -rf "$work"' EXIT
base="${EBX_OSV_URL:-https://api.osv.dev}"
base="${base%/}"

py query --pins "$pins" > "$work/query.json" || exit 2
if [[ -n "$recorded" ]]; then
	[[ -f "$recorded" ]] || { echo "CAT-DEPS-1: recorded answer '$recorded' not found." >&2; exit 2; }
	cp "$recorded" "$work/answer.json"
	[[ -z "$details_dir" ]] || cp -R "$details_dir/." "$work/details/" 2>/dev/null || mkdir -p "$work/details"
else
	if ! curl -sS --fail --max-time 30 -X POST -H 'Content-Type: application/json' --data-binary "@$work/query.json" "$base/v1/querybatch" -o "$work/answer.json" 2> "$work/curl.err"; then
		reason="$(tr '\n' ' ' < "$work/curl.err")"
		if [[ -n "${EBX_DEPS_OFFLINE_WAIVER:-}" ]]; then
			text="WAIVED: the advisories were NOT checked against OSV on $(date -u '+%Y-%m-%d'): $reason. Waiver (EBX_DEPS_OFFLINE_WAIVER): ${EBX_DEPS_OFFLINE_WAIVER}"
			echo "CAT-DEPS-2 (waived): OSV was not reached ($reason)."
			echo "$text"
			[[ -z "$report_file" ]] || printf '%s\n' "$text" > "$report_file"
			exit 0
		fi
		echo "CAT-DEPS-2: OSV ($base) could not be reached: $reason" >&2
		echo "A package is not built without the advisory check. With network access run it again; without, name the waiver: EBX_DEPS_OFFLINE_WAIVER=\"<why>\" (it is written into the package)." >&2
		exit 3
	fi
	# the details of each advisory (severity, fixed version): best effort, for the report only; the decision is taken on the identifiers
	mkdir -p "$work/details"
	for id in $(py ids --answer "$work/answer.json"); do
		curl -sS --fail --max-time 30 "$base/v1/vulns/$id" -o "$work/details/$id.json" 2>/dev/null || rm -f "$work/details/$id.json"
	done
fi
mkdir -p "$work/details"
code=0
py evaluate --pins "$pins" --known "$known" --answer "$work/answer.json" --details "$work/details" ${report_file:+--report-file "$report_file"} || code=$?
exit "$code"
