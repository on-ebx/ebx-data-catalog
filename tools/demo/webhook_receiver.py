#!/usr/bin/env python3
"""Stand-in for a Slack / Teams incoming webhook: prints every POST body and answers 200 "ok".
Point the ChatWebhook connector's baseUrl at http://127.0.0.1:8766/ to see the catalog alerts here.
Usage: ./webhook_receiver.py [port]   (log also appended to webhook_receiver.log next to this file)"""
import json, os, sys, datetime
from http.server import BaseHTTPRequestHandler, HTTPServer

LOG = os.path.join(os.path.dirname(os.path.abspath(__file__)), "webhook_receiver.log")


class H(BaseHTTPRequestHandler):
    def do_POST(self):
        n = int(self.headers.get("Content-Length") or 0)
        body = self.rfile.read(n).decode("utf-8", "replace")
        try:
            pretty = json.dumps(json.loads(body), ensure_ascii=False, indent=2)
        except Exception:
            pretty = body
        line = "%s POST %s\n%s\n" % (datetime.datetime.now().isoformat(timespec="seconds"), self.path, pretty)
        print(line, flush=True)
        with open(LOG, "a", encoding="utf-8") as f:
            f.write(line + "\n")
        self.send_response(200)
        self.send_header("Content-Type", "text/plain")
        self.end_headers()
        self.wfile.write(b"ok")

    def do_GET(self):
        self.send_response(200)
        self.end_headers()
        self.wfile.write(b"webhook receiver up\n")

    def log_message(self, *a):
        pass


port = int(sys.argv[1]) if len(sys.argv) > 1 else 8766
print("listening on http://127.0.0.1:%d/ (log: %s)" % (port, LOG), flush=True)
HTTPServer(("127.0.0.1", port), H).serve_forever()
