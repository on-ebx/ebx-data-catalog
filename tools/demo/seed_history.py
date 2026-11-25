#!/usr/bin/env python3
"""Backfills 13 days of profile history for every column that has a single (today's) snapshot, so that
the sparklines of the asset record have something to draw and the drift detection has a baseline on
the tables created by catalogdemo_more.sql. The figures are today's with a small deterministic jitter
(never enough to trip the drift thresholds, so no alert is raised). Oldest day first, then the
profile flow should be re-run (install_demo.sh does it) so the columns carry today's figures again.
Idempotent: a column that already has more than one snapshot is left alone."""
import os, json, base64, urllib.request, datetime, sys, zlib

B = "http://localhost:8080/ebx-dataservices/rest/data/v1/BDataCatalog/DataCatalog/root"
A = "Basic " + base64.b64encode(os.environ.get("EBX_AUTH", "admin:admin").encode()).decode()
DAYS = 13


def call(m, p, body=None):
    r = urllib.request.Request(B + p, method=m, headers={"Authorization": A, "Content-Type": "application/json"},
                               data=None if body is None else json.dumps(body).encode())
    try:
        with urllib.request.urlopen(r, timeout=120) as x:
            raw = x.read().decode()
            return x.status, (json.loads(raw) if raw else None)
    except urllib.error.HTTPError as e:
        return e.code, e.read().decode()[:400]


def rows(table):
    s, d = call("GET", f"/{table}?pageSize=10000")
    if s != 200:
        sys.exit(f"GET {table}: {s} {d}")
    return [{k: v.get("content") for k, v in r["content"].items()} for r in d["rows"]]


snaps = rows("ProfileSnapshot")
by_col = {}
for s in snaps:
    by_col.setdefault(str(s["column"]), []).append(s)
today = datetime.date.today()
c = lambda v: {"content": v}
COPY = ["column", "asset", "columnKey", "rowCount", "nullCount", "nullRate", "distinctCount", "uniqueRate", "minValue", "maxValue", "meanValue", "stdDev",
        "minLength", "maxLength", "avgLength"]
created = 0
for back in range(DAYS, 0, -1):
    day = today - datetime.timedelta(days=back)
    batch = []
    for col, lst in by_col.items():
        if len(lst) != 1:
            continue
        s = lst[0]
        if str(s.get("profileDate")) != today.isoformat():
            continue
        row = {k: s[k] for k in COPY if s.get(k) is not None}
        # jitter: ±1.5 % on the null rate and the distinct count, seeded by column key and day
        seed = (zlib.crc32(col.encode("utf-8")) * 31 + back * 7) % 100  # the column key is a string (audit D-07)
        wobble = (seed - 50) / 50 * 0.015
        if isinstance(row.get("nullRate"), (int, float)) and row.get("rowCount"):
            nr = max(0.0, min(1.0, float(row["nullRate"]) * (1 + wobble)))
            row["nullRate"] = round(nr, 4)
            row["nullCount"] = int(round(nr * float(row["rowCount"])))
        if isinstance(row.get("distinctCount"), (int, float)) and row["distinctCount"] > 20:
            row["distinctCount"] = int(round(float(row["distinctCount"]) * (1 + wobble)))
        row["profiledAt"] = day.isoformat() + "T03:00:00"
        row["profileDate"] = day.isoformat()
        row["driftFlag"] = False
        row["runId"] = "seed-history"
        batch.append({"content": {k: c(v) for k, v in row.items()}})
    if batch:
        s, d = call("POST", "/ProfileSnapshot", {"rows": batch})
        created += len(batch) if s in (200, 201) else 0
        print(day, len(batch), s if s in (200, 201) else d)
print("created", created, "snapshots; now re-run the profile flow (run_flow.sh profile) so the columns show today's figures")
