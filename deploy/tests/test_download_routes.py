"""Exercise the DSM source checker over loopback HTTP, including actual range responses."""

import hashlib
from http.server import BaseHTTPRequestHandler, HTTPServer
import json
from pathlib import Path
import runpy
from threading import Thread
import unittest

verify = runpy.run_path(str(Path(__file__).resolve().parents[1] / "tools/verify-dsm-source.py"))["verify"]
SPK = b"route check payload" * 300
SHA256 = hashlib.sha256(SPK).hexdigest()
ETAG = f'"{SHA256}"'
ENTRY = "/downloads/01234567-89ab-cdef-0123-456789abcdef"


class Endpoint(BaseHTTPRequestHandler):
    def log_message(self, *args):
        pass

    def respond(self, body, status=200, headers=None):
        self.send_response(status)
        self.send_header("Content-Length", str(len(body)))
        for name, value in (headers or {}).items():
            self.send_header(name, value)
        self.end_headers()
        if self.command != "HEAD":
            self.wfile.write(body)

    def do_GET(self):
        base = self.server.base
        path = self.path.partition("?")[0]
        if path == "/repository":
            body = self.path if self.command == "GET" else self.rfile.read(int(self.headers["Content-Length"])).decode()
            self.server.requests.append(body)
            package = {"package": "demo", "version": "1.0", "size": len(SPK),
                       "md5": hashlib.md5(SPK, usedforsecurity=False).hexdigest(),
                       "link": base + ENTRY + ".spk",
                       "thumbnail": [self.server.icon_base + ENTRY + "/icon.png"]}
            self.respond(json.dumps({"packages": [package]}).encode())
        elif path == "/lan" + ENTRY + "/icon.png":
            self.respond(b"\x89PNG\r\n\x1a\n")
        elif path == "/lan" + ENTRY + ".spk":
            if self.server.redirect:
                self.respond(b"", 302, {"Location": base + "/other"})
            elif self.headers.get("Range") == "bytes=0-127" and self.headers.get("If-Range") == ETAG:
                self.respond(SPK[:128], 206, {"ETag": ETAG, "Content-Range": f"bytes 0-127/{len(SPK)}"})
            else:
                self.respond(SPK, headers={"ETag": ETAG})
        else:
            self.send_error(404)

    do_POST = do_GET
    do_HEAD = do_GET


class RouteProbeTest(unittest.TestCase):
    def setUp(self):
        self.server = HTTPServer(("127.0.0.1", 0), Endpoint)
        self.addCleanup(self.server.server_close)
        self.origin = "http://127.0.0.1:" + str(self.server.server_port)
        self.server.base = self.origin + "/lan"
        self.server.icon_base = self.server.base
        self.server.requests = []
        self.server.redirect = False
        thread = Thread(target=self.server.serve_forever, args=(0.05,), daemon=True)
        thread.start()
        self.addCleanup(thread.join)
        self.addCleanup(self.server.shutdown)

    def check(self, expected=SHA256, base=None):
        return verify(self.origin + "/repository", "demo", "1.0", "2", "69057", expected,
                      expected_base=base or self.server.base)

    def test_live_download_icon_range_and_sha256(self):
        self.assertEqual(self.server.base + ENTRY + ".spk", self.check()["link"])
        with self.assertRaisesRegex(ValueError, "SHA-256 differs"):
            self.check("a" * 64)

    def test_custom_dsm_target(self):
        verify(self.origin + "/repository", "demo", "1.0", "3", "81100", SHA256,
               expected_base=self.server.base, unique="synology_rtd1619b_223", arch="rtd1619b")
        self.assertEqual(2, len(self.server.requests))
        for request in self.server.requests:
            self.assertIn("arch=rtd1619b", request)
            self.assertIn("unique=synology_rtd1619b_223", request)

    def test_rejects_wrong_entry_and_mixed_icon_origin(self):
        with self.assertRaisesRegex(ValueError, "expected local download base"):
            self.check(base=self.origin + "/public")
        self.server.icon_base = self.origin + "/public"
        with self.assertRaisesRegex(ValueError, "Icon and SPK"):
            self.check()

    def test_rejects_download_redirect(self):
        self.server.redirect = True
        with self.assertRaisesRegex(ValueError, "Unexpected redirect"):
            self.check()


if __name__ == "__main__":
    unittest.main()
