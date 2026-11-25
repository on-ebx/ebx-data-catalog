#!/usr/bin/env python3
"""Wires the ON EBX instance into the catalog as a *live* source and makes the marketplace follow the
data flows declared in Connectors. Through Data Services, idempotent (existing rows are updated):

  1. the `EBX` connector (type ebx, this instance's own Data Services) gets a dev account so that the
     catalog operations (catalog / profile / sample / lineage, ebx-connectors build of 2026-09-13 or
     later) can run; the source EBX_TEST created by seed_ebx.py is attached to it, which makes
     SourceTrigger generate the flows "Catalog scan: EBX_TEST", columns, profile, sample and lineage;
  2. the connector `CatalogOpenLineage` (type openlineage) pointing at the catalog's own OpenLineage
     endpoint: from then on every outbound run of Connectors is described in the catalog (job, run,
     assets, column lineage) — nothing else to configure;
  3. the outbound mapping "Companies -> warehouse REFERENCE.COMPANY" (upsert on CatalogDemoH2,
     table REFERENCE.COMPANY created by catalogdemo_more.sql): the demo flow whose run makes the
     Companies asset of the marketplace show a downstream edge to the warehouse.

Then: run_flow.sh scan EBX_TEST (inventory refreshed from the models), run_flow.sh lineage EBX_TEST
(foreign keys), and POST /ebx-connectors/rest/v1/sync/<mapping id>?scope=changed&max=50 to publish.
The openlineage type needs the ebx-connectors build of 2026-09-13 (restart): step 2 is skipped with
a message until then."""
import json, base64, urllib.request, urllib.parse, sys, os

EBX = os.environ.get("EBX_URL", "http://localhost:8080")
A = "Basic " + base64.b64encode(os.environ.get("EBX_AUTH", "admin:admin").encode()).decode()
CONNECTORS = EBX + "/ebx-dataservices/rest/data/v1/BConnectors/Connectors/root"
CATALOG = EBX + "/ebx-dataservices/rest/data/v1/BDataCatalog/DataCatalog/root"
SOURCE = "EBX_TEST"
MAPPING_LABEL = "Companies -> warehouse REFERENCE.COMPANY"
USER, PASSWORD = os.environ.get("EBX_AUTH", "admin:admin").split(":", 1)


def call(m, url, body=None):
    r = urllib.request.Request(url, method=m, headers={"Authorization": A, "Content-Type": "application/json"},
                               data=None if body is None else json.dumps(body).encode())
    try:
        with urllib.request.urlopen(r, timeout=60) as x:
            raw = x.read().decode()
            return x.status, (json.loads(raw) if raw else None)
    except urllib.error.HTTPError as e:
        return e.code, e.read().decode()[:400]


c = lambda v: {"content": v}
body = lambda fields: {"content": {k: c(v) for k, v in fields.items() if v is not None}}


def rows(url):
    s, d = call("GET", url + ("&" if "?" in url else "?") + "pageSize=10000")
    return [{k: v.get("content") for k, v in r["content"].items()} for r in (d or {}).get("rows", [])] if s == 200 else []


def upsert(table, key, fields, base=CONNECTORS):
    s, _ = call("GET", f"{base}/{table}/{key}")
    if s == 200:
        return "PUT", call("PUT", f"{base}/{table}/{key}", body(fields))[0]
    return "POST", call("POST", f"{base}/{table}", {"rows": [body(fields)]})[0]


def prop(connector, key, value):  # primary key connector|key
    s, _ = call("GET", f"{CONNECTORS}/ConnectorProperty/{urllib.parse.quote(connector + '|' + key, safe='')}")
    if s == 200:
        return call("PUT", f"{CONNECTORS}/ConnectorProperty/{urllib.parse.quote(connector + '|' + key, safe='')}", body({"value": value}))[0]
    return call("POST", f"{CONNECTORS}/ConnectorProperty", {"rows": [body({"connector": connector, "key": key, "value": value})]})[0]


# ================================================================== 1. the EBX connector and the source
print("connector EBX:", *upsert("Connector", "EBX", {
    "id": "EBX", "type": "ebx", "label": "ON EBX (this instance, Data Services)", "category": "GENERIC_INTEGRATION",
    "baseUrl": EBX + "/ebx-dataservices/rest/data/v1", "authType": "BASIC", "username": USER, "password": PASSWORD, "active": True, "trust": 90,
    "description": "This ON EBX instance through its own Data Services. read / search / write like another instance, plus the data-catalog operations "
                   "(catalog, profile, sample, lineage): the source EBX_TEST of the Data catalog is scanned through it.",
}))
print("property dataspacePrefix:", prop("EBX", "dataspacePrefix", "B"))
s, _ = call("GET", f"{CATALOG}/Source/{SOURCE}")
if s != 200:
    print(f"source {SOURCE} missing: run seed_ebx.py first"); sys.exit(3)
print(f"source {SOURCE} -> connector EBX:", call("PUT", f"{CATALOG}/Source/{SOURCE}", body({
    "connector": "EBX", "lineageNamespace": "ebx://localhost:8080",
    "description": "The ON EBX instance the catalog runs on: the master and reference data it governs, one asset per table of the functional "
                   "dataspaces (parties, products, locations, reference data, governance, organisation, supervision). Scanned through the EBX "
                   "connector (Data Services metamodel, row counts, samples, foreign keys as lineage); descriptions, owners, glossary and "
                   "products come from demo/seed_ebx.py."}))[0])
labels = {m.get("label") for m in rows(f"{CONNECTORS}/Mapping")}
print("flows of EBX_TEST:", sorted(l for l in labels if l and l.endswith(": " + SOURCE)) or "none yet (SourceTrigger runs when the catalog module is loaded)")

# ================================================================== 2. the OpenLineage sink
how, status = upsert("Connector", "CatalogOpenLineage", {
    "id": "CatalogOpenLineage", "type": "openlineage", "label": "Data catalog (OpenLineage)", "category": "GENERIC_INTEGRATION",
    "baseUrl": EBX + "/ebx-data-catalog/rest/v1/openlineage", "authType": "BASIC", "username": USER, "password": PASSWORD, "active": True, "trust": 90,
    "description": "The Data catalog's OpenLineage endpoint. Every outbound run of Connectors is described there: the EBX table as input, the "
                   "connector's object as output, one column-lineage entry per rule, the counts of the run.",
})
if status in (200, 201, 204):
    print("connector CatalogOpenLineage:", how, status)
    print("property ebx.namespace:", prop("CatalogOpenLineage", "ebx.namespace", "ebx://localhost:8080"))
else:
    print(f"connector CatalogOpenLineage: {how} {status} - the openlineage type is not registered yet (ebx-connectors build of 2026-09-13, restart Tomcat), re-run afterwards")

# ================================================================== 3. the publication mapping
existing = [m for m in rows(f"{CONNECTORS}/Mapping") if m.get("label") == MAPPING_LABEL]
fields = {"connector": "CatalogDemoH2", "operation": "upsert", "direction": "OUTBOUND", "label": MAPPING_LABEL,
          "dataspace": "Companies", "dataset": "Companies", "tablePath": "/root/Companies", "active": True,
          "description": "Publishes the Companies golden records to the warehouse table REFERENCE.COMPANY (H2). Its runs are described in the Data catalog "
                         "through the CatalogOpenLineage connector: Companies -> REFERENCE.COMPANY, column by column."}
if existing:
    mid = str(existing[0]["id"])
    print("mapping:", mid, "PUT", call("PUT", f"{CONNECTORS}/Mapping/{mid}", body(fields))[0])
else:
    print("mapping POST:", call("POST", f"{CONNECTORS}/Mapping", {"rows": [body(fields)]})[0])
    mid = str([m for m in rows(f"{CONNECTORS}/Mapping") if m.get("label") == MAPPING_LABEL][0]["id"])
for name, expr in (("table", "REFERENCE.COMPANY"), ("key", "MDM_ID")):  # primary key mapping|name
    pk = urllib.parse.quote(mid + "|" + name, safe="")
    if call("GET", f"{CONNECTORS}/MappingInput/{pk}")[0] == 200:
        call("PUT", f"{CONNECTORS}/MappingInput/{pk}", body({"expression": expr}))
    else:
        call("POST", f"{CONNECTORS}/MappingInput", {"rows": [body({"mapping": mid, "name": name, "expression": expr})]})
rules = {r["targetPath"]: r for r in rows(f"{CONNECTORS}/MappingRule?filter=./mapping='{mid}'")}
RULES = [  # position, EBX field, warehouse column, transformation
    (10, "./Identification/Id", "MDM_ID", ""),
    (20, "./Identification/Name", "NAME", "trim"),
    (30, "./Identification/LegalEntityIdentifier", "LEI", "trim|upper"),
    (40, "./Identification/description", "DESCRIPTION", "left(200)"),
    (50, "", "SOURCE_SYSTEM", "constant(EBX)"),
]
for pos, src, tgt, tr in RULES:
    f = {"mapping": mid, "position": pos, "sourcePath": src, "targetPath": tgt, "transformation": tr, "policy": "ALWAYS", "active": True}
    if tgt in rules:
        call("PUT", f"{CONNECTORS}/MappingRule/{rules[tgt]['id']}", body(f))
    else:
        call("POST", f"{CONNECTORS}/MappingRule", {"rows": [body(f)]})
print(f"mapping {mid} '{MAPPING_LABEL}': 2 inputs, {len(RULES)} rules")
print(f"\nNext: run_flow.sh scan {SOURCE}; run_flow.sh lineage {SOURCE}; "
      f"curl -u admin:admin -X POST '{EBX}/ebx-connectors/rest/v1/sync/{mid}?scope=changed&max=50'")
