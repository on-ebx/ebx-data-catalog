#!/usr/bin/env bash
# Runs one Connectors flow of the demo source by its label and waits for it, through
# POST /ebx-connectors/rest/v1/sync/<mappingId> (feed branch, ebx-connectors build of 2026-09-13 or later).
# Usage: run_flow.sh scan|profile|sample|lineage [max] [SOURCE]   (default max 500, source DEMO_H2;
#        e.g. run_flow.sh scan 500 EBX_TEST for the ON EBX instance itself)
set -euo pipefail
EBX="${EBX_URL:-http://localhost:8080}"
AUTH="${EBX_AUTH:-admin:admin}"
source="${3:-DEMO_H2}"
case "${1:-}" in
  scan) label="Catalog scan: $source" ;;
  profile) label="Catalog profile: $source" ;;
  sample) label="Catalog sample: $source" ;;
  lineage) label="Catalog lineage: $source" ;;
  *) echo "usage: $0 scan|profile|sample|lineage [max] [SOURCE]" >&2; exit 2 ;;
esac
max="${2:-500}"
id=$(curl -s -u "$AUTH" "$EBX/ebx-connectors/rest/v1/mappings" | python3 -c "
import sys, json
for m in json.load(sys.stdin).get('mappings', []):
    if m.get('label') == '$label': print(m['id'])" | head -1)
[[ -n "$id" ]] || { echo "flow '$label' not found: run seed_source.py (DEMO_H2) or seed_publication.py (EBX_TEST) first" >&2; exit 3; }
echo "running $label (mapping $id, max $max)"
curl -s -u "$AUTH" -X POST "$EBX/ebx-connectors/rest/v1/sync/$id?max=$max" | python3 -c "
import sys, json
d = json.load(sys.stdin)
d.pop('results', None); d.pop('calls', None)
print(json.dumps(d, ensure_ascii=False)[:600])"
