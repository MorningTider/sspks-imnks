"""使用完整 schema、WAL 和隔离临时目录验证备份与演练。"""
import contextlib
import hashlib
import json
import os
from pathlib import Path
import sqlite3
import subprocess
import sys
import tempfile
import unittest

REPO = Path(__file__).resolve().parent.parent
SCRIPT = REPO / "deploy/sspks_backup.py"
JAR = REPO / "server/target/spk-platform-0.1.0-SNAPSHOT.jar"
SCHEMA = REPO / "server/src/main/resources/db/schema.sql"


class BackupTest(unittest.TestCase):
    def setUp(self):
        self.temp = tempfile.TemporaryDirectory()
        self.addCleanup(self.temp.cleanup)
        base = Path(self.temp.name)
        self.storage = base / "storage"
        self.storage.mkdir()
        self.archive = base / "backup"
        self.output = base / "drill"
        self.data = base / "platform.db"
        self.db = sqlite3.connect(self.data)
        self.addCleanup(self.db.close)
        self.db.execute("PRAGMA journal_mode=WAL")
        self.db.execute("PRAGMA wal_autocheckpoint=0")
        self.db.executescript(SCHEMA.read_text())
        # 平台 PasswordEncoderFactories 和 Encryptors.delux 生成的合成测试记录。
        self.db.execute("INSERT INTO spk_admin_accounts VALUES('tester',?)",
                        ("{bcrypt}$2a$10$fgaQpzgBhOKPxCHJH3iBZOW5UVUN1sEevK9XWcyo.P9NbRyB2Q1eu",))
        self.db.execute("INSERT INTO upstream_projects(id,name,repository,source,ref_name,fallback_branch) "
                        "VALUES('a','Sample','https://example.invalid/sample','TAG','v','main')")
        self.db.execute("INSERT INTO upstream_workflows VALUES('a',1,'revision','[]')")
        self.db.execute("INSERT INTO spk_build_pipeline_revisions"
                        "(id,project_id,template,image,work_directory,artifact_path,package_info,service_script) "
                        "VALUES('rev','a','base','','','','','')")
        self.body = b"test-package-content"
        self.spk = self.storage / "synthetic.spk"
        self.spk.write_bytes(self.body)
        for key, state in (("synthetic", "PUBLISHED"), ("deleted", "PURGED")):
            self.db.execute("INSERT INTO spk_artifacts"
                            "(id,package_id,version,arch,display_name,sha256,size_bytes,state,created_at) "
                            "VALUES(?,?, '1.0','noarch','Example',?,?,?, '2026-01-01')",
                            (key, key, hashlib.sha256(self.body).hexdigest(), len(self.body), state))
        self.db.commit()
        self.env = {"PATH": os.environ["PATH"], "SPK_GIT_CREDENTIAL_MASTER_KEY": "f"*64,
                    "SSPKS_DRILL_PASSWORD": "drill-synthetic-user", "SPK_DB_POOL_SIZE": "2"}
        if "JAVA_HOME" in os.environ:
            self.env["JAVA_HOME"] = os.environ["JAVA_HOME"]

    def command(self, *args, fail=False):
        result = subprocess.run([sys.executable, SCRIPT, *args, "--jar", JAR], capture_output=True,
                                text=True, env=self.env, timeout=30)
        self.assertEqual(result.returncode, 1 if fail else 0, result.stderr)
        self.assertNotIn("drill-synthetic-user", result.stdout + result.stderr)
        self.assertNotIn("f"*64, result.stdout + result.stderr)
        return json.loads(result.stdout) if not fail else None

    def create(self, *args, fail=False):
        return self.command("create", "--database", self.data, "--artifacts", self.storage,
                            "--root", self.archive, "--keep", "1", *args, fail=fail)

    def test_wal_credentials_and_isolated_drill(self):
        self.db.execute("INSERT INTO upstream_git_credentials(id,name,origin,username,encrypted_secret) "
                        "VALUES('c','sample','https://example.invalid','test',?)",
                        ("1f00340cd04a49a0c72241f5f609d01802d07f2caa4470ee94017c30d51eb3da7664e999d93d",))
        self.db.commit()
        report = self.create()
        copy = self.archive / report["name"]
        self.assertEqual(json.loads((copy / "settings.json").read_text()), {"SPK_DB_POOL_SIZE": "2"})
        self.assertNotIn(b"f"*64, (copy / "platform.db").read_bytes())
        self.assertEqual(report["counts"]["credentials"], 1)
        self.assertEqual(report["counts"]["published"], 1)
        options = ("--backup", copy, "--output", self.output, "--digest", report["manifestSha256"])
        self.command("preview", *options)
        self.assertFalse(self.output.exists())
        self.env["SPK_GIT_CREDENTIAL_MASTER_KEY"] = "a"*64
        self.command("preview", *options, fail=True)
        self.env["SPK_GIT_CREDENTIAL_MASTER_KEY"] = "f"*64
        self.env["SSPKS_DRILL_PASSWORD"] = "wrong"
        self.command("drill", *options, "--admin", "tester", fail=True)
        self.assertFalse(self.output.exists())
        self.env["SSPKS_DRILL_PASSWORD"] = "drill-synthetic-user"
        self.command("drill", *options, "--admin", "tester")
        self.command("drill", *options, "--admin", "tester", fail=True)
        self.assertEqual((self.output / "artifacts/synthetic.spk").read_bytes(), self.body)
        result = json.loads((self.output / "drill-result.json").read_text())
        self.assertTrue(result["offlineAdminVerified"])
        self.assertEqual(result["downloadsVerified"], 1)
        with contextlib.closing(sqlite3.connect(self.output / "platform.db")) as restored:
            self.assertEqual(restored.execute("SELECT revision FROM upstream_workflows").fetchone(), ("revision",))
        self.assertEqual(self.db.execute("SELECT scheduled FROM upstream_workflows").fetchone(), (1,))

    def test_last_good_copy_survives_failures_then_retention(self):
        previous = self.archive / self.create()["name"]
        other = self.archive / "unrelated"
        other.mkdir()
        self.spk.write_bytes(b"!" * len(self.body))
        self.create(fail=True)
        self.spk.unlink()
        self.spk.symlink_to(previous / "artifacts/synthetic.spk")
        self.create(fail=True)
        self.assertTrue(previous.exists())
        self.spk.unlink()
        self.spk.write_bytes(self.body)
        current = self.archive / self.create()["name"]
        self.assertTrue(current.exists())
        self.assertTrue(other.exists())
        self.assertFalse(previous.exists())
        self.assertFalse(list(self.archive.glob(".partial-*")))

    def test_tampering_wrong_jar_and_path_escape_are_rejected(self):
        root = self.archive / self.create()["name"]
        opts = ("--backup", root, "--output", self.output)
        self.command("preview", *opts, "--digest", "0"*64, fail=True)
        fake = self.data.parent / "untrusted.jar"
        fake.write_bytes(b"bogus")
        wrong = subprocess.run([sys.executable, SCRIPT, "preview", *opts, "--jar", fake],
                               env=self.env, capture_output=True)
        self.assertEqual(wrong.returncode, 1)
        (root / "artifacts/synthetic.spk").write_bytes(b"*" * len(self.body))
        self.command("preview", *opts, fail=True)
        self.assertFalse(self.output.exists())
        self.db.execute("UPDATE spk_artifacts SET id='../bad' WHERE id='synthetic'")
        self.db.commit()
        self.create(fail=True)

    def test_cannot_restore_into_existing_or_backup_directories(self):
        root = self.archive / self.create()["name"]
        self.command("preview", "--backup", root, "--output", self.storage, fail=True)
        self.command("preview", "--backup", root, "--output", self.archive / "other", fail=True)

    def test_notify_receives_only_failure_code(self):
        callback = self.data.parent / "callback"
        callback.write_text("#!/bin/sh\n[ -z \"$SPK_GIT_CREDENTIAL_MASTER_KEY\" ] && printf '%s' \"$1\" > \"$0.result\"\n")
        callback.chmod(0o700)
        self.spk.unlink()
        self.create("--notify-program", callback, fail=True)
        self.assertEqual(callback.with_suffix(".result").read_text(), "SSPKS_BACKUP_FAILED")

    def test_pinned_dependency_is_mandatory(self):
        dependency = b"dependency archive"
        digest = hashlib.sha256(dependency).hexdigest()
        self.db.execute("INSERT INTO spk_build_pipeline_stages"
                        "(revision_id,position,name,image,work_directory,command,artifact_path,executor)"
                        "VALUES('rev',0,'task','','','','','shell')")
        self.db.execute("INSERT INTO spk_build_stage_dependencies VALUES ('rev',0,?)", (digest,))
        self.db.commit()
        self.create(fail=True)
        (self.storage / (digest + ".tar.gz")).write_bytes(dependency)
        report = self.create("--dependencies", self.storage)
        self.assertEqual(report["counts"]["dependencies"], 1)


if __name__ == "__main__":
    unittest.main()
