#!/usr/bin/env bash
# Creates / reloads the catalogdemo H2 database next to the Test instance's EBX repository, so the
# running H2 TCP server (port 9092, -baseDir .../ebxRepository/h2) serves it as
# jdbc:h2:tcp://localhost:9092/catalogdemo (user sa, empty password).
#
# Step 1 (catalogdemo.sql, the four base tables) is written in embedded mode, which is only safe
# while no other JVM has the file open: run it with EBX stopped, or skip it with --more-only.
# Step 2 (catalogdemo_more.sql, the 15 other tables and views) is additive and goes through the TCP
# server, so it can be replayed at any time while EBX runs.
set -euo pipefail
here="$(cd "$(dirname "$0")" && pwd)"
ws="${EBX_WORKSPACE:?set EBX_WORKSPACE to the ebx-ps-fasttrack folder of the FastTrack workspace}"
h2jar="$ws/ebx-ps-fasttrack-server/lib/h2.jar"
basedir="$ws/ebx-ps-fasttrack-home/home/ebxRepository/h2"
tcp="jdbc:h2:tcp://localhost:9092/catalogdemo"
if [[ "${1:-}" != "--more-only" ]]; then
  java -cp "$h2jar" org.h2.tools.RunScript -url "jdbc:h2:file:$basedir/catalogdemo;AUTO_SERVER=TRUE" -user sa -script "$here/catalogdemo.sql"
fi
java -cp "$h2jar" org.h2.tools.RunScript -url "$tcp" -user sa -script "$here/catalogdemo_more.sql"
java -cp "$h2jar" org.h2.tools.Shell -url "$tcp" -user sa -sql "SELECT TABLE_SCHEMA, TABLE_NAME, TABLE_TYPE FROM INFORMATION_SCHEMA.TABLES WHERE TABLE_SCHEMA IN ('SALES','FINANCE','HR','PRODUCT','MARKETING','REFERENCE') ORDER BY 1,2; SELECT (SELECT COUNT(*) FROM SALES.CUSTOMER) CUSTOMERS, (SELECT COUNT(*) FROM SALES.ORDERS) ORDERS, (SELECT COUNT(*) FROM SALES.ORDER_LINE) ORDER_LINES, (SELECT COUNT(*) FROM FINANCE.INVOICE) INVOICES, (SELECT COUNT(*) FROM MARKETING.LEAD) LEADS, (SELECT COUNT(*) FROM PRODUCT.PRODUCT) PRODUCTS"
