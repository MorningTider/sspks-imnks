"""Exercise an unfamiliar HTTP+SQLite app with real old and new payloads and upgrade hooks."""
from contextlib import ExitStack
import json
import os
from pathlib import Path
import socket
import sqlite3
import sys
import tempfile
import unittest
from unittest.mock import patch

from sspks.acceptance import sspks_accept_runtime as runtime
from sspks.acceptance import sspks_accept_sandbox as sandbox


APP = '''
from http.server import BaseHTTPRequestHandler, HTTPServer
import json, os, sqlite3
from pathlib import Path

data = Path(os.environ["SYNOPKG_PKGVAR"])
version = (Path(__file__).parent / "version").read_text()
assert (data / "config" / "app.ini").read_text() == "enabled"
if version == "2-1":
    assert (data / "upgraded").read_text() == "1-1"
else:
    assert not (data / "upgraded").exists()
db = sqlite3.connect(data / "catalog.db")
db.execute("CREATE TABLE IF NOT EXISTS items(name text, token text)")
db.commit()

class App(BaseHTTPRequestHandler):
    def reply(self, status, data):
        self.send_response(status)
        self.send_header("Set-Cookie", "session=test; Path=/; HttpOnly")
        self.end_headers()
        self.wfile.write(json.dumps(data).encode())

    def do_POST(self):
        body = json.loads(self.rfile.read(int(self.headers["Content-Length"])))
        token = body["password"]
        row = db.execute("INSERT INTO items VALUES (?,?)", (body["name"], token)).lastrowid
        db.commit()
        self.reply(201, {"id":row, "token":token})

    def do_GET(self):
        if self.path == "/readiness" and version == "2-1":
            self.send_response(302)
            self.send_header("Location", "/login?token=not-for-report")
            self.end_headers()
            return
        if self.path == "/readiness":
            self.reply(204, {})
            return
        if self.path == "/health":
            self.reply(200, {"status":"ok"})
            return
        if self.path == "/unavailable":
            self.reply(503, {})
            return
        num = self.path.split("/")[-1]
        entry = db.execute("SELECT name,token FROM items WHERE rowid = ?",(num,)).fetchone()
        if not entry or self.headers.get("Authorization") != "Bearer " + entry[1]:
            self.reply(401, {})
            return
        self.reply(200, {"items":[{"name":entry[0]}], "version":version,
                         "session":self.headers.get("Cookie"), "count":db.execute("SELECT COUNT(*) FROM items").fetchone()[0]})

HTTPServer(("127.0.0.1", int(os.environ["PORT"])), App).serve_forever()
'''


def executable(path, content):
    path.write_text(content)
    path.chmod(0o700)


def new_port():
    with socket.socket() as listener:
        listener.bind(("127.0.0.1", 0))
        return listener.getsockname()[1]


class RuntimeTest(unittest.TestCase):
    def setUp(self):
        stack = ExitStack()
        self.addCleanup(stack.close)
        self.work = Path(stack.enter_context(tempfile.TemporaryDirectory())).resolve()
        self.previous, self.target = self.work / "old", self.work / "new"
        self.old_scripts = self.work / "old-scripts"
        self.scripts = self.work / "new-scripts"
        self.state = self.work / "state"
        for directory in (self.previous, self.target, self.old_scripts, self.scripts, self.state):
            directory.mkdir()
        stack.enter_context(patch.multiple(runtime, PREVIOUS=self.previous, TARGET=self.target))
        self.plan = {"packageId": "catalog", "version": "2-1", "previousVersion": "1-1",
                     "startupSeconds": 3, "entrypoint": ["service", "{{data}}"], "port": new_port(),
                     "healthPath": "/health", "dataPaths": ["uploads", "config/app.ini"],
                     "sqlitePaths": ["catalog.db"], "checks": [
                         dict(id="seed", phase="SEED", method="POST", path="/new", status=201,
                              body=dict(name="{{sample}}", password="{{password}}"),
                              capture={"row": "id", "credential": "token"}),
                         dict(id="read", phase="VERIFY", path="/items/{{row}}",
                              headers={"Authorization": "Bearer {{credential}}"},
                              expect={"items.0.name": "{{sample}}", "version": "2-1", "session": "session=test"}),
                         dict(id="second", phase="AFTER", method="POST", path="/new", status=201,
                              body=dict(name="next", password="{{password}}"), capture={"newRow": "id"}),
                         dict(id="check", phase="RESTART", path="/items/{{newRow}}",
                              headers={"Authorization": "Bearer {{credential}}"},
                              expect={"items.0.name": "next", "count": 2}),
                         dict(id="recover", phase="RESTORE", path="/items/{{row}}",
                              headers={"Authorization": "Bearer {{credential}}"},
                              expect={"items.0.name": "{{sample}}", "version": "1-1", "count": 1})]}
        for root, version in ((self.previous, "1-1"), (self.target, "2-1")):
            executable(root / "service", f"#!{sys.executable} -B\n" + APP)
            (root / "version").write_text(version)
        executable(self.old_scripts / "postinst", """#!/bin/sh
set -eu
mkdir "$SYNOPKG_PKGVAR/config"
printf enabled >"$SYNOPKG_PKGVAR/config/app.ini"
""")
        executable(self.scripts / "preupgrade", """#!/bin/sh
set -eu
test "$(cat "$SYNOPKG_PKGDEST/version")" = "$SYNOPKG_OLD_PKGVER"
printf '%s' "$SYNOPKG_OLD_PKGVER" >"$SYNOPKG_PKGVAR/staged"
""")
        executable(self.scripts / "postupgrade", """#!/bin/sh
set -eu
test "$(cat "$SYNOPKG_PKGDEST/version")" = "$SYNOPKG_PKGVER"
mv "$SYNOPKG_PKGVAR/staged" "$SYNOPKG_PKGVAR/upgraded"
""")

    def execute(self):
        return {item["id"]: item for item in runtime.run(self.plan, self.state)}

    def configure_candidate(self):
        self.plan.update(required=["uninstall"], packageId="fresh-app", entrypoint=["bin/serve"])
        (self.target / "bin").mkdir()
        (self.target / "bin/version").write_text("2-1")
        executable(self.target / "bin/serve", f"#!{sys.executable} -B\n" + APP.replace(
            'assert (data / "upgraded").read_text() == "1-1"', 'assert not (data / "upgraded").exists()'))
        executable(self.scripts / "preinst", """#!/bin/sh
set -eu
if [ "$SYNOPKG_PKG_STATUS" = UPGRADE ]; then
  test "$SYNOPKG_OLD_PKGVER" = "1-1"
  test ! -e "$SYNOPKG_PKGDEST"
  test -s "$SYNOPKG_PKGVAR/staged"
  touch "$SYNOPKG_PKGVAR/installing"
  exit 0
fi
test "$SYNOPKG_PKG_STATUS" = INSTALL
test "$SYNOPKG_PKGVER" = "2-1"
test -z "${SYNOPKG_OLD_PKGVER-}"
test ! -e "$SYNOPKG_PKGVAR/catalog.db"
test ! -e "$SYNOPKG_PKGVAR/upgraded"
touch "$SYNOPKG_PKGVAR/started"
""")
        executable(self.scripts / "postinst", """#!/bin/sh
set -eu
if [ "$SYNOPKG_PKG_STATUS" = UPGRADE ]; then
  test -f "$SYNOPKG_PKGVAR/installing"
  test -s "$SYNOPKG_PKGDEST/version"
  test -f "$SYNOPKG_PKGVAR/config/app.ini"
  exit 0
fi
test -f "$SYNOPKG_PKGVAR/started"
mkdir "$SYNOPKG_PKGVAR/config"
printf enabled >"$SYNOPKG_PKGVAR/config/app.ini"
""")
        executable(self.scripts / "preuninst", """#!/bin/sh
set -eu
test "$SYNOPKG_PKG_STATUS" = UNINSTALL
test -s "$SYNOPKG_PKGVAR/catalog.db"
touch "$SYNOPKG_PKGVAR/removing"
""")
        executable(self.scripts / "postuninst", """#!/bin/sh
set -eu
test -f "$SYNOPKG_PKGVAR/removing"
touch "$SYNOPKG_PKGVAR/removed"
""")

    def candidate(self):
        rows = runtime.run(self.plan, self.state, candidate=True)
        checked, retry = sandbox.decode(json.dumps(rows), self.plan, candidate=True)
        self.assertFalse(runtime.listening(self.plan["port"]))
        return {row["id"]: row for row in checked}, retry

    def test_uninstall_implies_clean_candidate_install_and_stop(self):
        self.configure_candidate()
        rows, retry = self.candidate()
        self.assertEqual({"install": "PASSED", "uninstall": "PASSED"},
                         {key: row["status"] for key, row in rows.items()})
        self.assertTrue((self.state / "data/removed").exists())
        self.assertIsNone(retry)
        with self.assertRaisesRegex(ValueError, "incomplete-report"):
            sandbox.decode(json.dumps([rows["uninstall"]]), self.plan, candidate=True)

    def test_install_only_never_runs_uninstall(self):
        self.configure_candidate()
        self.plan.update(required=["install"])
        rows, _ = self.candidate()
        self.assertEqual(["install"], list(rows))
        self.assertEqual("PASSED", rows["install"]["status"])
        self.assertFalse((self.state / "data/removing").exists())

    def test_missing_hook_is_uncovered_and_cannot_pass(self):
        self.configure_candidate()
        (self.scripts / "postuninst").unlink()
        rows, retry = self.candidate()
        self.assertEqual("PASSED", rows["install"]["status"])
        self.assertEqual("UNCOVERED", rows["uninstall"]["status"])
        self.assertIn("postuninst", rows["uninstall"]["detail"])
        self.assertIsNone(retry)

    def test_failed_install_skips_uninstall(self):
        self.configure_candidate()
        executable(self.scripts / "postinst", "#!/bin/sh\nexit 1\n")
        rows, retry = self.candidate()
        self.assertEqual("FAILED", rows["install"]["status"])
        self.assertEqual("SKIPPED", rows["uninstall"]["status"])
        self.assertIsNone(retry)

    def test_uninstall_protection_is_a_non_retryable_failure(self):
        self.configure_candidate()
        executable(self.scripts / "preuninst", "#!/bin/sh\necho private-content >&2\nexit 1\n")
        rows, retry = self.candidate()
        self.assertEqual("PASSED", rows["install"]["status"])
        self.assertEqual("FAILED", rows["uninstall"]["status"])
        self.assertFalse((self.state / "data/removed").exists())
        self.assertNotIn("private-content", json.dumps(rows))
        self.assertIsNone(retry)

    def test_upgrade_install_window_uses_candidate_scripts_and_preserves_state(self):
        executable(self.scripts / "preinst", """#!/bin/sh
set -eu
test "$SYNOPKG_PKG_STATUS" = UPGRADE
test ! -e "$SYNOPKG_PKGDEST"
test -s "$SYNOPKG_PKGVAR/staged"
touch "$SYNOPKG_PKGVAR/between"
""")
        executable(self.scripts / "postinst", """#!/bin/sh
set -eu
test "$SYNOPKG_PKG_STATUS" = UPGRADE
test -s "$SYNOPKG_PKGDEST/version"
test -e "$SYNOPKG_PKGVAR/between"
touch "$SYNOPKG_PKGVAR/installed"
""")
        rows = self.execute()
        self.assertEqual("PASSED", rows["upgrade"]["status"], rows)
        self.assertTrue((self.state / "upgraded/installed").is_file())

    def test_broken_upgrade_postinst_blocks_upgrade(self):
        executable(self.scripts / "postinst", "#!/bin/sh\nexit 1\n")
        self.assertEqual("FAILED", self.execute()["upgrade"]["status"])

    def test_service_migrates_samples_and_restores_old_database(self):
        rows = self.execute()
        self.assertEqual(len(rows), len(runtime.SUCCESS) + 5)
        self.assertEqual({"PASSED"}, {row["status"] for row in rows.values()}, rows)
        self.assertFalse(runtime.listening(self.plan["port"]))
        self.assertNotIn("session=test", json.dumps(rows))
        self.assertNotIn("Bearer", json.dumps(rows))

    def test_real_service_control_script_is_used_when_entrypoint_absent(self):
        self.plan.pop("entrypoint")
        for scripts in (self.old_scripts, self.scripts):
            executable(scripts / "start-stop-status", """#!/bin/sh
set -eu
pidfile="$SYNOPKG_PKGVAR/app.pid"
case "$1" in
  start) "$SYNOPKG_PKGDEST/service" >/dev/null 2>&1 & echo "$!" >"$pidfile" ;;
  stop) kill "$(cat "$pidfile")"; rm "$pidfile" ;;
  status) kill -0 "$(cat "$pidfile")" ;;
esac
""")
        rows = self.execute()
        self.assertEqual({"PASSED"}, {row["status"] for row in rows.values()}, rows)
        self.assertFalse(runtime.listening(self.plan["port"]))

    def test_missing_modules_are_uncovered(self):
        for key in ("checks", "dataPaths", "sqlitePaths", "healthPath"):
            self.plan.pop(key)
        rows = self.execute()
        for key in ("http", "sqlite", "api", "files"):
            self.assertEqual(rows[key]["status"], "UNCOVERED")
        self.assertEqual(rows["process"]["status"], "PASSED", rows)

    def test_synthetic_directory_marker_is_not_a_backup_of_application_data(self):
        self.plan = {"packageId": "simple-daemon", "version": "3-2", "previousVersion": "3-1",
                     "entrypoint": ["daemon"], "dataPaths": ["userdata/uploads"]}
        for root in (self.previous, self.target):
            executable(root / "daemon", "#!/bin/sh\nexec sleep 30\n")
        for hook in (self.old_scripts / "postinst", self.scripts / "preupgrade", self.scripts / "postupgrade"):
            executable(hook, "#!/bin/sh\nexit 0\n")
        rows = self.execute()
        self.assertEqual("PASSED", rows["files"]["status"])
        self.assertEqual("UNCOVERED", rows["backup"]["status"])
        self.assertEqual("PASSED", rows["restart"]["status"])

    def test_snapshot_losing_its_data_blocks_further_steps(self):
        with (self.scripts / "postupgrade").open("a") as hook:
            hook.write('mv "$SYNOPKG_PKGVAR/uploads" "$SYNOPKG_PKGVAR/missing"\n')
        rows = self.execute()
        self.assertEqual(rows["files"]["status"], "FAILED", rows)
        self.assertEqual(rows["api.recover"]["status"], "SKIPPED")
        self.assertEqual(rows["restart"]["status"], "SKIPPED")
        self.assertFalse(runtime.listening(self.plan["port"]))

    def test_partial_assertion_failure_does_not_report_approval_or_expose_response(self):
        self.plan["checks"][1]["expect"]["items.0.name"] = "never-print-this"
        rows = self.execute()
        self.assertEqual(rows["api.seed"]["status"], "PASSED")
        self.assertEqual(rows["api.read"]["status"], "FAILED")
        self.assertEqual(rows["api"]["status"], "FAILED")
        self.assertEqual(rows["api.check"]["status"], "SKIPPED")
        self.assertNotIn("never-print-this", json.dumps(rows))

    def test_busy_port_does_not_touch_existing_server(self):
        with socket.socket() as listener:
            listener.bind(("127.0.0.1", 0))
            listener.listen()
            self.plan["port"] = listener.getsockname()[1]
            rows = self.execute()
            self.assertEqual(rows["tcp"]["code"], "PORT_BUSY")
            self.assertEqual(rows["tcp"]["status"], "FAILED")
            self.assertEqual(rows["api.seed"]["status"], "SKIPPED")

    def test_not_ready_is_retryable_and_process_stopped(self):
        self.plan.update(healthPath="/unavailable", startupSeconds=1)
        rows = self.execute()
        self.assertEqual(rows["http"]["code"], "READY_TIMEOUT")
        self.assertFalse(runtime.listening(self.plan["port"]))

    def test_upgrade_to_redirect_is_not_ready_and_never_logs_location(self):
        self.plan.update(packageId="sample_service", healthPath="/readiness", startupSeconds=1)
        rows = runtime.run(self.plan, self.state)
        checked, retry = sandbox.decode(json.dumps(rows), self.plan)
        by_id = {item["id"]: item for item in checked}
        self.assertEqual("PASSED", by_id["api.seed"]["status"])
        self.assertEqual("FAILED", by_id["http"]["status"])
        self.assertIn("升级后", by_id["http"]["detail"])
        self.assertIn("2xx", by_id["http"]["detail"])
        self.assertNotIn("not-for-report", json.dumps(checked))
        self.assertEqual("READY_TIMEOUT", retry)
        self.assertEqual("SKIPPED", by_id["api.read"]["status"])
        self.assertFalse(runtime.listening(self.plan["port"]))

    def test_restore_failure_names_the_phase_without_trusting_child_text(self):
        self.plan["checks"][-1]["expect"]["version"] = "wrong"
        rows = runtime.run(self.plan, self.state)
        checked, retry = sandbox.decode(json.dumps(rows), self.plan)
        by_id = {item["id"]: item for item in checked}
        self.assertIsNone(retry)
        self.assertEqual("PASSED", by_id["restart"]["status"])
        self.assertIn("恢复后", by_id["api.recover"]["detail"])
        self.assertIn("恢复后", by_id["api"]["detail"])
        next(item for item in rows if item["id"] == "api")["stage"] = "unknown-stage"
        with self.assertRaisesRegex(ValueError, "invalid-report"):
            sandbox.decode(json.dumps(rows), self.plan)

    def test_no_escaped_payload_or_extra_interpreter_options(self):
        self.plan["entrypoint"] = ["/bin/sh", "-c", "exit 0"]
        self.assertEqual(self.execute()["process"]["status"], "FAILED")
        for name in ("../other", "./bin", "bin//file", "/etc/passwd"):
            with self.assertRaises(ValueError):
                runtime.local_path(self.work, name)
        (self.work / "link").symlink_to(self.state)
        with self.assertRaises(ValueError):
            runtime.local_path(self.work, "link/name")
        with self.assertRaises(ValueError):
            runtime.inventory(self.work)

    def test_sqlite_missing_corrupt_and_unpopulated(self):
        with self.assertRaises(ValueError):
            runtime.sqlite_state(self.work, ["absent.db"])
        self.assertFalse((self.work / "absent.db").exists())
        (self.work / "empty.db").write_text("not SQLite")
        with self.assertRaises(sqlite3.DatabaseError):
            runtime.sqlite_state(self.work, ["empty.db"])
        db = sqlite3.connect(self.work / "valid.db")
        db.execute('CREATE TABLE records(n INTEGER)')
        db.execute('INSERT INTO records VALUES (42)')
        db.commit()
        before = runtime.sqlite_state(self.work, ["valid.db"])
        db.execute("DELETE FROM records")
        db.commit()
        db.close()
        self.assertFalse(before <= runtime.sqlite_state(self.work, ["valid.db"]))

    def test_sample_assertion_cannot_send_indirect_echo_in_id_body_header_or_cookie(self):
        client = runtime.Client(18001)
        client.values["capture"] = client.values["sample"]
        read = dict(id="read", path="/items", phase="VERIFY", expect={"name": "{{sample}}"})
        with patch.object(client, "request") as request:
            for extra in ({"path": "/items/{{capture}}"}, {"body": {"id": "{{capture}}"}},
                          {"headers": {"X-Id": "{{capture}}"}}):
                with self.assertRaises(ValueError):
                    client.check(dict(read, **extra))
            client.cookies.load("session=" + client.values["sample"])
            with self.assertRaises(ValueError):
                client.check(read)
            request.assert_not_called()

    def test_local_only_http_and_no_header_injection(self):
        for path in ("https://elsewhere", "//other", "/%2Fother", "/%0d%0A", "/../x", "/%2e%2e/x"):
            with self.subTest(path=path), self.assertRaises(ValueError):
                runtime.local_url(path)
        client = runtime.Client(18001)
        client.values["token"] = "x\r\ny"
        with patch.object(client, "request") as request:
            for headers in ({"Host": "elsewhere"}, {"x-type": "{{token}}"}, {"Transfer-Encoding": "x"}):
                with self.assertRaises(ValueError):
                    client.check({"path": "/", "headers": headers})
            request.assert_not_called()


if __name__ == "__main__":
    unittest.main()


class ComposedMediaTest(unittest.TestCase):
    def test_bounded_media_assertion_and_version_references(self):
        from sspks.acceptance.sspks_accept_plan import validate
        refs = [{"id": "media-a", "revision": 1}, {"id": "process-b", "revision": 3}]
        client = runtime.Client(9090)
        for kind, body in (("png", b"\x89PNG\r\n\x1a\n\0\0\0\rIHDR"+bytes(17)),
                           ("jpeg", b"\xff\xd8\xff"+bytes(10)+b"\xff\xd9"),
                           ("wav", b"RIFF"+bytes(4)+b"WAVE"+bytes(32)),
                           ("mp4", b"\0\0\0\x10ftyp"+bytes(8))):
            step = dict(id="art", phase="VERIFY", media=kind, path="/asset")
            validate({"modules": refs, "checks": [step]})
            with patch.object(client, "request", return_value=body):
                client.check(step)
            with patch.object(client, "request", return_value=b"<html>login</html>"):
                with self.assertRaises(ValueError):
                    client.check(step)
        for policy in ({"modules": refs*2}, {"modules": [{"id":"x","revision":0}]},
                       {"checks":[dict(step,media="raw")]},{"checks":[dict(step,expect={"ok":True})]}):
            with self.assertRaises(ValueError):
                validate(policy)
