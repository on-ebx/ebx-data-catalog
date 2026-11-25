#!/usr/bin/env python3
"""Creates the demo connector (CatalogDemoH2, in the Connectors dataset) and the demo source
(DEMO_H2, in the Data catalog) through Data Services — the REST twin of CatalogInstaller.seedDemoSource,
which only runs with -Debx.catalog.seedDemo=true. Creating the Source fires SourceTrigger, which
generates the scan / profile / sample / access flows. Idempotent: existing rows are left alone
(the schema filter is realigned). Needs the catalogdemo H2 database (load_demo.sh)."""
import json, base64, urllib.request, sys

EBX = "http://localhost:8080"
A = "Basic " + base64.b64encode(b"admin:admin").decode()
CONNECTORS = EBX + "/ebx-dataservices/rest/data/v1/BConnectors/Connectors/root"
CATALOG = EBX + "/ebx-dataservices/rest/data/v1/BDataCatalog/DataCatalog/root"
SCHEMAS = "SALES,FINANCE,HR,PRODUCT,MARKETING,REFERENCE"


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

status, _ = call("GET", CONNECTORS + "/Connector/CatalogDemoH2")
if status == 200:
    print("connector CatalogDemoH2: present")
else:
    body = {"rows": [{"content": {"id": c("CatalogDemoH2"), "label": c("Data catalog demo warehouse (H2)"), "type": c("h2"),
                                  "baseUrl": c("jdbc:h2:tcp://localhost:9092/catalogdemo"), "authType": c("NONE"), "username": c("sa"),
                                  "active": c(True), "trust": c(60), "category": c("DATABASE"),
                                  "description": c("Demonstration warehouse of the Data catalog: schemas " + SCHEMAS.replace(",", ", ")
                                                   + " of the catalogdemo H2 database (created by data-catalog-module/demo/load_demo.sh). Scanned and profiled by the DEMO_H2 source.")}}]}
    print("connector CatalogDemoH2:", *call("POST", CONNECTORS + "/Connector", body))

status, _ = call("GET", CATALOG + "/Source/DEMO_H2")
if status == 200:
    print("source DEMO_H2: present; schema filter", *call("PUT", CATALOG + "/Source/DEMO_H2", {"content": {"schemaFilter": c(SCHEMAS)}}))
else:
    body = {"rows": [{"content": {"id": c("DEMO_H2"), "label": c("Demo warehouse (H2)"), "platform": c("H2"), "environment": c("DEV"),
                                  "connector": c("CatalogDemoH2"), "schemaFilter": c(SCHEMAS), "lineageNamespace": c("h2://localhost:9092/catalogdemo"),
                                  "grantSql": c("GRANT SELECT ON ${asset} TO ${user}"), "revokeSql": c("REVOKE SELECT ON ${asset} FROM ${user}"),
                                  "owner": c("data-platform@corp.example"),
                                  "description": c("Demo warehouse of the web shop: sales, finance, products, marketing and HR schemas plus reference data. Backed by the H2 server of the Test instance."),
                                  "lastScanStatus": c("NEVER"), "active": c(True)}}]}
    print("source DEMO_H2:", *call("POST", CATALOG + "/Source", body))
