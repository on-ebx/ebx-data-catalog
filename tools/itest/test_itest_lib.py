# -*- coding: utf-8 -*-
"""Offline tests of the pure parts of the integration suite (audit D-17): names, keys, events, filters, row reading, the
guard that decides what the clean-up may delete, forged tokens, the target policy and the HTTP client against a throw-away
server on 127.0.0.1 (ephemeral port). Nothing here talks to an EBX instance. Run: python3 tools/itest/test_itest_lib.py"""
import base64
import os
import re
import sys
import threading
import unittest
import urllib.parse
from http.server import BaseHTTPRequestHandler, HTTPServer

HERE = os.path.dirname(os.path.abspath(__file__))
sys.path.insert(0, HERE)
import itest_lib as L  # noqa: E402
import run as R  # noqa: E402

REPO = os.path.abspath(os.path.join(HERE, "..", ".."))
CODE = "ITEST_20261007101530"


class Names(unittest.TestCase):
    def test_xpath_literal_doubles_quotes(self):
        self.assertEqual(L.xp("a'b"), "'a''b'")
        self.assertEqual(L.xp("caf\u00e9 d'\u00e9t\u00e9"), "'caf\u00e9 d''\u00e9t\u00e9'")

    def test_keys_follow_the_server_formulas(self):
        with open(os.path.join(REPO, "ebx-data-catalog/src/main/java/com/on/ebx/catalog/core/CatalogKeys.java"), encoding="utf-8") as f:
            keys = f.read()
        for formula in ('pSource.trim() + ":" + pQualifiedName', 'pAssetKey + "." + pName', 'from + ">" + to'):
            self.assertIn(formula, keys, "CatalogKeys changed: update itest_lib.asset_key/column_key/edge_key")
        k = L.expected_keys(CODE)
        self.assertEqual(len(k["assets"]), 3)
        self.assertEqual(len(k["columns"]), 5)
        self.assertEqual(len(k["edges"]), 3)
        self.assertIn(CODE + ":itest_20261007101530.Caf\u00e9 d'\u00e9t\u00e9", k["assets"])
        self.assertIn(k["a_out"] + ".o'brien caf\u00e9", k["columns"])
        self.assertIn(k["a_in"] + ">" + k["a_aud"], k["edges"])
        self.assertTrue(all(len(x) <= 560 for x in k["assets"]) and all(len(x) <= 820 for x in k["columns"]) and all(len(x) <= 1700 for x in k["edges"]))

    def test_scratch_names_are_all_marked(self):
        n = L.scratch_names(CODE)
        for key in ("in_name", "out_name", "aud_name", "job"):
            self.assertIn(n["ts"], n[key])
        self.assertTrue(n["run"].startswith(CODE))
        self.assertEqual(L.source_row(CODE)["lineageNamespace"], n["ns"])
        self.assertEqual(L.source_row(CODE)["id"], CODE)

    def test_new_code_is_unique_per_second_and_prefixed(self):
        self.assertRegex(L.new_code(0), r"^ITEST_19700101000000$")


class Events(unittest.TestCase):
    def test_events_describe_one_run_of_one_job(self):
        ev = L.build_events(CODE, now=1800000000)
        self.assertEqual([e["eventType"] for e in ev], ["START", "COMPLETE"])
        self.assertEqual(len(set(e["run"]["runId"] for e in ev)), 1)
        self.assertLess(ev[0]["eventTime"], ev[1]["eventTime"])
        self.assertRegex(ev[0]["eventTime"], r"^\d{4}-\d\d-\d\dT\d\d:\d\d:\d\d\.000Z$")
        n = L.scratch_names(CODE)
        for e in ev:
            self.assertEqual(e["job"], {"namespace": n["ns"], "name": n["job"]})
            self.assertTrue(all(d["namespace"] == n["ns"] for d in e["inputs"] + e["outputs"]))

    def test_column_lineage_points_at_declared_input_fields(self):
        ev = L.build_events(CODE)[0]
        in_fields = set(f["name"] for f in ev["inputs"][0]["facets"]["schema"]["fields"])
        out = ev["outputs"][0]
        lineage = out["facets"]["columnLineage"]["fields"]
        out_fields = set(f["name"] for f in out["facets"]["schema"]["fields"])
        self.assertEqual(set(lineage), out_fields)
        for spec in lineage.values():
            for f in spec["inputFields"]:
                self.assertIn(f["field"], in_fields)
        self.assertNotIn("columnLineage", ev["outputs"][1]["facets"])  # the table-level edge

    def test_events_survive_json_with_accents(self):
        import json
        text = json.dumps(L.build_events(CODE), ensure_ascii=False)
        self.assertIn("Caf\u00e9 d'\u00e9t\u00e9", text)


class Rows(unittest.TestCase):
    def test_fv_reads_every_shape(self):
        self.assertEqual(L.fv({"a": {"content": 1}}, "a"), 1)
        self.assertEqual(L.fv({"a": 1}, "a"), 1)
        self.assertEqual(L.fv({"content": {"a": {"content": 1}}}, "a"), 1)
        self.assertIsNone(L.fv({"b": 1}, "a"))
        self.assertIsNone(L.fv(None, "a"))

    def test_details_link_keeps_the_path_never_the_host(self):
        row = {"details": "http://elsewhere.example:9/ebx-dataservices/rest/data/v1/BX/Y/root/Asset/k%3A1?x=1"}
        self.assertEqual(L.row_url_path(row), "/ebx-dataservices/rest/data/v1/BX/Y/root/Asset/k%3A1?x=1")
        self.assertIsNone(L.row_url_path({}))

    def test_guard_only_lets_a_scratch_row_through(self):
        pfx = CODE + ":"
        self.assertTrue(L.guard_ok({"assetKey": {"content": pfx + "t"}}, "assetKey", pfx))
        self.assertFalse(L.guard_ok({"assetKey": {"content": "PROD:t"}}, "assetKey", pfx))
        self.assertFalse(L.guard_ok({"assetKey": {"content": "XITEST_20261007101530:t"}}, "assetKey", pfx))
        # no content: the decoded link must name the scratch code
        self.assertTrue(L.guard_ok({"details": "http://h/root/Asset/" + urllib.parse.quote(pfx + "t", safe="")}, "assetKey", pfx))
        self.assertFalse(L.guard_ok({"details": "http://h/root/Asset/PROD%3At"}, "assetKey", pfx))
        self.assertFalse(L.guard_ok({"details": "http://h/root/Job/12"}, "namespace", "itest://1", equals=True))
        self.assertFalse(L.guard_ok({}, "id", CODE, equals=True))
        self.assertTrue(L.guard_ok({"namespace": {"content": "itest://1"}}, "namespace", "itest://1", equals=True))
        self.assertFalse(L.guard_ok({"namespace": {"content": "itest://12"}}, "namespace", "itest://1", equals=True))

    def test_sweeps_delete_children_before_parents_and_every_filter_carries_the_code(self):
        ctx = R.Ctx("http://127.0.0.1:1", "a:b", None, False)
        order = [s[0] for s in R.sweeps(ctx)]
        for before, after in (("LineageEdge", "Column"), ("Column", "Asset"), ("Asset", "Source"), ("Run", "Job"), ("LineageEdge", "Run")):
            self.assertLess(order.index(before), order.index(after))
        for table, key, filt, gfield, gprefix, gequals, required in R.sweeps(ctx):
            self.assertIn(ctx.names["ts"], filt, table)
            self.assertTrue(gprefix.startswith(ctx.code) or gprefix == ctx.names["ns"], table)
        self.assertEqual(sorted(set(["Source", "Asset", "Column", "LineageEdge", "Job", "Run"])), sorted(s[0] for s in R.sweeps(ctx) if s[6]))


class Tokens(unittest.TestCase):
    def test_forged_tokens_are_plausible_but_unsigned(self):
        toks = L.forged_tokens(now=1800000000)
        self.assertGreaterEqual(len(toks), 5)
        plausible = 0
        for label, t in toks:
            if "." in t and re.match(r"^[A-Za-z0-9_-]+$", t.split(".")[0]):
                payload = base64.urlsafe_b64decode(t.split(".")[0] + "==").decode()
                if re.match(r"^\d{1,18}:\d+$", payload):
                    plausible += 1
        self.assertGreaterEqual(plausible, 3)
        self.assertTrue(any(len(t) > 400 for _, t in toks))  # past the module's length bound
        past = base64.urlsafe_b64decode(toks[1][1].split(".")[0] + "==").decode()
        self.assertLess(int(past.split(":")[1]), 1800000000)  # the second one is the already expired one


class Policy(unittest.TestCase):
    def test_target(self):
        self.assertEqual(L.check_target("http://localhost:8080")[:3], ("http", "localhost", 8080))
        self.assertEqual(L.check_target("https://staging.example.com")[2], 443)
        self.assertEqual(L.check_target("https://h.example/")[3], "")
        for bad in ("http://staging.example.com", "ftp://x", "http://u:p@localhost", "http://localhost?x=1", "localhost:8080"):
            with self.assertRaises(ValueError, msg=bad):
                L.check_target(bad)
        L.check_target("http://staging.example.com", allow_clear_http=True)

    def test_credentials_shape(self):
        with self.assertRaises(ValueError):
            L.Client("http://localhost", "nopassword")
        L.Client("http://localhost", "u:p:with:colons")

    def test_ebx_denial_is_recognised(self):
        self.assertTrue(L.ebx_denies("Access to dataspace 'DataCatalog' is not allowed."))
        self.assertTrue(L.ebx_denies('{"error":"Access to dataset \'DataCatalog\' is not allowed for user x"}'))
        self.assertFalse(L.ebx_denies("Forbidden to [UPDATE] the record"))
        self.assertFalse(L.ebx_denies(""))


class Http(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        seen = cls.seen = []

        class H(BaseHTTPRequestHandler):
            def log_message(self, *a):
                pass

            def handle_one(self):
                n = int(self.headers.get("Content-Length") or 0)
                seen.append((self.command, self.path, self.headers.get("Authorization"), self.headers.get("X-Requested-With"), self.headers.get("Content-Type"), self.rfile.read(n)))
                if self.path.startswith("/redirect"):
                    self.send_response(302)
                    self.send_header("Location", "http://127.0.0.1:1/stolen")
                    self.send_header("Content-Length", "0")
                    self.end_headers()
                    return
                body = '{"ok":true,"t":"caf\u00e9"}'.encode("utf-8")
                self.send_response(200)
                self.send_header("Content-Type", "application/json")
                self.send_header("Content-Length", str(len(body)))
                self.end_headers()
                self.wfile.write(body)

            do_GET = do_POST = do_PUT = do_DELETE = handle_one

        cls.server = HTTPServer(("127.0.0.1", 0), H)
        cls.base = "http://127.0.0.1:%d" % cls.server.server_address[1]
        threading.Thread(target=cls.server.serve_forever, daemon=True).start()

    @classmethod
    def tearDownClass(cls):
        cls.server.shutdown()
        cls.server.server_close()

    def test_request_carries_basic_auth_utf8_body_and_no_redirect_is_followed(self):
        c = L.Client(self.base, "adm:p\u00e4ss")
        r = c.post("/x", {"k": "caf\u00e9 d'\u00e9t\u00e9"})
        self.assertEqual(r.status, 200)
        self.assertEqual(r.json(), {"ok": True, "t": "caf\u00e9"})
        method, path, auth, xrw, ctype, body = self.seen[-1]
        self.assertEqual(base64.b64decode(auth.split()[1]).decode("utf-8"), "adm:p\u00e4ss")
        self.assertEqual(xrw, "XMLHttpRequest")
        self.assertIn("UTF-8", ctype)
        self.assertEqual(body.decode("utf-8"), '{"k": "caf\u00e9 d\'\u00e9t\u00e9"}')
        r = c.get("/redirect")
        self.assertEqual(r.status, 302)  # returned as is: the credentials never follow a Location
        self.assertEqual(len([s for s in self.seen if "stolen" in s[1]]), 0)

    def test_anonymous_client_sends_no_authorization(self):
        L.Client(self.base).get("/y")
        self.assertIsNone(self.seen[-1][2])

    def test_transport_error_is_a_status_zero_not_an_exception(self):
        r = L.Client("http://127.0.0.1:1", "a:b", timeout=2).get("/z")
        self.assertEqual(r.status, 0)

    def test_data_services_rows_url_and_wrapping(self):
        ds = L.Ds(L.Client(self.base, "a:b"), "DataCatalog", "DataCatalog")
        ds.rows("Asset", "starts-with(./assetKey,'ITEST_1:')")
        path = self.seen[-1][1]
        self.assertTrue(path.startswith("/ebx-dataservices/rest/data/v1/BDataCatalog/DataCatalog/root/Asset?pageSize=1000&filter="))
        self.assertEqual(urllib.parse.parse_qs(urllib.parse.urlsplit(path).query)["filter"], ["starts-with(./assetKey,'ITEST_1:')"])
        ds.insert("Source", {"id": "X", "active": True})
        self.assertEqual(self.seen[-1][5].decode(), '{"rows": [{"content": {"id": {"content": "X"}, "active": {"content": true}}}]}')
        ds.update("/p", {"label": "L"})
        self.assertEqual(self.seen[-1][0], "PUT")
        self.assertEqual(self.seen[-1][5].decode(), '{"content": {"label": {"content": "L"}}}')
        ds.delete_row("Asset", {"details": "http://elsewhere:1/ebx-dataservices/rest/data/v1/BX/Y/root/Asset/k%3Aa"}, "assetKey")
        self.assertEqual(self.seen[-1][:2], ("DELETE", "/ebx-dataservices/rest/data/v1/BX/Y/root/Asset/k%3Aa"))
        ds.delete_row("Asset", {"assetKey": {"content": "S:caf\u00e9 d'x"}}, "assetKey")  # no link: the key, encoded
        self.assertEqual(self.seen[-1][1], "/ebx-dataservices/rest/data/v1/BDataCatalog/DataCatalog/root/Asset/S%3Acaf%C3%A9%20d%27x")


if __name__ == "__main__":
    unittest.main(verbosity=1)
