# -*- coding: utf-8 -*-
"""Integration suite of the data catalog module (audit D-17), run by tools/itest.sh against a DISPOSABLE or STAGING
instance. See docs/OPERATIONS.md, section "Integration tests".

Environment: EBX_AUTH (user:password of an EBX administrator, REQUIRED), EBX_AUTH_NOROLE (an account without any catalog
right, optional: the rights scenario is SKIPPED without it).

What it creates: one scratch Source ITEST_<timestamp> and what an OpenLineage import under it writes (3 assets, 5 columns,
3 lineage edges, 1 job, 1 run); for the rights scenario one row of the table Access rights (Everyone -> CONSUME) when none
exists. All of it is deleted at the end, also after a failure or an interruption, and the scenario 6 checks it. Nothing else
is modified or deleted."""
import os
import signal
import sys
import time
import urllib.parse

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import itest_lib as L  # noqa: E402

RIGHTS_CACHE_SECONDS = 6.5  # the module looks a session's right up once per 5 seconds


class Report(object):
    def __init__(self):
        self.passed = self.failed = self.skipped = 0

    def ok(self, msg):
        self.passed += 1
        print("PASS  " + msg, flush=True)

    def fail(self, msg):
        self.failed += 1
        print("FAIL  " + msg, flush=True)

    def skip(self, msg):
        self.skipped += 1
        print("SKIP  " + msg, flush=True)

    def check(self, cond, ok_msg, fail_msg):
        (self.ok if cond else self.fail)(ok_msg if cond else fail_msg)
        return bool(cond)

    def section(self, title):
        print("\n== " + title, flush=True)


class Ctx(object):
    def __init__(self, base, admin_auth, norole_auth, allow_http):
        self.base = base
        self.admin = L.Client(base, admin_auth, allow_http)
        self.norole = L.Client(base, norole_auth, allow_http) if norole_auth else None
        self.anon = L.Client(base, None, allow_http)
        self.code = L.new_code()
        self.names = L.scratch_names(self.code)
        self.keys = L.expected_keys(self.code)
        self.ds = None
        self.source_created = False
        self.access_row_added = False
        self.imported = False  # an import was attempted
        self.import_ok = False  # and it answered 200 without error
        self.cleanup_problems = []
        self.swept_tables = []
        self.dataspace = self.dataset = None


# (table, primary key field, filter, guard field, guard prefix, guard equals, required) in the order rows may be deleted
def sweeps(ctx):
    code, ns, pfx = ctx.code, ctx.names["ns"], ctx.code + ":"
    return [
        ("LineageEdge", "edgeKey", "starts-with(./edgeKey,%s)" % L.xp(pfx), "edgeKey", pfx, False, True),
        ("Run", "id", "starts-with(./externalRunId,%s)" % L.xp(code), "externalRunId", code, False, True),
        ("Job", "id", "./namespace=%s" % L.xp(ns), "namespace", ns, True, True),
        ("TagSuggestion", "column", "starts-with(./column,%s)" % L.xp(pfx), "column", pfx, False, False),
        ("TermSuggestion", "id", "starts-with(./column,%s)" % L.xp(pfx), "column", pfx, False, False),
        ("ProfileSnapshot", "column", "starts-with(./columnKey,%s)" % L.xp(pfx), "columnKey", pfx, False, False),
        ("ColumnSample", "id", "starts-with(./columnKey,%s)" % L.xp(pfx), "columnKey", pfx, False, False),
        ("Alert", "alertKey", "starts-with(./asset,%s)" % L.xp(pfx), "asset", pfx, False, False),
        ("Column", "columnKey", "starts-with(./columnKey,%s)" % L.xp(pfx), "columnKey", pfx, False, True),
        ("Asset", "assetKey", "starts-with(./assetKey,%s)" % L.xp(pfx), "assetKey", pfx, False, True),
        ("Source", "id", "./id=%s" % L.xp(code), "id", code, True, True),
    ]


def count_scratch(ctx, table, filt):
    """-> (count or None, response)"""
    r, rows = ctx.ds.rows(table, filt)
    return (len(rows) if rows is not None else None), r


def key_set(ctx, table, key_field, filt):
    r, rows = ctx.ds.rows(table, filt)
    if rows is None:
        return None, r
    keys = set(ctx.ds.row_key(row, key_field) for row in rows)
    return keys, r


# ------------------------------------------------------------------ scenario 1

def s1_contract(ctx, rep):
    rep.section("1. Status, version, OpenLineage contract")
    a = ctx.admin
    r = ctx.anon.get(L.CATALOG + "/v1/status")
    rep.check(r.status in (401, 403), "GET /v1/status without credentials is refused (%d)" % r.status, "GET /v1/status without credentials answers %d (expected 401 or 403)" % r.status)
    r = a.get(L.CATALOG + "/v1/status")
    st = r.json() if r.status == 200 else None
    if not rep.check(isinstance(st, dict), "GET /v1/status answers 200 as administrator", "GET /v1/status answers %d: %s" % (r.status, r.excerpt())):
        return
    missing = [k for k in ("module", "contractVersion", "datasetState", "datasetPresent", "installerCompleted", "backgroundWork", "version") if k not in st]
    rep.check(not missing, "status carries the fields an operator reads", "status lacks: %s" % ", ".join(missing))
    rep.check(st.get("module") == "ebx-data-catalog", "status module is ebx-data-catalog", "status module is %r" % st.get("module"))
    rep.check(st.get("datasetPresent") is True and st.get("datasetState") == "VERIFIED", "the catalog dataset is present and verified",
              "datasetPresent=%r datasetState=%r" % (st.get("datasetPresent"), st.get("datasetState")))
    rep.check(st.get("installerCompleted") is True, "the installer completed", "installerCompleted=%r (see the [data-catalog] lines of kernel.log)" % st.get("installerCompleted"))
    version = (st.get("version") or {}).get("version") if isinstance(st.get("version"), dict) else None
    rep.check(bool(version) and version != "unknown", "the module reports its version (%s)" % version, "no version reported (%r): a build that build.sh did not stamp" % version)

    r = a.get(L.CATALOG + "/v1/openlineage")
    ol = r.json() if r.status == 200 else None
    if not rep.check(isinstance(ol, dict), "GET /v1/openlineage answers 200", "GET /v1/openlineage answers %d: %s" % (r.status, r.excerpt())):
        return
    rep.check(ol.get("module") == "ebx-data-catalog", "the contract names the module", "contract module is %r" % ol.get("module"))
    rep.check(isinstance(ol.get("contractVersion"), int) and ol["contractVersion"] >= 1, "contractVersion %s" % ol.get("contractVersion"), "contractVersion is %r" % ol.get("contractVersion"))
    features = ol.get("features") or []
    rep.check(all(f in features for f in L.EXPECTED_FEATURES), "the contract announces %s" % ", ".join(L.EXPECTED_FEATURES),
              "features %r lack one of %s (naturalKeys is what audit D-07 added)" % (features, ", ".join(L.EXPECTED_FEATURES)))
    rep.check(ol.get("ready") is True and ol.get("datasetState") == "VERIFIED", "the OpenLineage endpoint is ready on a verified dataset",
              "ready=%r datasetState=%r" % (ol.get("ready"), ol.get("datasetState")))
    ctx.dataspace, ctx.dataset = ol.get("dataspace"), ol.get("dataset")
    ctx.ds = L.Ds(a, ctx.dataspace, ctx.dataset) if ctx.dataspace and ctx.dataset else None

    # MCP transport, as ebx-connectors' clients need it
    r = a.get(L.CATALOG + "/mcp")
    rep.check(r.status == 405 and "POST" in (r.header("allow") or ""), "GET /mcp answers 405 with Allow: POST,OPTIONS (clients fall back to plain requests)",
              "GET /mcp answers %d, Allow=%r (expected 405 and Allow: POST,OPTIONS)" % (r.status, r.header("allow")))
    r = a.post(L.CATALOG + "/mcp", {"jsonrpc": "2.0", "id": 2, "method": "initialize", "params": {"protocolVersion": "2025-06-18"}})
    body = r.json() if r.status == 200 else None
    mv = None
    try:
        mv = body["result"]["serverInfo"]["version"]
    except (KeyError, TypeError):
        pass
    rep.check(mv is not None and mv == version, "MCP serverInfo.version equals the status version", "MCP initialize answers %d, serverInfo.version=%r, status version=%r" % (r.status, mv, version))
    status, tools = L.mcp_tools(a)
    rep.check(tools is not None and all(t in tools for t in L.MCP_TOOLS), "MCP tools/list gives the administrator the %d tools" % len(L.MCP_TOOLS),
              "MCP tools/list answers %d with %r" % (status, tools))


# ------------------------------------------------------------------ scenario 2

def preflight(ctx, rep):
    """The Data Services reads the suite deletes by: the table answers and the filter parameter is honoured (a server that
    ignored it would answer every row, and the clean-up must never delete those)."""
    if ctx.ds is None:
        rep.fail("the instance did not say where the catalog dataset is: nothing was created")
        return False
    r, rows = ctx.ds.rows("Source", "./id=%s" % L.xp(ctx.code + "_NOSUCH"))
    if rows is None:
        rep.fail("Data Services GET %s/Source answers %d (%s): the suite needs it to verify and clean up; nothing was created" % (ctx.ds.root, r.status, r.excerpt()))
        return False
    if rows:
        rep.fail("Data Services ignored the filter parameter (%d rows for an impossible key): refusing to create or delete anything" % len(rows))
        return False
    r, rows = ctx.ds.rows("Source", "./id=%s" % L.xp(ctx.code))
    if rows:
        rep.fail("a source %s already exists: refusing to continue (run again)" % ctx.code)
        return False
    return True


def post_ol(ctx, events, dry=False, client=None):
    return (client or ctx.admin).post(L.CATALOG + "/v1/openlineage" + ("?dryRun=true" if dry else ""), events)


def scratch_counts(ctx):
    pfx = ctx.code + ":"
    out = {}
    out["assets"], _ = key_set(ctx, "Asset", "assetKey", "starts-with(./assetKey,%s)" % L.xp(pfx))
    out["columns"], _ = key_set(ctx, "Column", "columnKey", "starts-with(./columnKey,%s)" % L.xp(pfx))
    out["edges"], _ = key_set(ctx, "LineageEdge", "edgeKey", "starts-with(./edgeKey,%s)" % L.xp(pfx))
    out["jobs"], _ = count_scratch(ctx, "Job", "./namespace=%s" % L.xp(ctx.names["ns"]))
    out["runs"], _ = count_scratch(ctx, "Run", "starts-with(./externalRunId,%s)" % L.xp(ctx.code))
    return out


def s2_openlineage(ctx, rep):
    rep.section("2. OpenLineage import (%s)" % ctx.code)
    if not preflight(ctx, rep):
        return False
    ctx.source_created = True  # set before the call: a timeout may hide a row that was written
    r = ctx.ds.insert("Source", L.source_row(ctx.code))
    if r.status not in (200, 201):
        rep.fail("creating the scratch source answers %d: %s" % (r.status, r.excerpt()))
        return False
    rep.ok("scratch source %s created (lineage namespace %s)" % (ctx.code, ctx.names["ns"]))
    r, rows = ctx.ds.rows("Source", "./id=%s" % L.xp(ctx.code + "_NOSUCH"))
    if rows is None or rows:
        rep.fail("Data Services does not filter Source rows by key (answer %d, %r rows): the checks and the clean-up cannot be trusted, stopping" % (r.status, None if rows is None else len(rows)))
        return False
    events = L.build_events(ctx.code)
    exp = ctx.keys

    # a dry run writes nothing
    r = post_ol(ctx, events, dry=True)
    rep_json = r.json() if r.status in (200, 207) else None
    rep.check(r.status == 200 and isinstance(rep_json, dict) and rep_json.get("dryRun") is True and not rep_json.get("errors"),
              "POST /openlineage?dryRun=true answers 200 with dryRun=true and no error",
              "dry run answers %d: %s" % (r.status, r.excerpt()))
    c = scratch_counts(ctx)
    rep.check(all(not c[k] for k in c) and all(c[k] is not None for k in c), "a dry run wrote nothing (no asset, column, edge, job or run)",
              "after a dry run: %s" % dict((k, (len(v) if isinstance(v, set) else v)) for k, v in c.items()))

    # the real import
    ctx.imported = True  # set before the call, same reason
    r = post_ol(ctx, events)
    j = r.json() if r.status in (200, 207) else None
    if not rep.check(r.status == 200 and isinstance(j, dict) and not j.get("errors"), "POST /openlineage answers 200 without error",
                     "import answers %d: %s" % (r.status, r.excerpt(400))):
        return False
    ctx.import_ok = True
    rep.check(j.get("assetsCreated") == 3 and j.get("columnsCreated") == 5 and j.get("sourcesCreated") == 0,
              "the report counts 3 assets and 5 columns created, no extra source",
              "report: assetsCreated=%r columnsCreated=%r sourcesCreated=%r (expected 3, 5, 0; the namespace must resolve to %s)" % (j.get("assetsCreated"), j.get("columnsCreated"), j.get("sourcesCreated"), ctx.code))
    c = scratch_counts(ctx)
    rep.check(c["assets"] == exp["assets"], "the assets have the natural keys source:qualifiedName (accent, quote and space kept)",
              "asset keys are %r, expected %r" % (c["assets"], exp["assets"]))
    rep.check(c["columns"] == exp["columns"], "the columns have the natural keys assetKey.name",
              "column keys are %r, expected %r" % (sorted(c["columns"] or []), sorted(exp["columns"])))
    rep.check(c["edges"] == exp["edges"], "the lineage edges have the keys from>to (column level, and table level for the output without column lineage)",
              "edge keys are %r, expected %r" % (sorted(c["edges"] or []), sorted(exp["edges"])))
    rep.check(c["jobs"] == 1 and c["runs"] == 1, "one job and one run (START and COMPLETE are the same run)", "jobs=%r runs=%r" % (c["jobs"], c["runs"]))
    r, rows = ctx.ds.rows("Asset", "./assetKey=%s" % L.xp(exp["a_out"]))
    rep.check(rows is not None and len(rows) == 1 and L.fv(rows[0], "source") == ctx.code, "the asset with a quote, a space and an accent is found by its key, under the scratch source",
              "lookup by key answers %d, rows=%r" % (r.status, None if rows is None else len(rows)))

    # idempotent
    before = c
    r = post_ol(ctx, events)
    j2 = r.json() if r.status in (200, 207) else None
    rep.check(r.status == 200 and isinstance(j2, dict) and j2.get("assetsCreated") == 0 and j2.get("columnsCreated") == 0 and j2.get("sourcesCreated") == 0 and not j2.get("errors"),
              "the same events posted again create no asset, column or source", "second import answers %d: %s" % (r.status, r.excerpt(300)))
    after = scratch_counts(ctx)
    rep.check(after == before, "...and no row appears: no duplicate asset, column, edge, job or run",
              "after the second import: %s" % dict((k, (len(v) if isinstance(v, set) else v)) for k, v in after.items()))
    return True


# ------------------------------------------------------------------ scenario 3

def s3_reads(ctx, rep):
    rep.section("3. Lineage routes and MCP tools find the scratch objects (administrator)")
    if not ctx.import_ok:
        rep.skip("the scratch import did not succeed: the reads were not run")
        return
    a, e, n = ctx.admin, ctx.keys, ctx.names
    q = urllib.parse.quote
    r = a.get(L.CATALOG + "/v1/lineage/neighbors?asset=%s&direction=up" % q(e["a_out"], safe=""))
    j = r.json() if r.status == 200 else None
    ids = [x.get("id") for x in (j or {}).get("nodes", [])] if isinstance(j, dict) else []
    rep.check(e["a_in"] in ids, "GET /lineage/neighbors (up) of the accented output finds the input", "neighbors answers %d: %s" % (r.status, r.excerpt()))
    r = a.get(L.CATALOG + "/v1/lineage/neighbors?asset=%s&direction=down" % q(e["a_in"], safe=""))
    j = r.json() if r.status == 200 else None
    ids = [x.get("id") for x in (j or {}).get("nodes", [])] if isinstance(j, dict) else []
    rep.check(e["a_out"] in ids and e["a_aud"] in ids, "GET /lineage/neighbors (down) of the input finds both outputs", "neighbors answers %d, nodes %r" % (r.status, ids))
    r = a.get(L.CATALOG + "/v1/lineage/links?asset=%s" % q(e["a_out"], safe=""))
    j = r.json() if r.status == 200 else None
    rep.check(isinstance(j, dict) and j.get("total") == 2, "GET /lineage/links: the two column-level links of the output", "links answers %d: %s" % (r.status, r.excerpt()))
    r = a.get(L.CATALOG + "/v1/lineage/attributes?asset=%s" % q(e["a_out"], safe=""))
    j = r.json() if r.status == 200 else None
    names = [x.get("name") for x in (j or {}).get("attributes", [])] if isinstance(j, dict) else []
    rep.check(all(c in names for c in n["out_cols"]), "GET /lineage/attributes lists the columns with their quote, accent and space", "attributes answers %d, names %r" % (r.status, names))
    r = a.get(L.CATALOG + "/v1/lineage/neighbors?asset=%s&direction=up" % q(e["a_out"] + "-no-such", safe=""))
    rep.check(r.status == 404, "an unknown asset key answers 404", "unknown asset answers %d" % r.status)

    status, data, err = L.mcp_call(a, "catalog_search", {"query": "raw orders %s" % n["ts"], "kinds": "asset", "limit": 10})
    hits = [x.get("id") for x in (data or {}).get("assets", [])] if isinstance(data, dict) else []
    rep.check(not err and e["a_in"] in hits, "MCP catalog_search finds the scratch input by name", "catalog_search answers %d err=%r data=%s" % (status, err, str(data)[:200]))
    status, data, err = L.mcp_call(a, "catalog_search", {"query": "cafe ete %s" % n["ts"], "kinds": "asset", "limit": 10})
    hits = [x.get("id") for x in (data or {}).get("assets", [])] if isinstance(data, dict) else []
    rep.check(not err and e["a_out"] in hits, "MCP catalog_search finds the accented, quoted output without its accents", "catalog_search answers %d err=%r data=%s" % (status, err, str(data)[:200]))
    status, data, err = L.mcp_call(a, "describe_asset", {"asset": e["a_out"]})
    cols = [x.get("name") for x in (data or {}).get("columns", [])] if isinstance(data, dict) else []
    rep.check(not err and isinstance(data, dict) and data.get("id") == e["a_out"] and all(c in cols for c in n["out_cols"]),
              "MCP describe_asset (by asset key) returns the asset and its columns", "describe_asset answers %d err=%r data=%s" % (status, err, str(data)[:200]))
    status, data, err = L.mcp_call(a, "get_lineage", {"asset": e["a_out"], "direction": "upstream", "depth": 1})
    up = (data or {}).get("upstream") if isinstance(data, dict) else None
    rep.check(not err and isinstance(up, list) and any(n["in_name"] in str(x.get("from")) for x in up), "MCP get_lineage (upstream) names the input table",
              "get_lineage answers %d err=%r data=%s" % (status, err, str(data)[:300]))
    status, data, err = L.mcp_call(a, "get_lineage", {"asset": e["a_out"], "column": n["out_cols"][1], "direction": "upstream", "depth": 1})
    up = (data or {}).get("upstream") if isinstance(data, dict) else None
    rep.check(not err and isinstance(up, list) and any(n["in_cols"][1] in str(x.get("from")) for x in up), "MCP get_lineage at column level follows a column with a space (%s)" % n["out_cols"][1],
              "column-level get_lineage answers %d err=%r data=%s" % (status, err, str(data)[:300]))


# ------------------------------------------------------------------ scenario 4

def s4_rights(ctx, rep):
    rep.section("4. Rights")
    if ctx.norole is None:
        rep.skip("EBX_AUTH_NOROLE is not set: the rights scenario was not run")
        return
    nr, e, n = ctx.norole, ctx.keys, ctx.names
    q = urllib.parse.quote
    routes = [
        ("GET", "/v1/status", None),
        ("GET", "/v1/lineage/neighbors?asset=%s&direction=up" % q(e["a_out"], safe=""), None),
        ("GET", "/v1/lineage/attributes?asset=%s" % q(e["a_out"], safe=""), None),
        ("POST", "/v1/openlineage?dryRun=true", []),
        ("GET", "/v1/approvals/requests/999999999999/link", None),
        ("POST", "/v1/approvals/requests/999999999999/decision", {"decision": "REJECTED", "comment": ctx.code}),
    ]

    def refusals(client, label, expected_routes):
        for method, path, body in expected_routes:
            r = client.request(method, L.CATALOG + path, body=body)
            shown = "%s %s" % (method, path.split("?")[0])
            rep.check(r.status == 403, "%s: %s is refused (403)" % (label, shown), "%s: %s answers %d (expected 403): %s" % (label, shown, r.status, r.excerpt()))

    # 4a. no right at all
    refusals(nr, "no role", routes)
    r = nr.get(L.CATALOG + "/v1/openlineage")
    rep.check(r.status == 200, "no role: GET /v1/openlineage (the health check) stays open to an authenticated account", "no role: GET /v1/openlineage answers %d" % r.status)
    status, tools = L.mcp_tools(nr)
    rep.check(status == 200 and tools == [], "no role: MCP tools/list is empty", "no role: MCP tools/list answers %d with %r" % (status, tools))
    status, data, err = L.mcp_call(nr, "catalog_search", {"query": "raw orders %s" % n["ts"]})
    rep.check(err and not (isinstance(data, dict) and data.get("assets")), "no role: MCP catalog_search is refused and returns nothing", "no role: catalog_search answers %d err=%r data=%s" % (status, err, str(data)[:200]))
    nds = L.Ds(nr, ctx.dataspace, ctx.dataset)
    r, rows = nds.rows("Asset", "starts-with(./assetKey,%s)" % L.xp(ctx.code + ":"))
    if r.status != 200 and L.ebx_denies(r.text):
        rep.skip("no role: reading Asset rows through Data Services is refused by EBX itself, not by the module's table rule (%s)" % r.excerpt(120))
    else:
        rep.check(r.status in (403, 404) or (r.status == 200 and rows == []), "no role: no scratch Asset row is visible through Data Services (%d)" % r.status,
                  "no role: Data Services answers %d with %r rows for the scratch assets" % (r.status, None if rows is None else len(rows)))

    # 4b. Everyone -> CONSUME, temporarily
    if not ctx.import_ok:
        rep.skip("the scratch import did not succeed: the CONSUME phase was not run")
        return
    ds = ctx.ds
    r, existing = ds.rows("AccessRight", "./profile='Beveryone'")
    if existing is None:
        rep.skip("the table Access rights cannot be read (%d): the CONSUME phase was not run" % r.status)
        return
    if existing and L.fv(existing[0], "right") != "CONSUME":
        rep.skip("a row Everyone -> %s already exists in Access rights: the suite never changes an existing row, the CONSUME phase was not run" % L.fv(existing[0], "right"))
        return
    if not existing:
        r = ds.insert("AccessRight", {"profile": "Beveryone", "right": "CONSUME", "comment": ctx.code + ": temporary row of the integration test"})
        if r.status not in (200, 201):
            rep.skip("the Access rights row Everyone -> CONSUME could not be written (%d: %s): the CONSUME phase was not run" % (r.status, r.excerpt()))
            return
        ctx.access_row_added = True
        rep.ok("temporary Access rights row Everyone -> CONSUME added")
    else:
        rep.ok("a row Everyone -> CONSUME already exists: used as is, left alone")
    try:
        time.sleep(RIGHTS_CACHE_SECONDS)
        status, tools = L.mcp_tools(nr)
        rep.check(status == 200 and tools and "catalog_search" in tools and all(t in L.MCP_TOOLS for t in tools), "CONSUME: MCP tools/list lists the %d read tools" % len(tools or []),
                  "CONSUME: tools/list answers %d with %r" % (status, tools))
        status, data, err = L.mcp_call(nr, "catalog_search", {"query": "raw orders %s" % n["ts"], "kinds": "asset"})
        hits = [x.get("id") for x in (data or {}).get("assets", [])] if isinstance(data, dict) else []
        no_access = isinstance(data, dict) and "no access to the data catalog" in str(data.get("error", "")).lower()
        data_visible = False
        if no_access:
            rep.skip("CONSUME: the account has no EBX read permission on the catalog dataset (%s): the module's table rules cannot be exercised, grant it in Administration to run this phase" % data.get("error"))
        else:
            data_visible = rep.check(not err and e["a_in"] in hits, "CONSUME: catalog_search finds the scratch table", "CONSUME: catalog_search answers %d err=%r data=%s" % (status, err, str(data)[:200]))
        r = nr.get(L.CATALOG + "/v1/lineage/neighbors?asset=%s&direction=up" % q(e["a_out"], safe=""))
        if data_visible:
            rep.check(r.status == 200, "CONSUME: GET /lineage/neighbors answers 200", "CONSUME: neighbors answers %d: %s" % (r.status, r.excerpt()))
        # audit D2-01: a column an EBX record rule hides from the account is neither named nor counted by the attribute view.
        # The rule is the operator's (no REST route writes one): hide the scratch column "total amount" (key = <out asset key>.total amount)
        # from EBX_AUTH_NOROLE with a record rule on Column, then set EBX_ITEST_HIDDEN_COLUMN=1.
        if data_visible:
            if not os.environ.get("EBX_ITEST_HIDDEN_COLUMN"):
                rep.skip("CONSUME: EBX_ITEST_HIDDEN_COLUMN is not set: the hidden-column check of /lineage/attributes was not run")
            else:
                hidden = L.column_key(e["a_out"], n["out_cols"][1])
                shown = L.column_key(e["a_out"], n["out_cols"][0])
                r = nr.get(L.CATALOG + "/v1/lineage/attributes?asset=%s" % q(e["a_out"], safe=""))
                ids = [x.get("id") for x in (r.json() or {}).get("attributes", [])] if r.status == 200 else []
                rep.check(r.status == 200 and shown in ids, "CONSUME: /lineage/attributes lists the readable scratch column", "CONSUME: /lineage/attributes answers %d with ids %r" % (r.status, ids))
                rep.check(r.status == 200 and hidden not in ids and hidden not in r.text and n["out_cols"][1] not in r.text,
                          "CONSUME: /lineage/attributes does not name the column the record rule hides",
                          "CONSUME: /lineage/attributes leaks the hidden column (%d): %s" % (r.status, r.excerpt(200)))
        # what CONSUME does not open
        refusals(nr, "CONSUME", [routes[0], routes[3], routes[4], routes[5]])  # status (ADMINISTER), ingestion (ADMINISTER), approval link and decision (STEWARD)
        r = nr.get(L.CATALOG + "/v1/tagging/llm")
        rep.check(r.status == 403, "CONSUME: GET /tagging/llm (STEWARD) is refused (403)", "CONSUME: GET /tagging/llm answers %d" % r.status)
        # a no-op write is refused by the table rules (the EBX permission is not touched)
        if data_visible:
            src_path = ds.table_path("Source") + "/" + q(ctx.code, safe="")
            r = nds.update(src_path, {"label": L.source_row(ctx.code)["label"]})
            if r.status == 403 and L.ebx_denies(r.text):
                rep.skip("CONSUME: the no-op PUT on the scratch Source is refused by EBX permissions, not by the module (%s)" % r.excerpt(120))
            else:
                rep.check(r.status == 403, "CONSUME: a no-op PUT on the scratch Source is refused (403: %s)" % r.excerpt(100),
                          "CONSUME: a no-op PUT on the scratch Source answers %d (expected 403): %s" % (r.status, r.excerpt()))
            r, doms = ds.rows("Domain")
            if doms:
                label = L.fv(doms[0], "label")
                path = L.row_url_path(doms[0])
                if label is not None and path and path.startswith(L.DS_ROOT):
                    r = nds.update(path, {"label": label})
                    if r.status == 403 and L.ebx_denies(r.text):
                        rep.skip("CONSUME: the no-op PUT on a Domain is refused by EBX permissions, not by the module (%s)" % r.excerpt(120))
                    else:
                        rep.check(r.status == 403, "CONSUME: a no-op PUT on a Domain is refused (403: %s)" % r.excerpt(100),
                                  "CONSUME: a no-op PUT on a Domain answers %d (expected 403): %s" % (r.status, r.excerpt()))
                else:
                    rep.skip("no Domain row could be addressed: the Domain write check was not run")
            else:
                rep.skip("the catalog has no Domain row: the Domain write check was not run")
    finally:
        if ctx.access_row_added:
            remove_access_row(ctx, rep)
    # 4c. the row is gone: the account is refused again
    if not existing:
        time.sleep(RIGHTS_CACHE_SECONDS)
        status, tools = L.mcp_tools(nr)
        rep.check(status == 200 and tools == [], "after the row is removed the account has no tool again", "after the removal tools/list answers %d with %r" % (status, tools))
        r = nr.get(L.CATALOG + "/v1/lineage/neighbors?asset=%s&direction=up" % q(e["a_out"], safe=""))
        rep.check(r.status == 403, "...and is refused again on /lineage/neighbors (403)", "after the removal neighbors answers %d" % r.status)


def remove_access_row(ctx, rep=None):
    """Deletes the Everyone -> CONSUME row if (and only if) this run added it."""
    if not ctx.access_row_added:
        return True
    r, rows = ctx.ds.rows("AccessRight", "./profile='Beveryone'")
    ok = False
    if rows is not None:
        ok = True
        for row in rows:
            if L.fv(row, "right") == "CONSUME" and str(L.fv(row, "comment") or "").startswith(ctx.code):
                d = ctx.ds.delete_row("AccessRight", row, "profile")
                ok = ok and d is not None and d.status in (200, 204)
                if d is None or d.status not in (200, 204):
                    ctx.cleanup_problems.append("AccessRight Everyone->CONSUME: delete answered %s" % (d.status if d else "no key"))
            else:
                ctx.cleanup_problems.append("AccessRight Everyone row is not the one this run added: left alone")
    if ok:
        ctx.access_row_added = False
        if rep:
            rep.ok("temporary Access rights row removed")
    else:
        ctx.cleanup_problems.append("the temporary Access rights row (Everyone -> CONSUME) may still be there: remove it by hand")
        if rep:
            rep.fail("the temporary Access rights row could not be removed: remove Everyone -> CONSUME by hand")
    return ok


# ------------------------------------------------------------------ scenario 5

def s5_approvals(ctx, rep):
    rep.section("5. Approval links")
    for label, token in L.forged_tokens():
        t = urllib.parse.quote(token, safe="")
        r = ctx.anon.get(L.CATALOG + "/v1/approvals/" + t, headers={"Accept": "text/html"})
        body = (r.text or "")
        refused = r.status == 410 and 'name="decision"' not in body and "<textarea" not in body.lower()
        rep.check(refused, "forged token (%s): GET answers 410 and shows no approval form" % label,
                  "forged token (%s): GET answers %d (expected 410 with no form): %s" % (label, r.status, r.excerpt()))
        r = ctx.anon.post(L.CATALOG + "/v1/approvals/" + t, "decision=APPROVED&comment=" + urllib.parse.quote(ctx.code), headers={"Accept": "text/html"},
                          content_type="application/x-www-form-urlencoded")
        rep.check(r.status == 410, "forged token (%s): POST of an approval answers 410" % label, "forged token (%s): POST answers %d (expected 410): %s" % (label, r.status, r.excerpt()))
    # a forged token must never learn that it was "almost" right
    name, token = L.forged_tokens()[1]
    r = ctx.anon.get(L.CATALOG + "/v1/approvals/" + urllib.parse.quote(token, safe=""), headers={"Accept": "text/html"})
    rep.check("expired" not in (r.text or "").lower(), "a forged token with a past expiry is told 'not valid', not 'expired' (EXPIRED is only for a correctly signed link)",
              "the page for a forged past-expiry token mentions expiry: %s" % r.excerpt())
    r = ctx.admin.get(L.CATALOG + "/v1/approvals/requests/999999999999/link")
    rep.check(r.status == 404, "administrator: the link of an unknown access request answers 404", "administrator: GET approvals/requests/<unknown>/link answers %d: %s" % (r.status, r.excerpt()))
    rep.skip("approval link replay/expiry with a genuine link: needs a PENDING access request waiting on a signed link (governance settings: externalApprovalLinks, linkSecret, publicBaseUrl; a CatalogAccessRequest workflow instance) "
             "and the suite neither reads the secret nor changes those settings; covered offline by ExternalApprovalsTest (signature, expiry, single use, setting off)")


# ------------------------------------------------------------------ clean-up and scenario 6

def cleanup(ctx):
    """Deletes what this run created, in an order that respects the foreign keys. Never deletes a row that does not say it is a
    scratch row itself. Returns nothing: problems go to ctx.cleanup_problems and the scenario 6 checks the result."""
    if ctx.ds is None or not (ctx.source_created or ctx.imported):
        remove_access_row(ctx)
        return
    remove_access_row(ctx)
    for table, key_field, filt, gfield, gprefix, gequals, required in sweeps(ctx):
        for _round in range(4):
            r, rows = ctx.ds.rows(table, filt)
            if rows is None:
                if required:
                    ctx.cleanup_problems.append("%s: cannot be read (%d), rows may remain" % (table, r.status))
                break
            if not rows:
                break
            if len(rows) > 300:
                ctx.cleanup_problems.append("%s: %d rows match the scratch filter, refusing to delete so many" % (table, len(rows)))
                break
            for row in rows:
                if not L.guard_ok(row, gfield, gprefix, gequals):
                    ctx.cleanup_problems.append("%s: a row that does not carry the scratch marker matched the filter, left alone" % table)
                    continue
                d = ctx.ds.delete_row(table, row, key_field)
                if d is None or d.status not in (200, 204):
                    ctx.cleanup_problems.append("%s: delete of %s answered %s %s" % (table, ctx.ds.row_key(row, key_field), d.status if d else "-", d.excerpt(100) if d else ""))
        ctx.swept_tables.append(table)


def s6_cleanup_check(ctx, rep):
    rep.section("6. Clean-up verification")
    if ctx.ds is None or not (ctx.source_created or ctx.imported):
        rep.skip("nothing was created: nothing to verify")
        return
    leftovers = []
    for table, key_field, filt, gfield, gprefix, gequals, required in sweeps(ctx):
        n, r = count_scratch(ctx, table, filt)
        if n is None:
            if required:
                leftovers.append("%s: cannot be read (%d)" % (table, r.status))
            continue
        if n:
            leftovers.append("%s: %d row(s)" % (table, n))
    for table in ("Source", "Asset", "Column", "LineageEdge", "Job", "Run"):
        sel = [x for x in sweeps(ctx) if x[0] == table][0]
        n, r = count_scratch(ctx, table, sel[2])
        if n == 0:
            rep.ok("no %s row of %s remains" % (table, ctx.code))
        elif n is None:
            rep.fail("%s cannot be read to verify the clean-up (%d)" % (table, r.status))
        else:
            rep.fail("%d %s row(s) of %s remain: delete them by hand (filter %s)" % (n, table, ctx.code, sel[2]))
    extra = [x for x in leftovers if x.split(":")[0] not in ("Source", "Asset", "Column", "LineageEdge", "Job", "Run")]
    if extra:
        rep.fail("rows of other tables remain: %s" % "; ".join(extra))
    r, rows = ctx.ds.rows("AccessRight", "./profile='Beveryone'")
    left = [row for row in (rows or []) if str(L.fv(row, "comment") or "").startswith(ctx.code)]
    rep.check(not left, "no temporary Access rights row remains", "the temporary Access rights row (Everyone -> CONSUME, comment %s) remains: delete it by hand" % ctx.code)
    for p in ctx.cleanup_problems:
        rep.fail("clean-up: " + p)


# ------------------------------------------------------------------ main

class Interrupted(Exception):
    pass


def main(argv):
    if len(argv) != 2:
        print("usage: run.py <base-url>", file=sys.stderr)
        return 2
    admin_auth = os.environ.get("EBX_AUTH", "")
    norole_auth = os.environ.get("EBX_AUTH_NOROLE", "")
    allow_http = os.environ.get("ITEST_ALLOW_CLEAR_HTTP") == "1"
    if not admin_auth:
        print("FAIL  EBX_AUTH (user:password of an EBX administrator) is not set: nothing was run", file=sys.stderr)
        return 2
    try:
        ctx = Ctx(argv[1].rstrip("/"), admin_auth, norole_auth or None, allow_http)
    except ValueError as ex:
        print("FAIL  %s" % ex, file=sys.stderr)
        return 2

    def on_term(signum, frame):
        raise Interrupted()
    signal.signal(signal.SIGTERM, on_term)

    rep = Report()
    print("Integration test of %s (scratch code %s)" % (argv[1], ctx.code), flush=True)
    try:
        for scenario in (s1_contract, s2_openlineage, s3_reads, s4_rights, s5_approvals):
            try:
                result = scenario(ctx, rep)
                if scenario is s1_contract and ctx.ds is None:
                    rep.fail("the catalog is not reachable or not installed: the other scenarios were not run")
                    break
            except (KeyboardInterrupt, Interrupted):
                raise
            except Exception as ex:  # a crash of the suite is a failure, never a silent pass
                rep.fail("%s crashed: %s: %s" % (scenario.__name__, type(ex).__name__, ex))
    except (KeyboardInterrupt, Interrupted):
        rep.fail("interrupted: cleaning up before leaving")
    finally:
        try:
            cleanup(ctx)
        except Exception as ex:
            ctx.cleanup_problems.append("clean-up crashed: %s: %s" % (type(ex).__name__, ex))
    try:
        s6_cleanup_check(ctx, rep)
    except Exception as ex:
        rep.fail("scenario 6 crashed: %s: %s" % (type(ex).__name__, ex))
    print("\n%d passed, %d failed, %d skipped" % (rep.passed, rep.failed, rep.skipped), flush=True)
    return 0 if rep.failed == 0 else 1


if __name__ == "__main__":
    sys.exit(main(sys.argv))
