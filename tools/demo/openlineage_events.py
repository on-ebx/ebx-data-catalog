#!/usr/bin/env python3
"""Posts dbt-style OpenLineage RunEvents for the demo warehouse to the catalog:
START then COMPLETE of the dbt model finance.revenue, with the column-level lineage of FINANCE.REVENUE
(the same computation as the view) and a schema facet. Usage: openlineage_events.py [--dry-run]"""
import os, json, sys, base64, urllib.request, uuid, datetime

URL = "http://localhost:8080/ebx-data-catalog/rest/v1/openlineage"
AUTH = "Basic " + base64.b64encode(os.environ.get("EBX_AUTH", "admin:admin").encode()).decode()
NS = "h2://localhost:9092/catalogdemo"           # = Source.lineageNamespace of DEMO_H2
PRODUCER = "https://github.com/OpenLineage/OpenLineage/tree/1.20.0/integration/dbt"
run_id = str(uuid.uuid4())
now = datetime.datetime.now(datetime.timezone.utc)


def field(name, src_table, src_field, subtype, description):
    return {name: {"inputFields": [{"namespace": NS, "name": src_table, "field": src_field,
                                    "transformations": [{"type": "DIRECT" if subtype == "IDENTITY" else "INDIRECT", "subtype": subtype, "description": description}]}]}}


col_lineage = {}
for name, tbl, fld, sub, desc in [
    ("ORDER_ID", "SALES.ORDERS", "ORDER_ID", "IDENTITY", "ORDER_ID"),
    ("ORDER_DATE", "SALES.ORDERS", "ORDER_DATE", "IDENTITY", "ORDER_DATE"),
    ("COUNTRY", "SALES.CUSTOMER", "COUNTRY", "JOIN", "C.COUNTRY via C.CUSTOMER_ID = O.CUSTOMER_ID"),
    ("SEGMENT", "SALES.CUSTOMER", "SEGMENT", "JOIN", "C.SEGMENT via C.CUSTOMER_ID = O.CUSTOMER_ID"),
    ("GROSS_PRICE", "SALES.ORDERS", "GROSS_PRICE", "IDENTITY", "GROSS_PRICE"),
    ("DISCOUNT", "SALES.ORDERS", "DISCOUNT", "IDENTITY", "DISCOUNT"),
    ("CURRENCY", "SALES.ORDERS", "CURRENCY", "IDENTITY", "CURRENCY"),
]:
    col_lineage.update(field(name, tbl, fld, sub, desc))
# NET_REVENUE has two input fields
col_lineage["NET_REVENUE"] = {"inputFields": [
    {"namespace": NS, "name": "SALES.ORDERS", "field": "GROSS_PRICE", "transformations": [{"type": "INDIRECT", "subtype": "TRANSFORMATION", "description": "NET_REVENUE = GROSS_PRICE - COALESCE(DISCOUNT, 0)"}]},
    {"namespace": NS, "name": "SALES.ORDERS", "field": "DISCOUNT", "transformations": [{"type": "INDIRECT", "subtype": "TRANSFORMATION", "description": "NET_REVENUE = GROSS_PRICE - COALESCE(DISCOUNT, 0)"}]}]}
# a brand-new downstream dataset the catalog has never scanned: a Power BI dataset fed by the model
col_lineage_bi = {"Net revenue": {"inputFields": [{"namespace": NS, "name": "FINANCE.REVENUE", "field": "NET_REVENUE",
                                                    "transformations": [{"type": "DIRECT", "subtype": "AGGREGATION", "description": "SUM(NET_REVENUE) by month"}]}]}}


def event(kind, when):
    return {
        "eventType": kind, "eventTime": when.isoformat().replace("+00:00", "Z"), "producer": PRODUCER,
        "schemaURL": "https://openlineage.io/spec/2-0-2/OpenLineage.json#/$defs/RunEvent",
        "run": {"runId": run_id},
        "job": {"namespace": "dbt://catalogdemo", "name": "model.catalogdemo.finance_revenue",
                "facets": {"documentation": {"description": "Net revenue per shipped or pending order (dbt model)"},
                           "sourceCodeLocation": {"type": "git", "url": "https://git.example.com/analytics/dbt/models/finance/revenue.sql"},
                           "jobType": {"integration": "DBT", "jobType": "MODEL", "processingType": "BATCH"}}},
        "inputs": [{"namespace": NS, "name": "SALES.ORDERS"}, {"namespace": NS, "name": "SALES.CUSTOMER"}],
        "outputs": [{"namespace": NS, "name": "FINANCE.REVENUE", "facets": {"columnLineage": {"fields": col_lineage}}}],
    }


bi_event = {
    "eventType": "COMPLETE", "eventTime": now.isoformat().replace("+00:00", "Z"), "producer": "https://example.com/powerbi-openlineage",
    "run": {"runId": str(uuid.uuid4())},
    "job": {"namespace": "powerbi://finance-workspace", "name": "refresh.RevenueDashboard"},
    "inputs": [{"namespace": NS, "name": "FINANCE.REVENUE"}],
    "outputs": [{"namespace": "powerbi://finance-workspace", "name": "Revenue dashboard",
                 "facets": {"schema": {"fields": [{"name": "Net revenue", "type": "decimal"}, {"name": "Month", "type": "date"}]},
                            "columnLineage": {"fields": col_lineage_bi}}}],
}

events = [event("START", now - datetime.timedelta(seconds=42)), event("COMPLETE", now), bi_event]
dry = "--dry-run" in sys.argv
req = urllib.request.Request(URL + ("?dryRun=true" if dry else ""), method="POST", data=json.dumps(events).encode(),
                             headers={"Authorization": AUTH, "Content-Type": "application/json"})
try:
    with urllib.request.urlopen(req, timeout=60) as r:
        print(r.status, json.dumps(json.loads(r.read()), indent=2, ensure_ascii=False))
except urllib.error.HTTPError as e:
    print(e.code, e.read().decode()[:2000])
