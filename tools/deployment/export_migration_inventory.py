#!/usr/bin/env python3
"""Read-only, paginated preflight export. Not a transaction-consistent backup.

Credentials: EBX_AUTH environment variable. Refuses redirects and remote targets.
Outputs may contain confidential metadata; keep outside Git with mode 0700.
"""
import argparse
import hashlib
import json
import os
from pathlib import Path
import sys
import urllib.parse
import xml.etree.ElementTree as ET

sys.path.insert(0, str(Path(__file__).resolve().parents[1] / "itest"))
from itest_lib import Client


def tables(schema):
    root = ET.parse(schema).getroot()
    ns = {"xs": "http://www.w3.org/2001/XMLSchema"}
    return [e.attrib["name"] for e in root.findall(".//xs:element", ns)
            if any(n.tag.split("}")[-1] == "table"
                   for a in e.findall("xs:annotation/xs:appinfo", ns)
                   for n in a)]


def export(client, dataset, table):
    prefix = "/ebx-dataservices/rest/data/v1/B%s/%s/root/" % (dataset, dataset)
    path = prefix + table + "?pageSize=1000"
    seen, rows = set(), []
    while path:
        if path in seen:
            raise ValueError("pagination loop: " + table)
        seen.add(path)
        response = client.get(path)
        if response.status not in (200, 206):
            raise RuntimeError("%s/%s HTTP %s" % (dataset, table, response.status))
        data = response.json()
        if not isinstance(data, dict) or not isinstance(data.get("rows"), list):
            raise ValueError("invalid rows: " + table)
        rows.extend(data["rows"])
        link = (data.get("pagination") or {}).get("nextPage")
        path = None
        if link:
            url = urllib.parse.urlsplit(link)
            if url.scheme != "http" or url.hostname != "localhost" or url.port != 8080 or not url.path.startswith(prefix):
                raise ValueError("unexpected pagination destination")
            path = url.path + ("?" + url.query if url.query else "")
    return rows


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--output", required=True)
    parser.add_argument("--catalog-schema", required=True)
    parser.add_argument("--factory-schema", required=True)
    args = parser.parse_args()
    os.umask(0o077)
    out = Path(args.output)
    out.mkdir(mode=0o700, parents=True, exist_ok=False)
    client = Client("http://localhost:8080", auth=os.environ["EBX_AUTH"])
    manifest = {"transactionConsistent": False, "tables": {}}
    for dataset, schema in [("DataCatalog", args.catalog_schema), ("MdmFactory", args.factory_schema)]:
        for table in tables(schema):
            rows = export(client, dataset, table)
            name = dataset + "-" + table + ".json"
            payload = json.dumps(rows, ensure_ascii=False, indent=2).encode("utf-8")
            (out / name).write_bytes(payload)
            manifest["tables"][name] = {"rows": len(rows), "sha256": hashlib.sha256(payload).hexdigest()}
            print("%s/%s: %s" % (dataset, table, len(rows)), flush=True)
    (out / "manifest.json").write_text(json.dumps(manifest, indent=2))


if __name__ == "__main__":
    main()
