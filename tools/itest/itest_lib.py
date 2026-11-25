# -*- coding: utf-8 -*-
"""Helpers of the data catalog integration suite (audit D-17): HTTP client, Data Services client, scratch names and
OpenLineage events, forged approval tokens. Python 3 standard library only. The pure parts (everything that builds a
name, a key, an event, a filter or reads a row) are unit tested offline by test_itest_lib.py; the HTTP parts only run
against the instance named on the command line.

Credentials come from the environment and live only in memory: they are never put in a URL, a command line or an output
line (a response excerpt is printed, a request header never)."""
import base64
import http.client
import json
import os
import re
import socket
import ssl
import time
import urllib.parse

CATALOG = "/ebx-data-catalog/rest"
DS_ROOT = "/ebx-dataservices/rest/data/v1"
EXPECTED_FEATURES = ("runEvents", "jobEvents", "sources", "naturalKeys")
MCP_TOOLS = ("catalog_search", "describe_product", "describe_asset", "explain_term", "get_lineage", "check_freshness", "get_contract")


# ------------------------------------------------------------------ the instance and its credentials

def is_local_host(host):
    h = (host or "").lower()
    return h in ("localhost", "127.0.0.1", "::1") or h.startswith("127.") or h.endswith(".localhost")


def check_target(base, allow_clear_http=False):
    """Returns (scheme, host, port, prefix) or raises ValueError. A password sent in clear over http is refused unless
    the host is this machine (or the operator says so explicitly, see ITEST_ALLOW_CLEAR_HTTP in docs/OPERATIONS.md)."""
    parts = urllib.parse.urlsplit(base)
    if parts.scheme not in ("http", "https") or not parts.hostname:
        raise ValueError("the base URL must start with http:// or https:// and name a host")
    if parts.query or parts.fragment or parts.username or parts.password:
        raise ValueError("the base URL must be scheme://host[:port] only (no credentials, query or fragment)")
    if parts.scheme == "http" and not is_local_host(parts.hostname) and not allow_clear_http:
        raise ValueError("refusing to send credentials in clear over http to %s: use https (or a local address)" % parts.hostname)
    port = parts.port or (443 if parts.scheme == "https" else 80)
    return parts.scheme, parts.hostname, port, parts.path.rstrip("/")


class Resp(object):
    def __init__(self, status, headers, text):
        self.status = status
        self.headers = headers
        self.text = text
        self._json = None
        self._parsed = False

    def json(self):
        if not self._parsed:
            self._parsed = True
            try:
                self._json = json.loads(self.text) if self.text else None
            except ValueError:
                self._json = None
        return self._json

    def header(self, name):
        return self.headers.get(name.lower())

    def excerpt(self, n=160):
        t = re.sub(r"\s+", " ", self.text or "").strip()
        return t if len(t) <= n else t[: n - 1] + "..."


class Client(object):
    """One identity (or none) against one instance. No redirect is ever followed, so a credential cannot leave the host."""

    def __init__(self, base, auth=None, allow_clear_http=False, timeout=90):
        self.scheme, self.host, self.port, self.prefix = check_target(base, allow_clear_http)
        self.timeout = timeout
        self._authorization = None
        if auth:
            if ":" not in auth or auth.startswith(":"):
                raise ValueError("the credentials must look like user:password")
            self._authorization = "Basic " + base64.b64encode(auth.encode("utf-8")).decode("ascii")

    def request(self, method, path, body=None, headers=None, content_type=None):
        hdrs = {"Accept": "application/json", "X-Requested-With": "XMLHttpRequest", "Accept-Language": "en", "Connection": "close"}
        if self._authorization:
            hdrs["Authorization"] = self._authorization
        if headers:
            hdrs.update(headers)
        data = None
        if body is not None:
            if isinstance(body, (dict, list)):
                data = json.dumps(body, ensure_ascii=False).encode("utf-8")
                content_type = content_type or "application/json; charset=UTF-8"
            elif isinstance(body, str):
                data = body.encode("utf-8")
                content_type = content_type or "application/json; charset=UTF-8"
            else:
                data = body
            hdrs["Content-Type"] = content_type
        if self.scheme == "https":
            conn = http.client.HTTPSConnection(self.host, self.port, timeout=self.timeout, context=ssl.create_default_context())
        else:
            conn = http.client.HTTPConnection(self.host, self.port, timeout=self.timeout)
        try:
            conn.request(method, self.prefix + path, body=data, headers=hdrs)
            r = conn.getresponse()
            raw = r.read()
            headers_out = dict((k.lower(), v) for k, v in r.getheaders())
            return Resp(r.status, headers_out, raw.decode("utf-8", "replace"))
        except (socket.timeout, OSError, http.client.HTTPException) as ex:
            return Resp(0, {}, "transport error: %s" % ex)
        finally:
            conn.close()

    def get(self, path, **kw):
        return self.request("GET", path, **kw)

    def post(self, path, body=None, **kw):
        return self.request("POST", path, body=body, **kw)


# ------------------------------------------------------------------ XPath, Data Services rows

def xp(value):
    """An XPath string literal, quotes doubled (what CatalogKeys.literal does on the server)."""
    return "'" + str(value).replace("'", "''") + "'"


def fv(row, field):
    """The value of a field in a Data Services row, whatever the shape: {field: {"content": v}}, {field: v} or
    {"content": {field: {"content": v}}}. None when the row does not carry it."""
    if not isinstance(row, dict):
        return None
    cand = row.get(field)
    if cand is None and isinstance(row.get("content"), dict):
        cand = row["content"].get(field)
    if isinstance(cand, dict):
        cand = cand.get("content")
    return cand


def row_url_path(row):
    """The path (never the host: a credential goes to the instance named on the command line only) of a row's details link."""
    d = row.get("details") if isinstance(row, dict) else None
    if isinstance(d, dict):
        d = d.get("href") or d.get("url")
    if not isinstance(d, str) or not d:
        return None
    parts = urllib.parse.urlsplit(d)
    return parts.path + ("?" + parts.query if parts.query else "")


def guard_ok(row, field, prefix, equals=False):
    """True only when the row itself says it is a scratch row: the field has the scratch value, or (when the row
    carries no content) the decoded details link names the scratch code. Used before every delete."""
    value = fv(row, field)
    if value is not None:
        value = str(value)
        return value == prefix if equals else value.startswith(prefix)
    path = row_url_path(row)
    return bool(path) and not equals and prefix in urllib.parse.unquote(path)


class Ds(object):
    def __init__(self, client, dataspace, dataset):
        self.c = client
        self.root = "%s/B%s/%s/root/" % (DS_ROOT, dataspace, dataset)

    def table_path(self, table):
        return self.root + table

    def rows(self, table, filt=None):
        q = [("pageSize", "1000")]
        if filt:
            q.append(("filter", filt))
        r = self.c.get(self.table_path(table) + "?" + urllib.parse.urlencode(q, quote_via=urllib.parse.quote))
        data = r.json() if r.status == 200 else None
        rows = data.get("rows") if isinstance(data, dict) else None
        return r, (rows if isinstance(rows, list) else None)

    def insert(self, table, values):
        content = dict((k, {"content": v}) for k, v in values.items())
        return self.c.post(self.table_path(table), {"rows": [{"content": content}]})

    def update(self, path, values):
        content = dict((k, {"content": v}) for k, v in values.items())
        return self.c.request("PUT", path, body={"content": content})

    def delete_row(self, table, row, key_field):
        path = row_url_path(row)
        if not path or not path.startswith(DS_ROOT):
            key = fv(row, key_field)
            if key is None:
                return None
            path = self.table_path(table) + "/" + urllib.parse.quote(str(key), safe="")
        return self.c.request("DELETE", path)

    def row_key(self, row, key_field):
        v = fv(row, key_field)
        if v is not None:
            return str(v)
        p = row_url_path(row)
        if p:
            tail = p.split("?")[0].rsplit("/", 1)[-1]
            return urllib.parse.unquote(tail)
        return None


# ------------------------------------------------------------------ scratch objects

def new_code(now=None):
    return "ITEST_" + time.strftime("%Y%m%d%H%M%S", time.gmtime(now))


def scratch_names(code):
    """Every name the suite creates, derived from the scratch source code. A quote, a space and an accent are in
    on purpose: the natural keys must carry them exactly as written."""
    ts = code[len("ITEST_"):]
    schema = "itest_" + ts
    return {
        "code": code, "ts": ts, "ns": "itest://" + ts,
        "job": "itest_job_" + ts, "run": code + "-run-1",
        "in_name": schema + ".raw_orders",
        "out_name": schema + ".Café d'été",
        "aud_name": schema + ".audit_trail",
        "in_cols": ["id", "unit price"],
        "out_cols": ["o'brien café", "total amount"],
        "aud_cols": ["note"],
    }


def asset_key(code, name):
    return code + ":" + name


def column_key(akey, name):
    return akey + "." + name


def edge_key(from_key, to_key):
    return from_key + ">" + to_key


def expected_keys(code):
    n = scratch_names(code)
    a_in, a_out, a_aud = (asset_key(code, n[k]) for k in ("in_name", "out_name", "aud_name"))
    cols = set(column_key(a_in, c) for c in n["in_cols"]) | set(column_key(a_out, c) for c in n["out_cols"]) | set(column_key(a_aud, c) for c in n["aud_cols"])
    edges = set([
        edge_key(column_key(a_in, "id"), column_key(a_out, n["out_cols"][0])),
        edge_key(column_key(a_in, "unit price"), column_key(a_out, n["out_cols"][1])),
        edge_key(a_in, a_aud),  # the output without column lineage: a table-level edge
    ])
    return {"assets": set([a_in, a_out, a_aud]), "a_in": a_in, "a_out": a_out, "a_aud": a_aud, "columns": cols, "edges": edges}


def build_events(code, now=None):
    """A job that reads a scratch input and writes two scratch outputs (one with column lineage, one without):
    a START and a COMPLETE event of the same run."""
    n = scratch_names(code)
    now = time.time() if now is None else now

    def stamp(t):
        return time.strftime("%Y-%m-%dT%H:%M:%S.000Z", time.gmtime(t))

    def dataset(name, fields, extra=None):
        facets = {"schema": {"fields": [{"name": f, "type": t} for f, t in fields]}}
        if extra:
            facets.update(extra)
        return {"namespace": n["ns"], "name": name, "facets": facets}

    inputs = [dataset(n["in_name"], [(n["in_cols"][0], "INTEGER"), (n["in_cols"][1], "DECIMAL(10,2)")])]
    lineage = {"columnLineage": {"fields": {
        n["out_cols"][0]: {"inputFields": [{"namespace": n["ns"], "name": n["in_name"], "field": n["in_cols"][0]}]},
        n["out_cols"][1]: {"inputFields": [{"namespace": n["ns"], "name": n["in_name"], "field": n["in_cols"][1]}]},
    }}}
    outputs = [dataset(n["out_name"], [(n["out_cols"][0], "VARCHAR(40)"), (n["out_cols"][1], "DECIMAL(12,2)")], lineage),
               dataset(n["aud_name"], [(n["aud_cols"][0], "VARCHAR(200)")])]
    events = []
    for kind, t in (("START", now - 120), ("COMPLETE", now - 60)):
        events.append({
            "eventType": kind, "eventTime": stamp(t),
            "producer": "https://example.invalid/ebx-data-catalog/itest",
            "run": {"runId": n["run"]},
            "job": {"namespace": n["ns"], "name": n["job"]},
            "inputs": inputs, "outputs": outputs,
        })
    return events


def source_row(code):
    n = scratch_names(code)
    return {"id": code, "label": code + " (integration test, deleted at the end)", "platform": "OTHER",
            "lineageNamespace": n["ns"], "active": True,
            "description": "Created by tools/itest.sh; it removes this row and everything imported under it."}


# ------------------------------------------------------------------ forged approval tokens

def b64url(raw):
    return base64.urlsafe_b64encode(raw).decode("ascii").rstrip("=")


def forged_tokens(now=None):
    """Tokens a stranger could write without the link secret. Each has a plausible payload (request number and expiry)
    and a signature that nobody signed; the module must refuse every one without saying why."""
    now = int(time.time() if now is None else now)
    rnd = lambda: b64url(os.urandom(32))
    return [
        ("well formed, unknown request, random signature", b64url(("999999999999:%d" % (now + 3600)).encode()) + "." + rnd()),
        ("well formed, expiry in the past, random signature", b64url(("999999999999:%d" % (now - 86400)).encode()) + "." + rnd()),
        ("empty signature", b64url(("999999999999:%d" % (now + 3600)).encode()) + "."),
        ("not a token", "itest-not-a-token"),
        ("oversize", b64url(("999999999999:%d" % (now + 3600)).encode()) + "." + "A" * 500),
    ]


# ------------------------------------------------------------------ MCP

def mcp_call(client, name, arguments, rid=10):
    """-> (http status, data dict or None, is_error). data is the tool's structured answer."""
    r = client.post(CATALOG + "/mcp", {"jsonrpc": "2.0", "id": rid, "method": "tools/call", "params": {"name": name, "arguments": arguments}})
    body = r.json()
    if r.status != 200 or not isinstance(body, dict):
        return r.status, None, True
    result = body.get("result")
    if not isinstance(result, dict):
        return r.status, None, True
    data = result.get("structuredContent")
    if data is None:
        try:
            data = json.loads(result["content"][0]["text"])
        except (KeyError, IndexError, TypeError, ValueError):
            data = None
    return r.status, data, bool(result.get("isError")) or (isinstance(data, dict) and "error" in data)


def mcp_tools(client):
    r = client.post(CATALOG + "/mcp", {"jsonrpc": "2.0", "id": 1, "method": "tools/list"})
    body = r.json()
    try:
        return r.status, [t["name"] for t in body["result"]["tools"]]
    except (KeyError, TypeError):
        return r.status, None


EBX_DENIED = re.compile(r"access to (the )?(dataspace|dataset).{0,200}not allowed|not allowed.{0,80}(dataspace|dataset)", re.I | re.S)


def ebx_denies(text):
    """EBX's own permission refusal ('Access to dataspace ... is not allowed'), as opposed to a refusal by the module."""
    return bool(EBX_DENIED.search(text or ""))
