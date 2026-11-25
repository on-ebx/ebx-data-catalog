#!/usr/bin/env python3
"""Loads (or exports) the configuration data of the Data catalog through Data Services, without any
sample data: the people named as owners (lot 17), tags with their detection patterns and column-name hints, domains, and optionally the glossary.

  load_config.py                       # loads the module's catalog-config.json into the instance
  load_config.py my-config.json        # loads another file
  load_config.py --export [file]       # writes the instance's current Tag, Domain (and GlossaryTerm) rows
  load_config.py --update              # also overwrites rows that already exist (default: create missing only)

There is one configuration file: ebx-data-catalog/src/main/resources/com/on/ebx/catalog/catalog-config.json,
packaged with the module, which seeds its tags from it at startup (CatalogInstaller). Edit that file, not a copy.

File format: {"Tag": [ {code, label, family, ...}, ... ], "Domain": [...], "GlossaryTerm": [...]} with plain
field values (a list for multi-valued fields such as synonyms or nameHints). Environment: EBX_URL (default
http://localhost:8080), EBX_AUTH (default admin:admin), EBX_WORKSPACE (the folder holding ebx-data-catalog)."""
import json, base64, os, sys, urllib.request

EBX = os.environ.get("EBX_URL", "http://localhost:8080")
AUTH = "Basic " + base64.b64encode(os.environ.get("EBX_AUTH", "admin:admin").encode()).decode()
B = EBX + "/ebx-dataservices/rest/data/v1/BDataCatalog/DataCatalog/root"
WORKSPACE = os.environ.get("EBX_WORKSPACE", os.path.join(os.path.dirname(os.path.abspath(__file__)), "..", ".."))
CONFIG = os.path.join(WORKSPACE, "ebx-data-catalog/src/main/resources/com/on/ebx/catalog/catalog-config.json")
# Person first: domain and glossary owners are foreign keys to it since lot 17. GovernanceSettings is left out (it holds the link secret).
TABLES = {"Person": "code", "Tag": "code", "Domain": "code", "GlossaryTerm": "code"}
SKIP = {"Domain": {"assets", "dataProducts"}, "GlossaryTerm": {"columns", "termSuggestions"}, "Tag": set(), "Person": set()}  # associations are read-only


def call(m, p, body=None):
    r = urllib.request.Request(B + p, method=m, headers={"Authorization": AUTH, "Content-Type": "application/json"},
                               data=None if body is None else json.dumps(body).encode())
    try:
        with urllib.request.urlopen(r, timeout=60) as x:
            raw = x.read().decode()
            return x.status, (json.loads(raw) if raw else None)
    except urllib.error.HTTPError as e:
        return e.code, e.read().decode()[:400]


def plain(v):
    if isinstance(v, list):
        return [x.get("content") for x in v]
    return v


def wrap(v):
    if isinstance(v, list):
        return {"content": [{"content": x} for x in v]}
    return {"content": v}


args = [a for a in sys.argv[1:] if not a.startswith("--")]
if "--export" in sys.argv:
    out = {}
    for table in TABLES:
        s, d = call("GET", f"/{table}?pageSize=10000")
        if s != 200:
            sys.exit(f"GET {table}: {s} {d}")
        out[table] = [{k: plain(v.get("content")) for k, v in r["content"].items() if k not in SKIP[table] and v.get("content") not in (None, [])} for r in d["rows"]]
    target = args[0] if args else CONFIG
    json.dump(out, open(target, "w"), indent=2, ensure_ascii=False)
    print("exported", {t: len(rows) for t, rows in out.items()}, "->", target)
    sys.exit()

source = args[0] if args else CONFIG
config = json.load(open(source))
update = "--update" in sys.argv
for table, pk in TABLES.items():
    created = updated = kept = 0
    for row in config.get(table, []):
        key = row[pk]
        body = {"content": {k: wrap(v) for k, v in row.items() if k not in SKIP[table]}}
        s, _ = call("GET", f"/{table}/{key}")
        if s == 200:
            if update:
                s2, d2 = call("PUT", f"/{table}/{key}", body)
                updated += s2 == 204
                if s2 != 204: print(table, key, s2, d2)
            else:
                kept += 1
        else:
            s2, d2 = call("POST", f"/{table}", {"rows": [body]})
            created += s2 == 201
            if s2 != 201: print(table, key, s2, d2)
    print(f"{table}: {created} created, {updated} updated, {kept} kept")
