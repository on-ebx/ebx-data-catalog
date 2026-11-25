#!/usr/bin/env python3
"""Output port COMPANY_360.SNOWFLAKE, through Data Services. Idempotent (an existing row is updated).

Publishes the Company 360 data product as a whole to Snowflake through the ebx-connectors root
outbound mapping "Company 360 -> Snowflake" (tools/demo/company360_snowflake_mapping.json: the parent
mapping on /root/Companies plus its five VARIANT children - identifiers, addresses, contacts,
bank_accounts, relationships). Needs:

  - the OutputPort / ProductField tables of ebx-data-catalog lot 25 deployed (they are not, on the
    instance this script was written against: the table answers 404 until then - use --dry-run);
  - the Snowflake connector configured on the instance (account, warehouse, role, key-pair auth -
    already the case here, connector id "Snowflake"; SNOW_DEMO is the catalog Source pointing at it)
    and the mapping itself imported (--import-mapping, or run it once beforehand: see
    company360_snowflake_mapping.json).

Usage:
  EBX_URL=... EBX_AUTH=user:pass python3 seed_ports.py [--dry-run] [--mapping N] [--import-mapping]

  --import-mapping   POST company360_snowflake_mapping.json to the Connectors config-import route
                      first (idempotent: mappings are matched by connector/operation/direction/table/
                      label, so re-running never duplicates them), then look the mapping id up
  --mapping N         use this Connectors mapping id instead of looking it up by label (skips the
                      "GET /ebx-connectors/rest/v1/mappings" round trip)
  --dry-run           print the OutputPort payload (and the resolved mapping id) instead of writing;
                      never imports the mapping either, even with --import-mapping
"""
import argparse, json, base64, os, sys, urllib.request, urllib.parse

EBX = os.environ.get("EBX_URL", "http://localhost:8080")
AUTH = os.environ.get("EBX_AUTH", "admin:admin")
A = "Basic " + base64.b64encode(AUTH.encode()).decode()
CATALOG = EBX + "/ebx-dataservices/rest/data/v1/BDataCatalog/DataCatalog/root"
MAPPINGS_URL = EBX + "/ebx-connectors/rest/v1/mappings"
CONFIG_URL = EBX + "/ebx-connectors/rest/v1/config"
MAPPING_LABEL = "Company 360 -> Snowflake"
HERE = os.path.dirname(os.path.abspath(__file__))

PORT_CODE = "COMPANY_360.SNOWFLAKE"
PORT_FIELDS = {
    "code": PORT_CODE,
    "name": "Company 360 on Snowflake",
    "description": "The Company 360 data product (Companies + identifiers, addresses, contacts, bank accounts and "
                    "relationships) published whole: one Snowflake table, scalar columns from Companies and one "
                    "VARIANT column per child table, through the root outbound mapping '%s'." % MAPPING_LABEL,
    "dataProduct": "COMPANY_360",
    "kind": "TABLE",
    "contractVersion": "1",
    "targetSource": "SNOW_DEMO",
    "targetSchema": "SNOWFLAKE_LEARNING_DB.DATA_PRODUCTS",
    "format": "Snowflake table",
    "maxLagMinutes": 1440,
    "accessMode": "ON_REQUEST",
    "status": "ACTIVE",
}


def call(method, url, body=None):
    req = urllib.request.Request(url, method=method, headers={"Authorization": A, "Content-Type": "application/json"},
                                  data=None if body is None else json.dumps(body).encode())
    try:
        with urllib.request.urlopen(req, timeout=60) as r:
            raw = r.read().decode()
            return r.status, (json.loads(raw) if raw else None)
    except urllib.error.HTTPError as e:
        return e.code, e.read().decode()[:400]


c = lambda v: {"content": v}
body_of = lambda fields: {"content": {k: c(v) for k, v in fields.items() if v is not None}}


def import_mapping():
    path = os.path.join(HERE, "company360_snowflake_mapping.json")
    with open(path) as f:
        doc = json.load(f)
    status, result = call("POST", CONFIG_URL, doc)
    print("config import:", status, result)
    if status != 200:
        sys.exit(1)


def find_mapping_id():
    status, result = call("GET", MAPPINGS_URL + "?table=" + urllib.parse.quote("/root/Companies"))
    if status != 200:
        print(f"cannot list Connectors mappings: {status} {result}"); sys.exit(1)
    for m in (result or {}).get("mappings", []):
        if m.get("label") == MAPPING_LABEL:
            return str(m["id"])
    print(f"mapping '{MAPPING_LABEL}' not found on {MAPPINGS_URL} - re-run with --import-mapping, "
          f"or pass --mapping N once you know its id")
    sys.exit(1)


def main():
    ap = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    ap.add_argument("--dry-run", action="store_true", help="print the payload, write nothing")
    ap.add_argument("--mapping", help="Connectors mapping id (skip the label lookup)")
    ap.add_argument("--import-mapping", action="store_true", help="import company360_snowflake_mapping.json first")
    args = ap.parse_args()

    if args.import_mapping and not args.dry_run:
        import_mapping()

    mapping_id = args.mapping or find_mapping_id()
    fields = dict(PORT_FIELDS, connectorsMappings=mapping_id)
    body = body_of(fields)

    if args.dry_run:
        print("DRY RUN - resolved mapping id:", mapping_id)
        print("DRY RUN - would upsert OutputPort", PORT_CODE, "with payload:")
        print(json.dumps(body, indent=2))
        return

    status, result = call("GET", CATALOG + "/OutputPort?filter=" + urllib.parse.quote("./code='%s'" % PORT_CODE))
    if status != 200:
        print(f"cannot read OutputPort ({status}): {result}"); sys.exit(1)
    existing = (result or {}).get("rows", [])
    if existing:
        port_id = str(existing[0]["content"]["id"]["content"])
        print("OutputPort", PORT_CODE, "PUT", call("PUT", f"{CATALOG}/OutputPort/{port_id}", body)[0])
    else:
        print("OutputPort", PORT_CODE, "POST", call("POST", f"{CATALOG}/OutputPort", {"rows": [body]})[0])


if __name__ == "__main__":
    main()
