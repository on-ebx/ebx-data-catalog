#!/usr/bin/env python3
"""Offline loss/collision gate. No database writes; no implicit deduplication."""
import argparse
from collections import defaultdict
import json
from pathlib import Path
import xml.etree.ElementTree as ET


def schema_tables(path):
    ns = {"x": "http://www.w3.org/2001/XMLSchema"}
    result = {}
    for e in ET.parse(path).getroot().findall(".//x:element", ns):
        if any(n.tag.split("}")[-1] == "table"
               for a in e.findall("x:annotation/x:appinfo", ns) for n in a):
            result[e.attrib["name"]] = {
                f.attrib["name"] for f in e.findall("x:complexType/x:sequence/x:element", ns)}
    return result


def unwrap(value):
    if isinstance(value, list):
        return [unwrap(v) for v in value]
    if isinstance(value, dict) and "content" in value:
        return unwrap(value["content"])
    return value


def values(row):
    return {k: unwrap(v) for k, v in row["content"].items()
            if isinstance(v, dict) and "content" in v}


def audit(directory, target_schema):
    target = schema_tables(target_schema)
    data = {p.stem[len("DataCatalog-"):]: [values(r) for r in json.loads(p.read_text())]
            for p in Path(directory).glob("DataCatalog-*.json")}
    report = {"missingTables": [], "populatedRemovedFields": {}, "keyCollisions": {}, "missingKeyInputs": {}}
    for table, rows in data.items():
        if table not in target:
            if rows:
                report["missingTables"].append({"table": table, "rows": len(rows)})
            continue
        removed = {}
        for row in rows:
            for field, value in row.items():
                if field not in target[table] and field != "id" and value not in (None, "", []):
                    removed[field] = removed.get(field, 0) + 1
        if removed:
            report["populatedRemovedFields"][table] = removed
    assets = {str(r["id"]): r.get("assetKey") or (
        str(r["source"]) + ":" + r["qualifiedName"] if r.get("source") and r.get("qualifiedName") else None)
        for r in data.get("Asset", [])}
    columns = {str(r["id"]): r.get("columnKey") or (
        assets[str(r["asset"])] + "." + r["name"] if assets.get(str(r.get("asset"))) and r.get("name") else None)
        for r in data.get("Column", [])}
    def edge(r):
        a = columns.get(str(r.get("fromColumn"))) or assets.get(str(r.get("fromAsset")))
        b = columns.get(str(r.get("toColumn"))) or assets.get(str(r.get("toAsset")))
        return r.get("edgeKey") or (a + ">" + b if a and b else None)
    keys = {
        "Asset": lambda r: assets[str(r["id"])],
        "Column": lambda r: columns[str(r["id"])],
        "LineageEdge": edge,
        "ProfileSnapshot": lambda r: (columns.get(str(r.get("column"))), r.get("profileDate")),
        "TagSuggestion": lambda r: (columns.get(str(r.get("column"))), r.get("tag")),
    }
    for table, key in keys.items():
        buckets = defaultdict(list)
        missing = []
        for row in data.get(table, []):
            value = key(row)
            if value is None or (isinstance(value, tuple) and any(v is None for v in value)):
                missing.append(row.get("id"))
            else:
                buckets[value].append(row.get("id"))
        collisions = [ids for ids in buckets.values() if len(ids) > 1]
        if collisions:
            report["keyCollisions"][table] = {"groups": len(collisions), "rows": sum(map(len, collisions)), "sampleOldIds": collisions[:5]}
        if missing:
            report["missingKeyInputs"][table] = missing
    report["keyAndFieldPreflightPassed"] = not any(report.values())
    report["deploymentAuthorizedByThisCheck"] = False
    return report


if __name__ == "__main__":
    p = argparse.ArgumentParser(description=__doc__)
    p.add_argument("inventory")
    p.add_argument("target_schema")
    args = p.parse_args()
    print(json.dumps(audit(args.inventory, args.target_schema), indent=2))
