#!/usr/bin/env python3
"""Demo lineage and ownership for the catalogdemo source, written through Data Services.

Run AFTER the first scan of DEMO_H2 (the Asset and Column rows must exist). Idempotent: an edge that
already exists (same endpoints) is skipped. Sets owners on the demo assets so that impact alerts name
someone, and records how FINANCE.REVENUE is computed from SALES.ORDERS and SALES.CUSTOMER
(origin MANUAL — lot 4 replaces this with OpenLineage events).
"""
import os, json, sys, urllib.request, base64

BASE = "http://localhost:8080/ebx-dataservices/rest/data/v1/BDataCatalog/DataCatalog/root"
AUTH = "Basic " + base64.b64encode(os.environ.get("EBX_AUTH", "admin:admin").encode()).decode()
SOURCE = "DEMO_H2"

OWNERS = {  # qualifiedName -> (owner, steward, expert, domain, refresh, sla)
    "SALES.CUSTOMER": ("crm-team@corp.example", "marie.martin@corp.example", "jean.bernard@corp.example", "CUSTOMER", "HOURLY", "Replicated from the CRM every hour"),
    "SALES.ORDERS": ("sales-ops@corp.example", "marie.martin@corp.example", "jean.bernard@corp.example", "SALES", "HOURLY", "Replicated from the e-shop every hour"),
    "FINANCE.REVENUE": ("finance-bi@corp.example", "sophie.dubois@corp.example", "luc.rossi@corp.example", "FINANCE", "DAILY", "Available by 07:00 every working day"),
    "HR.EMPLOYEE": ("hr-data@corp.example", "anna.schmidt@corp.example", "karim.garcia@corp.example", "HR", "DAILY", "Payroll extract, nightly"),
}

# (from qualified.column, to qualified.column, transformation type, expression)
EDGES = [
    ("SALES.ORDERS.ORDER_ID", "FINANCE.REVENUE.ORDER_ID", "IDENTITY", "ORDER_ID"),
    ("SALES.ORDERS.ORDER_DATE", "FINANCE.REVENUE.ORDER_DATE", "IDENTITY", "ORDER_DATE"),
    ("SALES.CUSTOMER.COUNTRY", "FINANCE.REVENUE.COUNTRY", "JOIN", "C.COUNTRY via C.CUSTOMER_ID = O.CUSTOMER_ID"),
    ("SALES.CUSTOMER.SEGMENT", "FINANCE.REVENUE.SEGMENT", "JOIN", "C.SEGMENT via C.CUSTOMER_ID = O.CUSTOMER_ID"),
    ("SALES.ORDERS.GROSS_PRICE", "FINANCE.REVENUE.GROSS_PRICE", "IDENTITY", "GROSS_PRICE"),
    ("SALES.ORDERS.DISCOUNT", "FINANCE.REVENUE.DISCOUNT", "IDENTITY", "DISCOUNT"),
    ("SALES.ORDERS.GROSS_PRICE", "FINANCE.REVENUE.NET_REVENUE", "TRANSFORMATION", "NET_REVENUE = GROSS_PRICE - COALESCE(DISCOUNT, 0)"),
    ("SALES.ORDERS.DISCOUNT", "FINANCE.REVENUE.NET_REVENUE", "TRANSFORMATION", "NET_REVENUE = GROSS_PRICE - COALESCE(DISCOUNT, 0)"),
    ("SALES.ORDERS.CURRENCY", "FINANCE.REVENUE.CURRENCY", "IDENTITY", "CURRENCY"),
    ("SALES.ORDERS.STATUS", "FINANCE.REVENUE.ORDER_ID", "FILTER", "WHERE O.STATUS <> 'CANCELLED'"),
]


def call(method, path, body=None):
    req = urllib.request.Request(BASE + path, method=method, headers={"Authorization": AUTH, "Content-Type": "application/json"},
                                 data=None if body is None else json.dumps(body).encode())
    try:
        with urllib.request.urlopen(req, timeout=30) as r:
            raw = r.read()
            return r.status, (json.loads(raw) if raw else None)
    except urllib.error.HTTPError as e:
        return e.code, e.read().decode()[:300]


def upsert(table, key_field, key, content):
    """Audit D-07: a record is addressed by its natural key in the body (POST ?updateOrInsert=true, partial update),
    never in the URL: an asset key (source:qualifiedName) can hold slashes, which Tomcat refuses encoded in a path."""
    content = dict(content)
    content[key_field] = {"content": key}
    return call("POST", f"/{table}?updateOrInsert=true", {"rows": [{"content": content}]})


def rows(table, page=1000):
    status, data = call("GET", f"/{table}?pageSize={page}")
    if status != 200:
        sys.exit(f"GET {table}: {status} {data}")
    return [{k: v.get("content") for k, v in r["content"].items()} for r in data["rows"]]


assets = {a["qualifiedName"]: a for a in rows("Asset") if a.get("source") == SOURCE}
columns = {}
for c in rows("Column"):
    a = next((q for q, x in assets.items() if x["assetKey"] == c["asset"]), None)
    if a:
        columns[a + "." + c["name"]] = c
if not assets:
    sys.exit("no asset for source %s: run the scan flow first" % SOURCE)

for qn, (owner, steward, expert, domain, refresh, sla) in OWNERS.items():
    a = assets.get(qn)
    if not a:
        print("asset missing:", qn); continue
    body = {"owner": {"content": owner}, "steward": {"content": steward}, "technicalExpert": {"content": expert},
            "domain": {"content": domain}, "refreshFrequency": {"content": refresh}, "slaDescription": {"content": sla}}
    print("upsert Asset", qn, upsert("Asset", "assetKey", a["assetKey"], body)[0])

existing = {e["edgeKey"] for e in rows("LineageEdge")}
new_rows = []
for src, dst, kind, expr in EDGES:
    cs, cd = columns.get(src), columns.get(dst)
    if not cs or not cd:
        print("column missing:", src if not cs else dst); continue
    edge_key = cs["columnKey"] + ">" + cd["columnKey"]  # the primary key (audit D-07), as the platform lineage flows write it
    if edge_key in existing:
        continue
    new_rows.append({"content": {"edgeKey": {"content": edge_key},
        "fromAsset": {"content": cs["asset"]}, "fromColumn": {"content": cs["columnKey"]},
        "toAsset": {"content": cd["asset"]}, "toColumn": {"content": cd["columnKey"]},
        "transformationType": {"content": kind}, "transformation": {"content": expr}, "origin": {"content": "MANUAL"},
        "confidence": {"content": 100}, "active": {"content": True},
        "firstSeen": {"content": "2026-09-12T15:00:00"}, "lastSeen": {"content": "2026-09-12T15:00:00"}}})
if new_rows:
    print("POST LineageEdge x%d:" % len(new_rows), call("POST", "/LineageEdge", {"rows": new_rows}))
else:
    print("lineage already present")
