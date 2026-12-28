"""Exercise the actual generated DSM hooks on temporary databases."""
import json
import os
from pathlib import Path
import sqlite3
import subprocess
import tempfile
import unittest

from sspks.upgrade import sspks_upgrade as upgrade


def spec_for(engine="SQLITE"):
    spec = {"engine": engine, "checks": [{"table": "records", "minimumRows": 1,
                                         "keyColumn": "id", "keyValue": 1, "valueColumn": "title"}]}
    if engine == "SQLITE":
        spec.update(file="store.db")
    else:
        spec.update(name="demo", profile="origin", restoreProfile="isolated")
    return spec


class Hooks(unittest.TestCase):
    def setUp(self):
        tmp = tempfile.TemporaryDirectory()
        self.addCleanup(tmp.cleanup)
        self.root = Path(tmp.name)
        self.scripts = self.root / "scripts"
        self.scripts.mkdir()
        self.state = self.root / "var"
        self.state.mkdir()
        self.folder = self.state / ".sspks-databases"
        self.etc = self.root / "etc"
        self.env = dict(os.environ, SYNOPKG_PKGVAR=str(self.state), SYNOPKG_PKG_ETC=str(self.etc))
        self.args = ["Example", "1.2-3", "0"]

    def install(self, spec, *, cleanup=True, restore=True, paths=None):
        (self.root / "INFO").write_text('package="Example"\nversion="1.2-3"\n')
        script = self.scripts / "start-stop-status"
        script.write_text("#!/bin/sh\nexit 0\n")
        script.chmod(0o755)
        rules = {"database": spec} if spec else {}
        if restore:
            rules["lifecycle"] = {"allowRestore": True}
        policy = {"paths": paths or [], "rules": rules}
        upgrade.install_hooks(self.root, cleanup, policy)
        self.assertEqual(spec is not None, "\n# SSPKS-DATABASE-V1\n" in
                         (self.scripts / "sspks-upgrade").read_text())

    def hook(self, name, *args, code=0):
        result = subprocess.run([str(self.scripts / name), *args], env=self.env, capture_output=True,
                                text=True, timeout=60)
        self.assertEqual(result.returncode, code, result.stderr)
        self.assertNotIn("Traceback", result.stderr)
        self.assertNotIn("sensitive", result.stderr + result.stdout)
        return result.stdout.strip()

    def helper(self, *args, code=0):
        return self.hook("sspks-upgrade", *self.args, *args, code=code)


class DatabasePolicyTest(Hooks):
    def test_rejects_unknown_fields_paths_and_sql(self):
        with self.assertRaises(ValueError):
            upgrade.validate_policy({"paths": [], "rules": {
                "database": {"engine": "OTHER", "checks": [{"table": "records"}]}}})
        for engine, changes in (
                ("SQLITE", {"file": "../data"}), ("SQLITE", {"file": "a/*.db"}),
                ("SQLITE", {"checks": []}), ("SQLITE", {"checks": [{"table": "t;"}]}),
                ("SQLITE", {"checks": [{"table": "t", "keyColumn": "id"}]}),
                ("SQLITE", {"checks": [{"table": "t", "valueColumn": "title"}]}),
                ("SQLITE", {"checks": [{"table": "t", "minimumRows": True}]}),
                ("POSTGRESQL", {"restoreProfile": "origin"}), ("MYSQL", {"profile": "../x"}),
                ("MYSQL", {"password": "ignored"}), ("MYSQL", {"name": "-x"}), ("UNKNOWN", {})):
            with self.assertRaises(ValueError):
                upgrade.validate_policy({"paths": [], "rules": {"database": dict(spec_for(engine), **changes),
                                                                 "lifecycle": {"allowRestore": True}}})
        for path in ("state", "state/*.db", "state/store.db-wal"):
            with self.assertRaises(ValueError):
                upgrade.validate_policy({"paths": [path], "rules": {
                    "database": dict(spec_for(), file="state/store.db")}})
        with self.assertRaises(ValueError):
            upgrade.validate_policy({"paths": ["config"], "rules": {"database": spec_for(), "lifecycle": {
                "verifyStart": True, "restoreOnStartFailure": True, "allowRestore": True}}})

    def test_no_database_protocol(self):
        self.install(None, paths=["data"])
        self.helper("verify-database", code=3)

    @unittest.skipIf(os.geteuid() == 0, "Runtime must be a package account")
    def test_private_profiles_and_no_secret_diagnostics(self):
        self.install(spec_for("MYSQL"))
        folder = self.etc / "sspks-db"
        folder.mkdir(parents=True, mode=0o700)
        profile = folder / "origin.conf"
        profile.write_text("[client]\nhost=127.0.0.1\nport=3306\nuser=user\npassword=sensitive\n")
        profile.chmod(0o644)
        self.hook("preupgrade", code=1)
        profile.chmod(0o600)
        self.env["PATH"] = str(self.root) + ":/usr/bin:/bin"
        tool = self.root / "mysql"
        tool.write_text("#!/bin/sh\necho sensitive >&2\nexit 1\n")
        tool.chmod(0o755)
        self.hook("preupgrade", code=1)
        self.assertFalse((self.folder / "current").exists())


@unittest.skipIf(os.geteuid() == 0, "Runtime must be a package account")
class SQLiteTest(Hooks):
    def setUp(self):
        super().setUp()
        self.db = sqlite3.connect(self.state / "store.db")
        self.addCleanup(self.db.close)
        self.db.execute("PRAGMA journal_mode=WAL")
        self.db.execute("CREATE TABLE records(id INTEGER PRIMARY KEY, title TEXT)")
        self.db.executemany("INSERT INTO records VALUES (?,?)", [(1, "sensitive"), (2, "other")])
        self.db.commit()

    def test_wal_live_upgrade_loss_isolated_restore_and_hold(self):
        self.install(spec_for(), paths=["settings"])
        (self.state / "settings").mkdir()
        job = "aa10b007-5603-4211-8666-f49de76c0d30"
        (self.state / upgrade.HOLD).write_text("Example/1.2-3/" + job)
        self.helper("verify-database")
        self.hook("preupgrade")
        self.hook("postupgrade")
        item, = self.folder.glob("*.db")
        self.assertNotIn("sensitive", item.with_suffix(".json").read_text())
        self.helper("verify-database", "--upgrade")
        self.db.execute("UPDATE records SET title='changed' WHERE id=1")
        self.db.commit()
        self.hook("start-stop-status", "start", code=1)
        self.helper("verify-database", "--upgrade", code=1)
        self.hook("sspks-upgrade", *self.args[:2], "1", "accept", job, code=1)
        self.assertTrue(item.exists())
        self.assertEqual(len(list((self.state / upgrade.MANAGED).glob("*.tar"))), 1)
        restored = Path(self.hook("sspks-restore", "--database", item.name))
        restored_db = sqlite3.connect(restored)
        self.addCleanup(restored_db.close)
        query = "SELECT title FROM records WHERE id=1"
        self.assertEqual(restored_db.execute(query).fetchone(), ("sensitive",))
        self.assertEqual(self.db.execute(query).fetchone(), ("changed",))
        self.db.execute("UPDATE records SET title='sensitive' WHERE id=1")
        self.db.execute("DELETE FROM records WHERE id=2")
        self.db.commit()
        self.hook("start-stop-status", "start", code=1)
        self.db.execute("INSERT INTO records VALUES(3,'additional')")
        self.db.commit()
        self.hook("start-stop-status", "start")
        self.assertTrue(item.exists())
        separate = self.helper("backup-database")
        self.hook("sspks-upgrade", *self.args[:2], "1", "accept", job)
        self.assertFalse(item.exists())
        self.assertTrue((self.folder / separate).exists())
        self.assertTrue(restored.exists())
        self.assertFalse((self.state / upgrade.HOLD).exists())
        self.assertFalse((self.state / upgrade.PENDING).exists())

    def test_retention_tamper_and_restore_authorization(self):
        self.install(spec_for(), cleanup=False)
        self.hook("preupgrade")
        self.hook("postupgrade")
        self.hook("start-stop-status", "start")
        item, = self.folder.glob("*.db")
        self.helper("verify-database", "--upgrade")
        self.helper("restore", "--database", "../" + item.name, code=1)
        self.helper("restore", "--database", "Other" + item.name[7:], code=1)
        item.write_bytes(b"changed")
        self.helper("verify-database", "--upgrade", code=1)
        self.helper("restore", "--database", item.name, code=1)
        self.assertTrue(item.exists())

    def test_first_install_missing_record_blocks_start(self):
        self.install(spec_for(), restore=False)
        self.assertFalse((self.scripts / "sspks-restore").exists())
        self.helper("backup-database", code=1)
        self.helper("restore", "--database", "x", code=1)
        self.db.execute("DELETE FROM records WHERE id=1")
        self.db.commit()
        self.hook("start-stop-status", "start", code=1)
        self.hook("preupgrade", code=1)
        self.assertFalse((self.folder / "current").exists())

    def test_wrong_column_or_link_is_refused(self):
        spec = spec_for()
        spec["checks"][0]["valueColumn"] = "not_a_column"
        self.install(spec)
        self.hook("preupgrade", code=1)
        (self.state / "store.db").rename(self.root / "outside")
        (self.state / "store.db").symlink_to(self.root / "outside")
        self.hook("preupgrade", code=1)


if __name__ == "__main__":
    unittest.main()
