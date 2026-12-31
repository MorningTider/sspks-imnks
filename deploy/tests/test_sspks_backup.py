"""使用完整 schema、WAL 和隔离临时目录验证备份与演练。"""
import base64
import contextlib
import hashlib
import io
import json
import os
from pathlib import Path
import sqlite3
import subprocess
import sys
import tarfile
import tempfile
import time
import unittest

REPO = Path(__file__).resolve().parents[2]
SCRIPT = REPO / "deploy/tools/sspks_backup.py"
JAR = Path(os.environ.get("SSPKS_BACKUP_TEST_JAR", REPO / "server/target/spk-platform-1.0.0.jar"))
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
        jar = [] if args[0] == "rollback-preview" else ["--jar", JAR]
        result = subprocess.run([sys.executable, SCRIPT, *args, *jar], capture_output=True,
                                text=True, env=self.env, timeout=60)
        self.assertEqual(result.returncode, 1 if fail else 0, result.stderr)
        self.assertNotIn("drill-synthetic-user", result.stdout + result.stderr)
        self.assertNotIn("f"*64, result.stdout + result.stderr)
        self.assertNotIn("aB"*32, result.stdout + result.stderr)
        return json.loads(result.stdout) if not fail else result.stderr

    def create(self, *args, fail=False):
        return self.command("create", "--database", self.data, "--artifacts", self.storage,
                            "--root", self.archive, "--keep", "1", *args, fail=fail)

    def sign(self, *ids):
        # 只把合成数据和临时主密钥交给已编译的测试工具。
        self.env["SPK_SIGNING_MASTER_KEY"] = "aB" * 32
        items = []
        for ident in ids:
            package, version, arch, size, digest = self.db.execute(
                "SELECT package_id,version,arch,size_bytes,sha256 FROM spk_artifacts WHERE id=?", (ident,)).fetchone()
            items.append(dict(artifactId=ident, packageId=package, version=version, arch=arch,
                              sizeBytes=size, sha256=digest))
        result = subprocess.run(["java", "-Djava.io.tmpdir=" + str(self.data.parent),
                                 "-Dloader.path=" + str((JAR.parent / "test-classes").resolve()),
                                 "-Dloader.main=com.morningtider.spk.backup.OfflineSigningFixture",
                                 "-cp", str(JAR.resolve()), "org.springframework.boot.loader.launch.PropertiesLauncher"],
                                env=self.env, cwd=self.data.parent, input=json.dumps(items).encode(),
                                capture_output=True, timeout=60, check=True)
        generated = json.loads(result.stdout)
        cert = generated["issuer"]["certificate"]
        self.db.execute("INSERT OR IGNORE INTO spk_signing_policy VALUES(1,?)", (cert["createdAt"],))
        self.db.execute("""UPDATE spk_signing_certificates SET status='REVOKED', ciphertext=NULL, retired_at=?,
                           revoked_at=? WHERE status='ACTIVE'""", (cert["createdAt"], cert["createdAt"]))
        self.db.execute("""INSERT INTO spk_signing_certificates(id,fingerprint,der,subject,status,creator,
                           created_at,expires_at,ciphertext) VALUES(?,?,?,?,'ACTIVE','fixture',?,?,?)""",
                        (cert["id"], cert["fingerprint"], base64.b64decode(cert["der"]), cert["subject"],
                         cert["createdAt"], cert["expiresAt"], base64.b64decode(generated["issuer"]["sealed"])))
        for item in generated["signatures"]:
            self.db.execute("""INSERT INTO spk_artifact_signatures(artifact_id, certificate_id, fingerprint,
                               signed_at, signer, signature) VALUES(?,?,?,?,'fixture',?)""",
                            (item["id"], cert["id"], cert["fingerprint"], item["date"], item["signature"]))
        self.db.commit()

    def test_signer_restore_verifies_master_key_and_previous_signatures(self):
        self.sign("synthetic")
        self.sign("synthetic")
        report = self.create()
        root = self.archive / report["name"]
        self.assertEqual(report["counts"]["credentials"], 1)
        self.assertEqual(report["counts"]["signingCertificates"], 2)
        self.assertEqual(report["counts"]["artifactSignatures"], 2)
        self.assertNotIn("SPK_SIGNING_MASTER_KEY", (root / "settings.json").read_text())
        options = ("--backup", root, "--output", self.output, "--digest", report["manifestSha256"])
        key = self.env.pop("SPK_SIGNING_MASTER_KEY")
        self.command("preview", *options, fail=True)
        self.env["SPK_SIGNING_MASTER_KEY"] = key.lower()
        self.command("drill", *options, "--admin", "tester", fail=True)
        self.assertFalse(self.output.exists())
        self.env["SPK_SIGNING_MASTER_KEY"] = key
        self.command("drill", *options, "--admin", "tester")
        self.assertNotIn(key.encode(), (self.output / "platform.db").read_bytes())
        self.db.execute("UPDATE spk_artifact_signatures SET signature='bad' WHERE seq=1")
        self.db.commit()
        self.create(fail=True)
        self.assertTrue(root.exists())

    def test_signing_key_file_is_private_and_not_part_of_backup_or_drill(self):
        self.sign("synthetic")
        value = self.env.pop("SPK_SIGNING_MASTER_KEY")
        folder = self.data.parent.resolve() / ".sspks-signing"
        folder.mkdir(mode=0o700)
        key = folder / "master.key"
        key.write_text(value, encoding="ascii")
        key.chmod(0o600)
        # 仅 create 可按实时数据库路径发现密钥。恢复必须有单独的受信来源。
        self.data = self.data.resolve()
        report = self.create()
        root = self.archive / report["name"]
        self.assertFalse((root / folder.name).exists())
        for file in root.rglob("*"):
            if file.is_file():
                self.assertNotIn(value.encode(), file.read_bytes())
                self.assertNotIn(str(key).encode(), file.read_bytes())
        options = ("--backup", root, "--output", self.output, "--digest", report["manifestSha256"])
        self.command("preview", *options, fail=True)
        self.env["SPK_SIGNING_MASTER_KEY_FILE"] = str(key)
        self.command("preview", *options)
        self.env["SPK_SIGNING_MASTER_KEY"] = value.lower()
        self.command("preview", *options, fail=True)
        del self.env["SPK_SIGNING_MASTER_KEY"]
        key.chmod(0o644)
        self.create(fail=True)
        key.chmod(0o600)
        self.command("drill", *options, "--admin", "tester")
        self.assertFalse((self.output / folder.name).exists())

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
        self.command("drill", *options, "--admin", "", fail=True)
        self.command("drill", *options, "--admin", "tester")
        self.command("drill", *options, "--admin", "tester", fail=True)
        self.assertEqual((self.output / "artifacts/synthetic.spk").read_bytes(), self.body)
        result = json.loads((self.output / "drill-result.json").read_text())
        self.assertTrue(result["offlineAdminVerified"])
        self.assertEqual(result["downloadsVerified"], 1)
        with contextlib.closing(sqlite3.connect(self.output / "platform.db")) as restored:
            self.assertEqual(restored.execute("SELECT revision FROM upstream_workflows").fetchone(), ("revision",))
        self.assertEqual(self.db.execute("SELECT scheduled FROM upstream_workflows").fetchone(), (1,))

    @unittest.skipUnless(os.environ.get("SSPKS_BACKUP_TEST_SPRING"), "指定 Spring Test JAR 后运行 MVC 演练")
    def test_mvc_drill_uses_local_catalog_and_session_without_touching_source(self):
        runner = self.data.parent / "runner.jar"
        packed = self.command("pack-mvc", "--classes", JAR.parent / "test-classes",
                              "--spring-test", os.environ["SSPKS_BACKUP_TEST_SPRING"], "--output", runner)
        self.db.execute("DELETE FROM spk_artifacts WHERE id='synthetic'")
        self.spk.unlink()
        files = {}
        # 同一套件不同版本。另有受保护包、未发布包和不同架构的已发布包。
        for key, package, version, arch, state in (
                ("old", "example", "1.0", "noarch", "PUBLISHED"),
                ("latest", "example", "1.1", "noarch", "PUBLISHED"),
                ("draft", "example", "1.2", "noarch", "DRAFT"),
                ("private", "internal", "1.0", "noarch", "PUBLISHED"),
                ("other", "server", "1.0", "x86_64", "PUBLISHED")):
            info = (f'package="{package}"\nversion="{version}"\narch="{arch}"\n'
                    'os_min_ver="7.2-64570"\n').encode()
            file = self.storage / (key + ".spk")
            with tarfile.open(file, "w") as spk:
                for name, value in (("INFO", info), ("package.tgz", b"\0" * 1024)):
                    entry = tarfile.TarInfo(name)
                    entry.size = len(value)
                    spk.addfile(entry, io.BytesIO(value))
                if key == "latest":
                    padding = tarfile.TarInfo("padding")
                    padding.size = 4 * 1024 * 1024
                    spk.addfile(padding, io.BytesIO(b"0" * padding.size))
            files[key] = file.stat().st_size
            self.db.execute("INSERT INTO spk_artifacts"
                            "(id,package_id,version,arch,display_name,sha256,size_bytes,state,created_at) "
                            "VALUES(?,?,?,?, 'Example',?,?,?, '2026-01-01')",
                            (key, package, version, arch, hashlib.sha256(file.read_bytes()).hexdigest(),
                             files[key], state))
        self.db.commit()
        self.env["SPK_PRIVATE_PACKAGE_IDS"] = "internal"
        self.env["SPK_PUBLIC_BASE_URL"] = "https://should-never-be-called.invalid"
        report = self.create()
        source = self.archive / report["name"]
        options = ("drill", "--backup", source, "--output", self.output, "--digest", report["manifestSha256"],
                   "--admin", "tester", "--mvc", runner, "--device", "synology_armv8_example")
        self.command(*options, fail=True)
        self.command(*options, "--firmware", "7.2-64570", "--mvc-digest", "0" * 64, fail=True)
        options += ("--mvc-digest", packed["mvcSha256"])
        self.assertIn("DSM 兼容目录", self.command(*options, "--firmware", "7.0-40000", fail=True))
        self.assertFalse(self.output.exists())
        self.assertFalse(list(self.data.parent.glob(".drill-*")))
        output = self.command(*options, "--firmware", "7.2-64570")
        result = json.loads((self.output / "drill-result.json").read_text())
        self.assertEqual(output, result)
        self.assertNotIn("tester", json.dumps(result))
        self.assertTrue(result["mvc"]["adminSessionVerified"])
        self.assertEqual(result["mvc"]["publicVersions"], 3)
        self.assertEqual(result["mvc"]["dsmDownloads"], 1)
        self.assertEqual(result["mvc"]["dsmBytes"], files["latest"])
        self.assertEqual(result["downloadsVerified"], 4)
        self.assertEqual((source / "platform.db").read_bytes(), (self.output / "platform.db").read_bytes())
        self.assertEqual(self.db.execute("SELECT count(*) FROM spk_account_audit").fetchone(), (0,))
        self.assertFalse(list(self.output.rglob("*.dsm-v1.json")))
        self.assertFalse(list(self.output.glob(".mvc-*")))
        # 旧证书已撤销。签名历史可还原，接口只能分发已换签的最新包。
        self.sign("old", "latest")
        self.sign("latest")
        signed = self.create()
        checked = self.command("drill", "--backup", self.archive / signed["name"],
                               "--output", self.data.parent / "signed", "--digest", signed["manifestSha256"],
                               "--admin", "tester", "--mvc", runner, "--mvc-digest", packed["mvcSha256"],
                               "--device", "synology_armv8_example", "--firmware", "7.2-64570")
        self.assertEqual(checked["mvc"]["publicVersions"], 1)
        self.assertEqual(checked["mvc"]["dsmDownloads"], 1)
        self.assertEqual(checked["mvc"]["dsmBytes"], files["latest"])
        self.db.execute("DELETE FROM spk_artifact_signatures")
        self.db.execute("DELETE FROM spk_signing_certificates")
        self.db.execute("DELETE FROM spk_signing_policy")
        # 文件和数据库摘要都有效，但 INFO 与发布记录不一致，基础演练不能替代 MVC 验证。
        self.db.execute("UPDATE spk_artifacts SET version='9.0' WHERE id='latest'")
        self.db.commit()
        bad = self.create()
        other = self.data.parent / "mismatch"
        error = self.command("drill", "--backup", self.archive / bad["name"], "--output", other,
                             "--digest", bad["manifestSha256"], "--admin", "tester", "--mvc", runner,
                             "--mvc-digest", packed["mvcSha256"], "--device", "synology_armv8_example",
                             "--firmware", "7.2-64570", fail=True)
        self.assertIn("网页公开目录与 SPK 元数据", error)
        self.assertFalse(other.exists())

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

    def test_pinned_unattended_checks_do_not_claim_admin_or_authorize_exchange(self):
        self.env.pop("SSPKS_DRILL_PASSWORD")
        report = self.create()
        root = self.archive / report["name"]
        source = root / "artifacts/synthetic.spk"
        opts = ("--backup", root, "--digest", report["manifestSha256"])
        self.assertEqual(self.command("verify", *opts), report)
        self.assertFalse(self.output.exists())
        self.command("verify", "--backup", root, "--digest", "", fail=True)
        self.command("rehearse", "--backup", root, "--digest", "0"*64, "--output", self.output, fail=True)
        self.command("rehearse", *opts, "--output", self.archive / "invalid", fail=True)
        result = self.command("rehearse", *opts, "--output", self.output)
        self.assertEqual(result["downloadsVerified"], 1)
        self.assertIs(result["offlineAdminVerified"], False)
        self.assertNotIn("mvc", result)
        self.assertFalse((self.output / "drill-result.json").exists())
        self.assertEqual(json.loads((self.output / "rehearsal-result.json").read_text()), result)
        self.command("rehearse", *opts, "--output", self.output, fail=True)
        source.write_bytes(b"!" * len(self.body))
        self.command("verify", *opts, fail=True)
        self.assertEqual((self.output / "artifacts/synthetic.spk").read_bytes(), self.body)

    def test_rollback_inventory_is_read_only_and_protects_references_and_incomplete_releases(self):
        backup = self.archive / self.create()["name"]
        manifest = json.loads((backup / "manifest.json").read_text())
        manifest["platformSha256"] = hashlib.sha256(b"saved").hexdigest()
        (backup / "manifest.json").write_text(json.dumps(manifest))
        digest = hashlib.sha256((backup / "manifest.json").read_bytes()).hexdigest()
        (backup / "manifest.sha256").write_text(digest + "\n")
        app = self.data.parent / "app"

        def make_release(path, value):
            path.mkdir(parents=True)
            (path / "platform.jar").write_text(value)
            (path / "revision").write_text(hashlib.sha1(value.encode()).hexdigest())

        def age(root, days):
            timestamp = time.time() - days * 86400
            for path in [*root.rglob("*"), root]:
                os.utime(path, (timestamp, timestamp))

        make_release(app / "runtime", "current")
        for name in ("newest", "recent", "unused", "active", "linked", "pinned", "broken", "backup"):
            folder = app / ("rollback." + name)
            value = {"active": "current", "backup": "saved"}.get(name, name)
            make_release(folder / "runtime", value)
            (folder / "web").mkdir()
            (folder / "web/index.html").write_text("html")
            age(folder, {"newest": 1, "recent": 5}.get(name, 60))
        (app / "rollback.broken/failed-runtime").mkdir()
        (app / "alias").symlink_to(app / "rollback.linked/web")
        (app / "rollback.unsafe").symlink_to(self.storage)
        (app / "unrelated").mkdir()
        systemd = app / "release.123456"
        make_release(systemd / "incoming", "saved")
        (systemd / "previous.jar").write_bytes(b"initial")
        (systemd / "previous-revision").write_text("a"*40)
        (systemd / "previous-web").mkdir()
        (systemd / "previous-web/index.html").write_text("html")
        age(systemd, 100)
        opts = ("rollback-preview", "--install", app, "--backup-root", self.archive,
                "--reference", app / "rollback.pinned/runtime/revision", "--protect-days", "3")
        before = sorted(app.rglob("*"))
        result = self.command(*opts)
        self.assertTrue(result["previewOnly"])
        rows = {row["directory"]: row for row in result["directories"]}
        self.assertEqual([name for name, row in rows.items() if row["decision"] == "REVIEW"], ["rollback.unused"])
        self.assertEqual(result["reviewBytes"], rows["rollback.unused"]["bytes"])
        self.assertIn("BACKUP", rows[systemd.name]["protectedBy"])
        self.assertNotIn("unrelated", rows)
        for name, reason in (("newest", "PROTECTION_PERIOD"), ("recent", "RECENT"), ("backup", "BACKUP"),
                             ("active", "CURRENT_RELEASE"), ("linked", "REFERENCE"), ("pinned", "REFERENCE"),
                             ("broken", "UNVERIFIED_RELEASE"), ("unsafe", "UNVERIFIED_RELEASE")):
            self.assertIn(reason, rows["rollback." + name]["protectedBy"])
        (backup / "manifest.sha256").write_text("0" * 64 + "\n")
        uncertain = self.command(*opts)
        self.assertTrue(uncertain["unverifiedBackups"])
        self.assertEqual(uncertain["reviewBytes"], 0)
        self.assertEqual(sorted(app.rglob("*")), before)
        self.command(*opts, "--keep", "0", fail=True)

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
        self.env["SPK_BUILD_DEPENDENCY_ARCHIVES"] = str(self.storage)
        self.assertEqual(self.create()["counts"]["dependencies"], 1)


if __name__ == "__main__":
    unittest.main()
