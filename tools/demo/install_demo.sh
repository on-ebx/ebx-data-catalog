#!/usr/bin/env bash
# One-shot installation of the sample data, on an instance where the module runs with its default
# settings (no -Debx.catalog.seedDemo): H2 warehouse, demo connector and source, scan / sample /
# profile flows, ownership and glossary, lineage and pipelines, then the ON EBX instance itself (seed_ebx.py) scanned live through the EBX connector, the
# Company 360 output port to Snowflake (seed_ports.py, lot 25 - needs the Snowflake connector configured and the
# OutputPort/ProductField tables deployed, skipped otherwise), and the OpenLineage sink + publication flow that
# make the marketplace follow the data flows (seed_publication.py). Every step is idempotent, so the
# script can be replayed. Prerequisites: EBX up with ebx-connectors and ebx-data-catalog, the H2 TCP
# server of the Test instance on 9092, admin:admin (override with EBX_URL / EBX_AUTH).
#
#   install_demo.sh            # everything
#   install_demo.sh --no-h2    # skip the H2 load (database already there)
set -euo pipefail
here="$(cd "$(dirname "$0")" && pwd)"
export EBX_URL="${EBX_URL:-http://localhost:8080}" EBX_AUTH="${EBX_AUTH:-admin:admin}"

step() { printf '\n== %s\n' "$*"; }

if [[ "${1:-}" != "--no-h2" ]]; then
  step "1/12 H2 warehouse (catalogdemo.sql + catalogdemo_more.sql)"
  if pgrep -f "org.apache.catalina.startup.Bootstrap" >/dev/null 2>&1; then
    echo "EBX is running: the base tables are only rebuilt with EBX stopped; loading the additive part." ; "$here/load_demo.sh" --more-only
  else
    "$here/load_demo.sh"
  fi
fi
step "2/12 people (owners, stewards, experts) then the demo connector and source (fires the flow generation)"; python3 "$here/seed_people.py"; python3 "$here/seed_source.py"
step "3/12 scan: tables, views and columns";                        "$here/run_flow.sh" scan
step "4/12 sample: values for the classification";                 "$here/run_flow.sh" sample
step "5/12 profile: one snapshot per column";                      "$here/run_flow.sh" profile
step "6/12 ownership, glossary, products, lineage, history";        python3 "$here/seed_lineage.py"; python3 "$here/seed_products.py"; python3 "$here/seed_more.py" | tail -3
step "7/12 OpenLineage: dbt, Airflow and Power BI runs";           python3 "$here/openlineage_events.py" | head -12; python3 "$here/openlineage_more.py" | head -12
step "8/12 13 days of profile history (sparklines, drift baseline)"; python3 "$here/seed_history.py" | tail -1; "$here/run_flow.sh" profile
step "9/12 the ON EBX instance itself: domains, 178 tables of the master data, glossary, products, lineage"; python3 "$here/seed_ebx.py" --quiet | tail -2
step "10/12 output port Company 360 -> Snowflake (lot 25; needs the Snowflake connector configured and the OutputPort/ProductField tables deployed)"
python3 "$here/seed_ports.py" --import-mapping || echo "  (output port skipped: Snowflake connector not configured, or OutputPort/ProductField not deployed yet - see tools/demo/company360_snowflake_mapping.json)"
step "11/12 live EBX source, OpenLineage sink, publication flow Companies -> REFERENCE.COMPANY"; python3 "$here/seed_publication.py" | tail -4
if "$here/run_flow.sh" scan 500 EBX_TEST >/dev/null 2>&1; then "$here/run_flow.sh" lineage 500 EBX_TEST; else echo "  (scan of EBX_TEST skipped: ebx-connectors build of 2026-09-13 not loaded yet)"; fi
step "12/12 the DataMarketplace perspective (created through ebx-perspective-admin, or completed)"
python3 "$here/../perspective/perspective.py" || echo "  (perspective not installed: see the message above)"
printf '\nDone. Open the DataMarketplace perspective. Optional: webhook_receiver.py (local Slack stand-in) and demo_break.sh for the live incidents.\n'
