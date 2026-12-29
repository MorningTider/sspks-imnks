"""Exercise the generated DSM entry points with a disposable native application state."""
import http.server
import json
import os
from pathlib import Path
import subprocess
import tempfile
import threading
import unittest
from tests import legacy_declarations

from sspks.packaging import sspks_package as packages
from sspks.upgrade import sspks_upgrade as hooks
from sspks.upgrade.sspks_upgrade_contract import effective_policy, UpgradeError
from tests.legacy_declarations import MIGRATIONS


GUARD = "upgrade-guard.json"
RESULT = "schema-upgrade-result.json"
POLICY = {"paths": [], "rules": {"scriptBackup": {
    "pointer": GUARD, "pointerField": "configurationBackup", "parent": "backups",
    "requiredEntries": ["service.json"],
}}}
DELIVERY = {"sourceCommit": "a" * 40, "applicationMigrationSha256": "b" * 64, "verifiedMigrations": 161,
            "protection": MIGRATIONS["drizzle-postgres"]["protection"]}


class Health(http.server.BaseHTTPRequestHandler):
    def do_GET(self):
        self.send_response(200 if self.path == "/api/v1/health" else 404)
        self.end_headers()
        self.wfile.write(json.dumps({"status": self.server.health}).encode())

    def log_message(self, *args):
        pass


class UpgradeDeliveryTests(unittest.TestCase):
    def setUp(self):
        legacy_declarations.install(self)
        temp = tempfile.TemporaryDirectory()
        self.addCleanup(temp.cleanup)
        self.root = Path(temp.name).resolve()
        self.scripts = self.root / "scripts"
        self.scripts.mkdir()
        (self.root / "INFO").write_text('package="bookorbit-native"\nversion="3.13.0-10108"\n')
        for hook, body in {
            "start-stop-status": "exit 0",
            "preupgrade": """
cd "$SYNOPKG_PKGVAR"
mkdir backups/current
cp service.json backups/current/
for name in upgrade-guard.json schema-upgrade-result.json; do
    if [ -e "$name" ]; then mv "$name" backups/current/; fi
done
if [ "$EXTRA" = yes ]; then touch backups/current/unknown; fi
echo '{"configurationBackup":"backups/current","oldMigrationSha256":"cccccccccccccccccccccccccccccccccccccccccccccccccccccccccccccccc"}' >upgrade-guard.json
""",
            "postupgrade": "cp \"$SYNOPKG_PKGVAR/new-result\" \"$SYNOPKG_PKGVAR/schema-upgrade-result.json\"",
        }.items():
            script = self.scripts / hook
            script.write_text("#!/bin/sh\nset -e\n" + body + "\n")
            script.chmod(0o755)
        self.state = self.root / "var"
        self.backup = self.state / "backups/current"
        self.history = self.state / "backups/history"
        self.history.mkdir(parents=True)
        (self.history / "service.json").write_text("prior")
        self.alert = self.root / "dsm"
        self.log = self.state / hooks.MANAGED / "upgrade.log"
        self.http = http.server.HTTPServer(("127.0.0.1", 0), Health)
        self.http.health = "ok"
        thread = threading.Thread(target=self.http.serve_forever, args=(0.02,), daemon=True)
        thread.start()
        self.addCleanup(self.http.server_close)
        self.addCleanup(thread.join)
        self.addCleanup(self.http.shutdown)
        self.config = self.state / "service.json"
        self.config.write_text(json.dumps({"port": self.http.server_port, "password": "hidden-secret"}))
        self.proof = dict(DELIVERY, passed=True, databaseChecked=True, previousMigrations=160,
                          migrationsRun=True, schemaChanged=True)
        del self.proof["protection"]
        (self.state / "new-result").write_text(json.dumps(self.proof))

    def run_script(self, hook, *args, **env):
        result = subprocess.run([str(self.scripts / hook), *args], timeout=10, text=True, capture_output=True,
                                env=dict(os.environ, SYNOPKG_PKGVAR=str(self.state),
                                         SYNOPKG_TEMP_LOGFILE=str(self.alert), **env))
        self.assertEqual(result.returncode, 0, result.stderr)
        self.assertNotIn("hidden-secret", result.stderr)
        self.assertNotIn("Traceback", result.stderr)

    def upgrade(self, extra="no", cleanup=True):
        packages.rehearse_upgrade(self.root, POLICY, cleanup, DELIVERY)
        self.run_script("preupgrade", EXTRA=extra)
        self.run_script("postupgrade")
        self.assertTrue(self.backup.is_dir())
        self.assertFalse(self.alert.exists())

    def check(self, error=None):
        self.run_script("start-stop-status", "start")
        self.assertEqual((self.history / "service.json").read_text(), "prior")
        self.assertTrue(self.config.is_file())
        self.assertNotIn("hidden-secret", self.log.read_text())
        if error:
            self.assertIn(error, self.alert.read_text())
            self.assertIn("请", self.alert.read_text())
            self.assertTrue(self.backup.is_dir())
            self.assertTrue((self.state / hooks.PENDING).exists())
        else:
            self.assertFalse(self.alert.exists())

    def test_previous_receipts_are_optional_and_verified_silently(self):
        for name in (GUARD, RESULT):
            (self.state / name).write_text("old " + name)
        self.upgrade()
        self.check()
        self.assertFalse(self.backup.exists())
        self.assertFalse((self.state / GUARD).exists())
        self.assertEqual(json.loads((self.state / RESULT).read_text()), self.proof)
        self.assertIn("完成本次升级清理", self.log.read_text())
        self.assertEqual(self.log.stat().st_mode & 0o777, 0o600)
        self.assertNotIn("optionalEntries", POLICY["rules"]["scriptBackup"])

    def test_clean_upgrade_without_history(self):
        self.upgrade()
        self.check()
        self.assertFalse(self.backup.exists())

    def test_service_configuration_is_selected_by_name_even_if_second(self):
        protection = {**DELIVERY["protection"], "requiredEntries": ["data.ini", "service.json"],
                      "configEntry": "service.json", "portField": "httpPort", "previousDigestField": "before"}
        policy = {"paths": [], "rules": {"scriptBackup": {**POLICY["rules"]["scriptBackup"],
                                                           "requiredEntries": protection["requiredEntries"]}}}
        self.config.write_text(json.dumps({"httpPort": self.http.server_port}))
        (self.state / "data.ini").write_text("not-json")
        hook = self.scripts / "preupgrade"
        hook.write_text(hook.read_text().replace("cp service.json", "cp data.ini service.json")
                        .replace("oldMigrationSha256", "before"))
        packages.rehearse_upgrade(self.root, policy, True, dict(DELIVERY, protection=protection))
        self.run_script("preupgrade")
        self.run_script("postupgrade")
        self.assertTrue((self.backup / "data.ini").exists())
        self.check()
        self.assertFalse(self.backup.exists())

    def test_disabled_cleanup_never_inherits_permission(self):
        self.upgrade(cleanup=False)
        self.check()
        self.assertTrue(self.backup.is_dir())
        self.assertIn("按策略保留", self.log.read_text())

    def test_unknown_file_is_actionable_and_preserved(self):
        self.upgrade(extra="yes")
        self.check("未声明")
        self.assertTrue((self.backup / "unknown").is_file())

    def test_foreign_receipt_and_unhealthy_http_each_block_cleanup(self):
        self.upgrade()
        for bad in ({"passed": False}, {"databaseChecked": False}, {"sourceCommit": "f" * 40},
                    {"applicationMigrationSha256": "0" * 64}, {"verifiedMigrations": 160},
                    {"previousMigrations": True}, {"migrationsRun": False}, {"schemaChanged": False}):
            with self.subTest(field=next(iter(bad))):
                (self.state / RESULT).write_text(json.dumps(dict(self.proof, **bad)))
                self.check("数据库验收")
                self.alert.unlink()
        (self.state / RESULT).write_text(json.dumps(self.proof))
        self.http.health = "starting"
        self.check("健康检查")

    def test_changed_service_config_and_changed_history_protected(self):
        (self.state / RESULT).write_text("old")
        self.upgrade()
        original = self.config.read_bytes()
        self.config.write_text("changed")
        self.check("配置已变化")
        self.config.write_bytes(original)
        self.alert.unlink()
        (self.backup / RESULT).write_text("another")
        self.check("不同")

    def test_refuse_arbitrary_policy_extension(self):
        spec = dict(POLICY["rules"]["scriptBackup"], optionalEntries=["library"])
        with self.assertRaises(UpgradeError):
            effective_policy({"paths": [], "rules": {"scriptBackup": spec}}, DELIVERY)
        self.assertIs(effective_policy(POLICY, None), POLICY)


if __name__ == "__main__":
    unittest.main()
