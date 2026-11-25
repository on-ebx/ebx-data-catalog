#!/usr/bin/env python3
"""Lineage at volume: a hub asset with 60 upstream and 110 downstream assets, to check the Lineage tab.

Creates, through Data Services, 7 sources VOLUME_* (inactive, no connector: no flow is generated), 6
jobs (namespace volume-test), the hub VOLUME.HUB_ORDERS (8 columns), 60 upstream assets over 4
sources (120 column edges into the hub), 80 downstream assets over 3 sources (240 column edges out of
the hub), 20 reports fed by the views (depth 2) and 5 spreadsheets fed by the reports (depth 3).
Origins MANUAL / OPENLINEAGE / PLATFORM, so the origin chips and the job select have something to do.

Idempotent (keys: assetKey, columnKey, edgeKey, job namespace+name). `--undo` removes everything it
created, record by record with REST DELETE (edges, columns, assets, jobs, sources).
"""
import base64, json, os, sys, urllib.error, urllib.parse, urllib.request

BASE = "http://localhost:8080/ebx-dataservices/rest/data/v1/BDataCatalog/DataCatalog/root"
AUTH = "Basic " + base64.b64encode(b"admin:admin").decode()
NOW = "2026-09-13T22:30:00"
JOB_NS = "volume-test"
PREFIX = "VOLUME_"
UI = "http://localhost:8080/ebx-ui/ui/custom/DataMarketplace/data/BDataCatalog/DataCatalog/root/Asset?workspaceDisplay="

SOURCES = {  # id -> (label, platform)
    "VOLUME_SAP": ("Volume test - SAP ECC", "SAP"),
    "VOLUME_CRM": ("Volume test - Salesforce", "SALESFORCE"),
    "VOLUME_KAFKA": ("Volume test - Kafka", "KAFKA"),
    "VOLUME_FILES": ("Volume test - file drops", "FILES"),
    "VOLUME_SNOWFLAKE": ("Volume test - Snowflake", "SNOWFLAKE"),
    "VOLUME_POWERBI": ("Volume test - Power BI", "BI"),
    "VOLUME_API": ("Volume test - partner APIs", "OTHER"),
}
JOBS = {  # name -> orchestrator
    "sap_extract": "AIRFLOW", "crm_sync": "AIRFLOW", "kafka_ingest": "SPARK",
    "dbt_marts": "DBT", "powerbi_refresh": "POWERBI", "api_publish": "OTHER",
}
HUB = ("VOLUME_SNOWFLAKE", "VOLUME.HUB_ORDERS", "TABLE",
       ["ORDER_ID", "CUSTOMER_ID", "PRODUCT_ID", "ORDER_DATE", "QUANTITY", "NET_AMOUNT", "CURRENCY", "CHANNEL"])
# (source, schema, kind, count, columns, origin, job)
UPSTREAM = [
    ("VOLUME_SAP", "SAP", "TABLE", 25, ["MANDT_KEY", "DOC_NUMBER", "AMOUNT"], "PLATFORM", "sap_extract"),
    ("VOLUME_CRM", "CRM", "TABLE", 15, ["SF_ID", "ACCOUNT_CODE", "OPPORTUNITY_AMOUNT"], "OPENLINEAGE", "crm_sync"),
    ("VOLUME_KAFKA", "EVENTS", "TOPIC", 12, ["EVENT_ID", "ORDER_REF", "PAYLOAD_AMOUNT"], "OPENLINEAGE", "kafka_ingest"),
    ("VOLUME_FILES", "DROP", "FILE", 8, ["LINE_ID", "PARTNER_CODE", "VALUE"], "MANUAL", None),
]
DOWNSTREAM = [
    ("VOLUME_SNOWFLAKE", "MART", "VIEW", 40, ["KEY", "DIMENSION", "MEASURE", "LOAD_DATE"], "OPENLINEAGE", "dbt_marts"),
    ("VOLUME_POWERBI", "Sales workspace", "DASHBOARD", 30, ["Visual key", "Axis", "Value"], "PLATFORM", "powerbi_refresh"),
    ("VOLUME_API", "partner-api", "API", 10, ["id", "code", "amount"], "MANUAL", "api_publish"),
]
TYPES = ["STRING", "STRING", "DECIMAL", "DATE"]


def call(method, path, body=None):
    req = urllib.request.Request(BASE + path, method=method, headers={"Authorization": AUTH, "Content-Type": "application/json"},
                                 data=None if body is None else json.dumps(body).encode())
    try:
        with urllib.request.urlopen(req, timeout=60) as r:
            raw = r.read()
            return r.status, (json.loads(raw) if raw else None)
    except urllib.error.HTTPError as e:
        return e.code, e.read().decode(errors="replace")[:300]


def rows(table, flt=None):
    out, page = [], f"/{table}?pageSize=10000" + ("&filter=" + urllib.parse.quote(flt) if flt else "")
    status, data = call("GET", page)
    if status != 200:
        sys.exit(f"GET {table}: {status} {data}")
    out.extend({k: v.get("content") for k, v in r["content"].items()} for r in data["rows"])
    return out


def body(fields):
    return {"content": {k: {"content": v} for k, v in fields.items() if v is not None}}


def post(table, items, label):
    for i in range(0, len(items), 200):
        s, d = call("POST", f"/{table}", {"rows": items[i:i + 200]})
        if s not in (200, 201):
            sys.exit(f"POST {table} ({label}): {s} {d}")


def undo():
    assets = [a for a in rows("Asset") if str(a.get("source") or "").startswith(PREFIX)]
    keys = {a["assetKey"] for a in assets}
    edges = [e for e in rows("LineageEdge") if e.get("fromAsset") in keys or e.get("toAsset") in keys]
    columns = [c for c in rows("Column") if c.get("asset") in keys]
    jobs = [j for j in rows("Job") if j.get("namespace") == JOB_NS]
    # audit D-07: the record of a URL is its natural key (edgeKey, columnKey, assetKey), percent-encoded; Job keeps its id
    for table, field, items in (("LineageEdge", "edgeKey", edges), ("Column", "columnKey", columns), ("Asset", "assetKey", assets), ("Job", "id", jobs)):
        bad = [s for s in (call("DELETE", f"/{table}/{urllib.parse.quote(str(x[field]), safe='')}")[0] for x in items) if s not in (200, 204)]
        print(f"{table}: {len(items)} deleted" + (f", {len(bad)} failed" if bad else ""))
    for sid in SOURCES:
        print("Source", sid, call("DELETE", f"/Source/{sid}")[0])


def main():
    if "--undo" in sys.argv:
        return undo()

    existing_sources = {s["id"] for s in rows("Source")}
    new = [body({"id": sid, "label": label, "platform": platform, "environment": "TEST", "active": False,
                 "description": "Synthetic source for the lineage volume test (seed_lineage_volume.py)."})
           for sid, (label, platform) in SOURCES.items() if sid not in existing_sources]
    if new:
        post("Source", new, "sources")
    print("Sources:", len(SOURCES), f"({len(new)} new)")

    # lot 17: the owners of the synthetic assets are People (foreign keys), created before the assets
    sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
    from seed_people import ensure
    teams = sorted({f"team-{sid[7:].lower()}@corp.example" for sid in SOURCES})
    print("People: %d created, %d refreshed, %d failed" % ensure([(t, "Volume test " + t[5:].split("@")[0].upper() + " team", "TEAM", "Volume test", None) for t in teams]))

    existing_jobs = {j["name"] for j in rows("Job") if j.get("namespace") == JOB_NS}
    new = [body({"namespace": JOB_NS, "name": n, "orchestrator": o, "lastRunAt": NOW, "lastRunStatus": "COMPLETE"})
           for n, o in JOBS.items() if n not in existing_jobs]
    if new:
        post("Job", new, "jobs")
    job_ids = {j["name"]: str(j["id"]) for j in rows("Job") if j.get("namespace") == JOB_NS}

    # assets: (source, qualifiedName, kind, columns)
    plan = [HUB]
    groups = {}
    for spec, direction in [(s, "up") for s in UPSTREAM] + [(s, "down") for s in DOWNSTREAM]:
        source, schema, kind, count, cols, origin, job = spec
        names = [f"{schema}.{kind.lower()}_{i:03d}" for i in range(1, count + 1)]
        groups[(direction, source)] = (names, cols, origin, job)
        plan += [(source, n, kind, cols) for n in names]
    reports = [f"Sales workspace.report_{i:03d}" for i in range(1, 21)]
    sheets = [f"DROP.finance_sheet_{i:02d}.xlsx" for i in range(1, 6)]
    plan += [("VOLUME_POWERBI", n, "REPORT", ["Key", "Value"]) for n in reports]
    plan += [("VOLUME_FILES", n, "FILE", ["Key", "Value"]) for n in sheets]

    existing = {a["assetKey"] for a in rows("Asset", "starts-with(./source,'VOLUME_')") if a.get("assetKey")}
    new = []
    for i, (source, qn, kind, cols) in enumerate(plan):
        key = f"{source}:{qn}"
        if key in existing:
            continue
        new.append(body({"source": source, "kind": kind, "qualifiedName": qn, "assetKey": key, "schemaName": qn.rsplit(".", 1)[0],
                         "physicalName": qn.rsplit(".", 1)[-1], "businessName": qn.rsplit(".", 1)[-1].replace("_", " ").title(),
                         "description": "Synthetic asset for the lineage volume test (seed_lineage_volume.py).",
                         "domain": "SALES", "owner": f"team-{source[7:].lower()}@corp.example", "status": "ACTIVE",
                         "queryCount30d": (i * 37) % 500, "firstSeen": NOW, "lastSeen": NOW}))
    if new:
        post("Asset", new, "assets")
    assets = {a["assetKey"]: a for a in rows("Asset", "starts-with(./source,'VOLUME_')")}
    print("Assets:", len(plan), f"({len(new)} new)")

    existing = {c["columnKey"] for c in rows("Column", "starts-with(./columnKey,'VOLUME_')") if c.get("columnKey")}
    new = []
    for source, qn, kind, cols in plan:
        a = assets[f"{source}:{qn}"]
        for pos, name in enumerate(cols, 1):
            key = f"{source}:{qn}.{name}"
            if key not in existing:
                new.append(body({"asset": a["assetKey"], "name": name, "columnKey": key, "position": pos, "dataType": TYPES[(pos - 1) % 4],
                                 "nullable": True, "primaryKey": pos == 1, "status": "ACTIVE", "firstSeen": NOW, "lastSeen": NOW}))
    if new:
        post("Column", new, "columns")
    columns = {c["columnKey"]: c for c in rows("Column", "starts-with(./columnKey,'VOLUME_')")}
    print("Columns:", len(columns), f"({len(new)} new)")

    existing = {e["edgeKey"] for e in rows("LineageEdge") if (e.get("edgeKey") or "").startswith("VOLUME_")}
    edges = []

    def edge(src_key, dst_key, kind, expr, origin, job):
        key = f"{src_key}>{dst_key}"
        cs, cd = columns[src_key], columns[dst_key]
        if key in existing:
            return
        existing.add(key)
        edges.append(body({"edgeKey": key, "fromAsset": cs["asset"], "fromColumn": cs["columnKey"], "toAsset": cd["asset"], "toColumn": cd["columnKey"],
                           "transformationType": kind, "transformation": expr, "origin": origin, "confidence": 90, "active": True,
                           "firstSeen": NOW, "lastSeen": NOW, "job": job_ids.get(job) if job else None}))

    hub_source, hub_qn, _, hub_cols = HUB
    hub = lambda i: f"{hub_source}:{hub_qn}.{hub_cols[i % len(hub_cols)]}"
    n = 0
    for (direction, source), (names, cols, origin, job) in groups.items():
        for name in names:
            n += 1
            if direction == "up":
                edge(f"{source}:{name}.{cols[0]}", hub(n), "IDENTITY", f"{cols[0]} -> {hub_cols[n % 8]}", origin, job)
                edge(f"{source}:{name}.{cols[2]}", hub(n + 5), "TRANSFORMATION", f"cast({cols[2]} as decimal(18,2))", origin, job)
            else:
                edge(hub(0), f"{source}:{name}.{cols[0]}", "IDENTITY", "ORDER_ID", origin, job)
                edge(hub(n), f"{source}:{name}.{cols[1]}", "JOIN", f"{hub_cols[n % 8]} via ORDER_ID", origin, job)
                edge(hub(5), f"{source}:{name}.{cols[2]}", "AGGREGATION", "sum(NET_AMOUNT)", origin, job)
    views, view_cols = groups[("down", "VOLUME_SNOWFLAKE")][0], groups[("down", "VOLUME_SNOWFLAKE")][1]
    for i, report in enumerate(reports):  # depth 2
        edge(f"VOLUME_SNOWFLAKE:{views[i]}.{view_cols[2]}", f"VOLUME_POWERBI:{report}.Value", "AGGREGATION", "SUM(MEASURE)", "PLATFORM", "powerbi_refresh")
        edge(f"VOLUME_SNOWFLAKE:{views[i]}.{view_cols[0]}", f"VOLUME_POWERBI:{report}.Key", "IDENTITY", "KEY", "PLATFORM", "powerbi_refresh")
    for i, sheet in enumerate(sheets):  # depth 3
        edge(f"VOLUME_POWERBI:{reports[i]}.Value", f"VOLUME_FILES:{sheet}.Value", "IDENTITY", "export to Excel", "MANUAL", None)
        edge(f"VOLUME_POWERBI:{reports[i]}.Key", f"VOLUME_FILES:{sheet}.Key", "IDENTITY", "export to Excel", "MANUAL", None)
    if edges:
        post("LineageEdge", edges, "edges")
    print("LineageEdge:", len(edges), "new")

    hub_asset = assets[f"{hub_source}:{hub_qn}"]
    print("\nHub asset", hub_asset["assetKey"], "->", UI + urllib.parse.quote("record:./assetKey='" + hub_asset["assetKey"].replace("'", "''") + "'"))


if __name__ == "__main__":
    main()
