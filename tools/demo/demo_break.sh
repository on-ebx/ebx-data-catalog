#!/usr/bin/env bash
# Live incidents for the demo, on the catalogdemo H2 database, each followed by the flow that
# lets the catalog notice it. Every incident has its undo.
#
#   demo_break.sh type-change      # FINANCE.INVOICE.AMOUNT_INCL_TAX becomes VARCHAR, then scan
#                                  #   -> TYPE_CHANGE alert, impact FINANCE.PAYMENT.AMOUNT + Order to cash, sent to the chat webhook
#   demo_break.sh type-restore     # back to DECIMAL(12,2), then scan (one more alert: the type changed again)
#   demo_break.sh drift            # SALES.CUSTOMER.PHONE: 20 % -> ~47 % of nulls, then profile
#                                  #   -> DRIFT alert (needs a previous day's snapshot: the profile flow must have run at least once before today)
#   demo_break.sh drift-restore    # phones back, then profile (today's snapshot is rewritten, the flag clears)
#   demo_break.sh new-column       # adds MARKETING.LEAD.GDPR_DELETE_REQUESTED_AT, then scan -> a new column, unclassified
#   demo_break.sh new-column-drop  # drops it, then scan
set -euo pipefail
here="$(cd "$(dirname "$0")" && pwd)"
ws="${EBX_WORKSPACE:?set EBX_WORKSPACE to the ebx-ps-fasttrack folder of the FastTrack workspace}"
h2jar="$ws/ebx-ps-fasttrack-server/lib/h2.jar"
url="jdbc:h2:tcp://localhost:9092/catalogdemo"
sql() { java -cp "$h2jar" org.h2.tools.Shell -url "$url" -user sa -sql "$1" | grep -v '^$' | tail -4; }

case "${1:-}" in
  type-change)
    sql "ALTER TABLE FINANCE.INVOICE ALTER COLUMN AMOUNT_INCL_TAX SET DATA TYPE VARCHAR(20); SELECT DATA_TYPE FROM INFORMATION_SCHEMA.COLUMNS WHERE TABLE_SCHEMA='FINANCE' AND TABLE_NAME='INVOICE' AND COLUMN_NAME='AMOUNT_INCL_TAX'"
    "$here/run_flow.sh" scan ;;
  type-restore)
    sql "ALTER TABLE FINANCE.INVOICE ALTER COLUMN AMOUNT_INCL_TAX SET DATA TYPE DECIMAL(12,2); SELECT DATA_TYPE FROM INFORMATION_SCHEMA.COLUMNS WHERE TABLE_SCHEMA='FINANCE' AND TABLE_NAME='INVOICE' AND COLUMN_NAME='AMOUNT_INCL_TAX'"
    "$here/run_flow.sh" scan ;;
  drift)
    # 20 % -> ~73 % of nulls: the drift rule needs >= 0.05 absolute AND >= 3x relative
    sql "UPDATE SALES.CUSTOMER SET PHONE = NULL WHERE MOD(CUSTOMER_ID, 3) <> 0; SELECT COUNT(*) AS NULL_PHONES FROM SALES.CUSTOMER WHERE PHONE IS NULL"
    "$here/run_flow.sh" profile ;;
  drift-restore)
    # same formula as catalogdemo.sql (X there is a BIGINT: cast, or 15485863 * id overflows INT)
    sql "UPDATE SALES.CUSTOMER SET PHONE = CASE WHEN MOD(CUSTOMER_ID, 5) = 0 THEN NULL ELSE '+33 6 ' || LPAD(CAST(MOD(CAST(CUSTOMER_ID AS BIGINT) * 7919, 100) AS VARCHAR), 2, '0') || ' ' || LPAD(CAST(MOD(CAST(CUSTOMER_ID AS BIGINT) * 104729, 100) AS VARCHAR), 2, '0') || ' ' || LPAD(CAST(MOD(CAST(CUSTOMER_ID AS BIGINT) * 1299709, 100) AS VARCHAR), 2, '0') || ' ' || LPAD(CAST(MOD(CAST(CUSTOMER_ID AS BIGINT) * 15485863, 100) AS VARCHAR), 2, '0') END; SELECT COUNT(*) AS NULL_PHONES FROM SALES.CUSTOMER WHERE PHONE IS NULL"
    "$here/run_flow.sh" profile ;;
  new-column)
    sql "ALTER TABLE MARKETING.LEAD ADD COLUMN IF NOT EXISTS GDPR_DELETE_REQUESTED_AT TIMESTAMP; UPDATE MARKETING.LEAD SET GDPR_DELETE_REQUESTED_AT = DATEADD('DAY', -MOD(LEAD_ID, 40), TIMESTAMP '2026-09-10 10:00:00') WHERE MOD(LEAD_ID, 50) = 0; SELECT COUNT(*) AS REQUESTS FROM MARKETING.LEAD WHERE GDPR_DELETE_REQUESTED_AT IS NOT NULL"
    "$here/run_flow.sh" scan ;;
  new-column-drop)
    sql "ALTER TABLE MARKETING.LEAD DROP COLUMN IF EXISTS GDPR_DELETE_REQUESTED_AT; SELECT COUNT(*) FROM INFORMATION_SCHEMA.COLUMNS WHERE TABLE_NAME='LEAD'"
    "$here/run_flow.sh" scan ;;
  *) sed -n 2,14p "$0"; exit 2 ;;
esac
