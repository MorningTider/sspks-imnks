"""Temporary isolated platform rehearsal, operational controls and failure exchange tests."""
import contextlib
import http.client
import http.server
import io
import json
import os
from pathlib import Path
import socket
import sys
import tarfile
import threading
import unittest
from unittest.mock import patch

sys.path.insert(0, str(Path(__file__).resolve().parents[1] / "tools"))
import sspks_recovery as recovery

if __package__:
    from . import test_sspks_backup as fixtures
else:
    import test_sspks_backup as fixtures

backup = recovery.backup
SPRING = os.environ.get("SSPKS_BACKUP_TEST_SPRING")


class Health(http.server.BaseHTTPRequestHandler):
    def log_message(self, *args):
        pass

    def do_GET(self):
        self.send_response(200 if self.path == "/api/health" else 404)
        self.end_headers()
        self.wfile.write(b'{"code":"0","data":{"status":"UP"}}')


class RecoveryTest(unittest.TestCase):
    def setUp(self):
        fixture = fixtures.BackupTest()
        fixture.setUp()
        self.addCleanup(fixture.doCleanups)
        self.fixture = fixture
        self.base = fixture.data.parent.resolve()
        self.live = self.base / "data"
        self.live.mkdir(mode=0o700)
        (self.live / "platform.db").write_bytes(b"old")
        (self.live / "original").touch()
        self.control = self.base / "operator"
        self.control.write_text("""#!/bin/sh
set -eu
test -z "${SSPKS_DRILL_PASSWORD:-}"
printf '%s\\n' "$1" >> actions
if [ "$1" = verify ] && [ -e fail ] && [ ! -e data/original ]; then exit 2; fi
if [ "$1" = stopped ] && [ -e busy ]; then exit 3; fi
""")
        self.control.chmod(0o700)
        self.config = self.base / "operations.json"
        self.mvc = self.base / "drill.jar"
        self.context = contextlib.ExitStack()
        self.addCleanup(self.context.close)
        self.context.enter_context(patch.dict(os.environ, fixture.env, clear=True))
        if self._testMethodName == "test_real_mvc":
            fixture.command("pack-mvc", "--classes", fixtures.JAR.parent / "test-classes", "--spring-test",
                            SPRING, "--output", self.mvc)
            info = b'package="synthetic"\nversion="1.0"\narch="noarch"\nos_min_ver="7.2-64570"\n'
            with tarfile.open(fixture.spk, "w") as archive:
                for name, value in (("INFO", info), ("package.tgz", b"\0" * 1024)):
                    entry = tarfile.TarInfo(name)
                    entry.size = len(value)
                    archive.addfile(entry, io.BytesIO(value))
            fixture.db.execute("UPDATE spk_artifacts SET sha256=?,size_bytes=? WHERE id='synthetic'",
                               (backup.sha(fixture.spk), fixture.spk.stat().st_size))
            fixture.db.commit()
        else:
            self.mvc.write_bytes(b"fixture")
            self.context.enter_context(patch.object(backup, "validate_secrets", return_value=0))
            self.context.enter_context(patch.object(backup, "verify_mvc",
                                                   return_value={"adminSessionVerified": True, "dsmDownloads": 1}))
        self.mvc.chmod(0o600)
        report = fixture.create()
        self.name = report["name"]
        with socket.socket() as probe:
            probe.bind(("127.0.0.1", 0))
            self.port = probe.getsockname()[1]
        self.plan = dict(root=str(fixture.archive), live=str(self.live), jar=str(fixtures.JAR.resolve()),
                         mvc=str(self.mvc), mvcSha256=backup.sha(self.mvc), admin="tester",
                         device="synology_armv8_example", firmware="7.2-64570",
                         backups={self.name: report["manifestSha256"]}, allowSwitch=True, control=str(self.control),
                         controlSha256=backup.sha(self.control), platformPort=self.port)
        backup.write_json(self.config, self.plan)
        self.config.chmod(0o600)
        self.app = recovery.Recovery(self.config)
        control = self.app.control_action
        self.health = None
        self.addCleanup(self.stop_http)

        def local_control(verb):
            control(verb)
            if verb == "start":
                self.health = http.server.HTTPServer(("127.0.0.1", self.port), Health)
                threading.Thread(target=self.health.serve_forever, args=(0.02,), daemon=True).start()
            elif verb == "stop":
                self.stop_http()
        self.app.control_action = local_control

    def stop_http(self):
        if self.health:
            self.health.shutdown()
            self.health.server_close()
            self.health = None

    def submit(self, action, confirm=""):
        self.app.submit(dict(action=action, name=self.name, confirm=confirm), background=False)
        return self.app.status()

    def drill(self):
        preview = self.submit("preview")
        self.assertEqual(preview["stage"], "PREVIEWED", preview)
        status = self.submit("drill")
        self.assertEqual(status["stage"], "DRILLED", status)
        self.assertEqual((self.live / "platform.db").read_bytes(), b"old")
        return status["confirm"]

    def test_confirmation_and_success(self):
        with self.assertRaises(backup.InvalidBackup):
            self.submit("drill")
        challenge = self.drill()
        with self.assertRaises(backup.InvalidBackup):
            self.submit("switch", "wrong")
        self.assertFalse((self.base / "actions").exists())
        status = self.submit("switch", challenge)
        self.assertEqual(status["stage"], "SWITCHED", status)
        self.assertEqual((self.app.candidate / "platform.db").read_bytes(), b"old")
        self.assertEqual((self.live / "artifacts" / "synthetic.spk").read_bytes(), self.fixture.body)
        self.assertFalse(self.app.active.exists())
        with self.assertRaises(backup.InvalidBackup):
            self.submit("switch", challenge)

    @unittest.skipUnless(os.environ.get("SSPKS_BACKUP_TEST_SPRING"), "Requires matching JAR and Spring Test")
    def test_real_mvc(self):
        challenge = self.drill()
        status = self.submit("switch", challenge)
        self.assertEqual(status["stage"], "SWITCHED", status)
        self.assertEqual(status["report"]["mvc"]["dsmDownloads"], 1)

    def test_damaged_candidate_and_control_never_stop_live(self):
        challenge = self.drill()
        (self.app.candidate / "platform.db").write_bytes(b"other")
        self.assertEqual(self.submit("switch", challenge)["stage"], "FAILED")
        challenge = self.drill()
        self.control.write_text("#!/bin/sh\nexit 0\n")
        self.assertEqual(self.submit("switch", challenge)["stage"], "FAILED")
        self.assertFalse((self.base / "actions").exists())
        self.assertTrue((self.live / "original").exists())

    def test_expiry_and_drill_only(self):
        challenge = self.drill()
        self.app.deadline = 0
        with self.assertRaises(backup.InvalidBackup):
            self.submit("switch", challenge)
        self.plan.pop("allowSwitch")
        for key in recovery.SWITCH_KEYS:
            self.plan.pop(key)
        self.config.write_text(json.dumps(self.plan))
        self.app = recovery.Recovery(self.config)
        self.assertIsNone(self.drill())
        with self.assertRaises(backup.InvalidBackup):
            self.submit("switch")

    def test_refuse_stop_preserves_durable_review(self):
        challenge = self.drill()
        (self.base / "busy").touch()
        self.assertEqual(self.submit("switch", challenge)["stage"], "REVIEW")
        self.assertTrue((self.live / "original").exists())
        self.assertTrue(self.app.active.is_file())
        with self.assertRaises(backup.InvalidBackup):
            recovery.Recovery(self.config)

    def test_failed_health_reverts_and_retains_failure(self):
        challenge = self.drill()
        (self.base / "fail").touch()
        status = self.submit("switch", challenge)
        self.assertEqual(status["stage"], "REVERTED", status)
        self.assertTrue((self.live / "original").exists())
        self.assertTrue((self.app.candidate / "artifacts" / "synthetic.spk").exists())
        self.assertEqual((self.base / "actions").read_text().splitlines(), ["stop", "stopped", "start", "verify"] * 2)

    def test_http_is_loopback_authenticated_and_rejects_extra_input(self):
        with recovery.Console(self.app) as server:
            threading.Thread(target=server.serve_forever, args=(0.02,), daemon=True).start()
            try:
                host = server.authority
                def call(path="/status", body="{}", **updates):
                    conn = http.client.HTTPConnection(host, timeout=3)
                    try:
                        headers = {"Content-Type":"application/json", "Origin":"http://" + host,
                                   "X-Recovery-Token":server.token}
                        conn.request("POST", path, body, dict(headers, **updates))
                        result = conn.getresponse()
                        text = result.read().decode()
                        self.assertNotIn(server.token, text)
                        self.assertNotIn(str(self.base), text)
                        return result.status
                    finally:
                        conn.close()
                self.assertEqual(call(), 200)
                self.assertEqual(call(Host="foreign.invalid"), 403)
                self.assertEqual(call(Origin="https://foreign.invalid"), 403)
                self.assertEqual(call(**{"X-Recovery-Token":"wrong"}), 403)
                body = dict(action="preview", name=self.name, confirm="")
                for extra in ({"control":"bad"}, {"command":"bad"}, {"name":"../other"}, {"password":"bad"}):
                    self.assertEqual(call("/operation", json.dumps(dict(body, **extra))), 400)
                self.assertEqual(call("/operation", json.dumps(body)), 200)
            finally:
                server.shutdown()
            for _ in range(200):
                if not self.app.status()["busy"]:
                    break
                threading.Event().wait(0.02)
            self.assertEqual(self.app.status()["stage"], "PREVIEWED")


if __name__ == "__main__":
    unittest.main()
