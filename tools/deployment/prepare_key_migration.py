#!/usr/bin/env python3
"""Compile an offline migration bundle; never sends writes to EBX.

Preserves original exports alongside payloads. Fails on dangling references,
collisions, unimplemented Alert/Favorite remapping or removed populated fields.
This bundle is NOT permission to deploy: freeze, consistent backup and rehearsal
are required before applying it.
"""
import argparse
import hashlib
import json
import os
from pathlib import Path
import xml.etree.ElementTree as ET
from audit_migration_inventory import audit, values


def references(schema):
    ns = {"x": "http://www.w3.org/2001/XMLSchema"}
    result = {}
    for table in ET.parse(schema).getroot().findall(".//x:element", ns):
        if not any(n.tag.split("}")[-1] == "table"
                   for a in table.findall("x:annotation/x:appinfo", ns) for n in a):
            continue
        refs = {}
        for field in table.findall("x:complexType/x:sequence/x:element", ns):
            for node in field.iter():
                if node.tag.split("}")[-1] == "tableRef":
                    paths = [n.text for n in node if n.tag.split("}")[-1] == "tablePath"]
                    if paths and paths[0].startswith("/root/"):
                        refs[field.attrib["name"]] = paths[0].split("/")[-1]
        result[table.attrib["name"]] = refs
    return result


def remap(value, mapping):
    if value is None:
        return None
    if isinstance(value, list):
        return [remap(v, mapping) for v in value]
    if str(value) not in mapping:
        raise ValueError("unresolved old reference: " + str(value))
    return mapping[str(value)]


def compile_bundle(inventory, source_schema, target_schema):
    check = audit(inventory, target_schema)
    if not check["keyAndFieldPreflightPassed"]:
        raise ValueError("key/field preflight failed")
    manifest = json.loads((Path(inventory) / "manifest.json").read_text())
    data = {}
    for name, expected in manifest["tables"].items():
        payload = (Path(inventory) / name).read_bytes()
        if hashlib.sha256(payload).hexdigest() != expected["sha256"]:
            raise ValueError("export checksum mismatch: " + name)
        rows = json.loads(payload)
        if len(rows) != expected["rows"]:
            raise ValueError("export count mismatch: " + name)
        data[name[:-5]] = [values(r) for r in rows]
    if data.get("DataCatalog-Alert") or data.get("DataCatalog-Favorite"):
        raise ValueError("Alert/Favorite migration requires an explicit additional mapping")
    assets = {str(r["id"]): r.get("assetKey") or str(r["source"]) + ":" + r["qualifiedName"]
              for r in data["DataCatalog-Asset"]}
    columns = {str(r["id"]): r.get("columnKey") or assets[str(r["asset"])] + "." + r["name"]
               for r in data["DataCatalog-Column"]}
    maps = {"Asset": assets, "Column": columns}
    refs = references(source_schema)
    unresolved = []
    for name, rows in data.items():
        if not name.startswith("DataCatalog-"):
            continue
        table = name.split("-", 1)[1]
        for row in rows:
            for field, target in refs.get(table, {}).items():
                if target in maps and row.get(field) is not None:
                    try:
                        remap(row[field], maps[target])
                    except ValueError:
                        unresolved.append({"table": table, "record": row.get("id", row.get("code")),
                                           "field": field, "target": target, "oldValue": row[field]})
    if unresolved:
        raise ValueError("Unresolved references (no writes performed): " + json.dumps(unresolved))
    changed = {}
    for name, rows in data.items():
        table = name.split("-", 1)[1]
        count = 0
        for row in rows:
            if name.startswith("DataCatalog-"):
                for field, target in refs.get(table, {}).items():
                    if target in maps and row.get(field) is not None:
                        try:
                            row[field] = remap(row[field], maps[target])
                        except ValueError as error:
                            raise ValueError("%s row %s field %s -> %s: %s" %
                                             (name, row.get("id", row.get("code")), field, target, error)) from error
                        count += 1
                if table == "Asset":
                    row["assetKey"] = assets[str(row.pop("id"))]
                elif table == "Column":
                    row["columnKey"] = columns[str(row.pop("id"))]
                elif table == "LineageEdge":
                    row.pop("id")
                    row["edgeKey"] = row.get("edgeKey") or (
                        (row.get("fromColumn") or row["fromAsset"]) + ">" +
                        (row.get("toColumn") or row["toAsset"]))
                elif table in ("ProfileSnapshot", "TagSuggestion"):
                    row.pop("id")
            elif table == "LandingTable" and row.get("catalogAsset") is not None:
                value = str(row["catalogAsset"])
                if value in assets:
                    row["catalogAsset"] = assets[value]
                elif value not in assets.values():
                    raise ValueError("unresolved Factory catalogAsset: " + value)
                count += 1
        if count:
            changed[name] = count
    return data, {"oldToNewKeys": maps, "referenceFieldsRemapped": changed,
                  "sourceTransactionConsistent": manifest["transactionConsistent"],
                  "readyToApply": False}


if __name__ == "__main__":
    p = argparse.ArgumentParser(description=__doc__)
    p.add_argument("inventory")
    p.add_argument("source_schema")
    p.add_argument("target_schema")
    p.add_argument("output")
    a = p.parse_args()
    data, report = compile_bundle(a.inventory, a.source_schema, a.target_schema)
    os.umask(0o077)
    out = Path(a.output)
    out.mkdir(mode=0o700, exist_ok=False)
    for name, rows in data.items():
        (out / (name + ".json")).write_text(json.dumps(rows, ensure_ascii=False, indent=2))
    (out / "migration.json").write_text(json.dumps(report, indent=2))
    print(json.dumps({"tables": len(data), "referenceFieldsRemapped": report["referenceFieldsRemapped"],
                      "readyToApply": False}, indent=2))
