#!/usr/bin/env bash
# Integration suite of the data catalog module (audit D-17): approval links, OpenLineage import, rights, lineage routes
# and MCP tools, against a DISPOSABLE or STAGING instance. It writes (a scratch source ITEST_<timestamp> and what an
# import under it creates, plus a temporary Access rights row) and removes everything again, also after a failure.
# Usage: tools/itest.sh <base-url>        e.g. tools/itest.sh https://staging.example.com
# Environment:
#   EBX_AUTH          user:password of an EBX administrator. REQUIRED.
#   EBX_AUTH_NOROLE   user:password of an account WITHOUT any catalog right (optional; without it the rights scenario is skipped).
#   ITEST_ALLOW_CLEAR_HTTP=1   send the passwords over plain http to a host that is not this machine (refused otherwise).
#   SSL_CERT_FILE     a CA file for an https instance with a private certificate (honoured by Python).
# The credentials stay in the environment of the python process: never on a command line, never in an output line.
# Exit status: 0 all scenarios passed (SKIP lines do not fail), 1 at least one FAIL, 2 usage or missing credentials.
# See docs/OPERATIONS.md, "Integration tests".
set -euo pipefail

base="${1:-}"
if [[ -z "$base" ]]; then
	sed -n 2,13p "$0"
	exit 2
fi
case "$base" in
http://*|https://*) ;;
*) echo "the base URL must start with http:// or https://" >&2; exit 2 ;;
esac
command -v python3 >/dev/null 2>&1 || { echo "itest.sh needs python3." >&2; exit 2; }
if [[ -z "${EBX_AUTH:-}" ]]; then
	echo "FAIL  EBX_AUTH (user:password of an EBX administrator) is not set: nothing was run" >&2
	exit 2
fi
here="$(cd "$(dirname "$0")" && pwd)"
exec python3 "$here/itest/run.py" "$base"
