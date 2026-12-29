"""The worker must build evidence from trusted input, never from a project's own receipt."""
import hashlib
import io
import json
import os
from pathlib import Path
import sqlite3
import tarfile
import tempfile
import unittest
from tests import legacy_declarations
from unittest.mock import patch
from zipfile import ZipFile

from sspks.upgrade import sspks_upgrade_contract as gate


class UpgradeContractTest(unittest.TestCase):
    def setUp(self):
        legacy_declarations.install(self)
        directory = tempfile.TemporaryDirectory()
        self.addCleanup(directory.cleanup)
        self.root = Path(directory.name).resolve()
        self.contracts, self.script = gate.runtime()
        self.contract = self.contracts["bookorbit-native"]
        self.tools = gate.load_verifier(self.script, package=self.contract["package"])
        self.metadata = self.root / "metadata"
        self.metadata.mkdir()
        self.payload = self.root / "payload"
        self.payload.mkdir()
        (self.payload / "provenance").mkdir()
        self.meta = {"packageVersion": "3.13.0-10108", "sourceCommit": "a" * 40,
                     "applicationMigrationSha256": "b" * 64, "payloadInventorySha256": "c" * 64}
        self.meta_path = self.payload / self.contract["metadata"]
        self.receipt = self.payload / self.contract["receipt"]
        self.meta_path.write_text(json.dumps(self.meta))
        self.fixture = self.root / "test.spk"

    def test_runtime_contract_must_match_service(self):
        for name in ("native_probe.py", "verify_schema_upgrade.py"):
            (self.root / name).touch()
        (self.root / gate.CONTRACTS).write_text(json.dumps(self.contracts))
        with ZipFile(self.root / "platform.jar", "w") as jar:
            jar.writestr("BOOT-INF/classes/" + gate.CONTRACTS, "{}")
        with self.assertRaisesRegex(gate.UpgradeError, "版本不一致"):
            gate.runtime(self.root, installed=True)

    def test_unrelated_package_needs_no_database_or_docker(self):
        (self.metadata / "INFO").write_text('package="sample"\n')
        gate.prepare_upgrade(self.payload, self.metadata, self.root, {}, None)
        self.assertEqual(self.meta, json.loads(self.meta_path.read_bytes()))

    def test_unsupported_target_fails_before_running(self):
        (self.metadata / "INFO").write_text('package="bookorbit-native"\narch="arm64"\n')
        with self.assertRaisesRegex(gate.UpgradeError, "架构"):
            gate.prepare_upgrade(self.payload, self.metadata, self.root, {}, None)

    def test_explicit_read_only_published_baselines(self):
        with sqlite3.connect(self.root / "db") as db:
            db.execute("CREATE TABLE spk_artifacts(id,version,sha256,size_bytes,arch,package_id,state)")
            for version, target, state in [("1-0", "x86_64", "PUBLISHED"), ("1-1", "arm64", "PUBLISHED"),
                                           ("1-2", "x86_64", "APPROVED"), ("2-0", "x86_64", "PUBLISHED")]:
                db.execute("INSERT INTO spk_artifacts VALUES(?,?,?,?,?,?,?)",
                           ("test", version, "ab", 10, target, "demo", state))
        db.close()
        with patch.dict(os.environ, SPK_UPGRADE_DATABASE=str(self.root / "db"),
                        SPK_UPGRADE_ARTIFACTS=str(self.root)):
            self.assertEqual(list(gate.baselines(self.root / "absent", "demo", (2, 0), "x86_64")),
                             [(self.fixture, "1-0", "ab", 10, "x86_64")])

    def make_spk(self, name):
        data = io.BytesIO()
        with tarfile.open(fileobj=data, mode="w:gz") as archive:
            entry = tarfile.TarInfo(name)
            entry.size = 2
            archive.addfile(entry, io.BytesIO(b"ok"))
        with tarfile.open(self.fixture, "w:") as archive:
            entry = tarfile.TarInfo("package.tgz")
            entry.size = len(data.getvalue())
            data.seek(0)
            archive.addfile(entry, data)
        return hashlib.sha256(self.fixture.read_bytes()).hexdigest(), self.fixture.stat().st_size

    def test_archive_hash_checked_before_extracting(self):
        digest, size = self.make_spk("check")
        with self.assertRaisesRegex(gate.UpgradeError, "摘要"):
            gate.extract(self.fixture, self.payload, "0" * 64, size)
        self.assertFalse((self.payload / "check").exists())
        gate.extract(self.fixture, self.payload, digest, size)
        self.assertEqual((self.payload / "check").read_bytes(), b"ok")

    def test_archive_must_stay_in_staging_directory(self):
        with self.assertRaises(gate.UpgradeError):
            gate.extract(self.fixture, self.payload, *self.make_spk("../escape"))
        self.assertFalse((self.root / "escape").exists())

    def bind(self):
        return gate.bind_payload(self.payload, self.contract, self.tools,
                                 self.meta["packageVersion"], self.meta["sourceCommit"])

    def test_untrusted_receipt_discarded_and_final_inventory_regenerated(self):
        self.receipt.write_text("not evidence")
        self.meta_path.write_text(json.dumps(dict(self.meta, schemaUpgradeAcceptanceSha256="a" * 64)))
        (self.payload / "generated").write_text("menu")
        result = self.bind()
        self.assertFalse(self.receipt.exists())
        self.assertNotIn("schemaUpgradeAcceptanceSha256", result)
        inventory = self.payload / self.contract["inventory"]
        self.assertEqual(set(json.loads(inventory.read_bytes())["files"]), {"generated"})
        self.assertEqual(result["payloadInventorySha256"], hashlib.sha256(inventory.read_bytes()).hexdigest())

    def test_receipt_link_cannot_modify_external_file(self):
        self.receipt.symlink_to(self.meta_path)
        with self.assertRaisesRegex(gate.UpgradeError, "链接"):
            self.bind()
        self.assertTrue(self.receipt.is_symlink())

    def test_unrelated_commit_rejected(self):
        self.meta_path.write_text(json.dumps(dict(self.meta, sourceCommit="0" * 40)))
        with self.assertRaisesRegex(gate.UpgradeError, "提交"):
            self.bind()

    def test_missing_history_or_failed_check_cannot_bind_receipt(self):
        report = dict(self.meta, kind=self.contract["kind"], passed=True, postgresMajor=18,
                      allowedPreviousMigrationSha256=["old"], checks={k: True for k in self.contract["checks"]})
        output = self.root / "report.json"
        with patch.object(gate, "run_build_command"):
            def run():
                output.write_text(json.dumps(report))
                gate.verify(self.payload, self.contract, self.script, self.meta, {"old": self.root},
                            self.root, {}, None)

            report["checks"]["interruptedRetry"] = False
            with self.assertRaises(gate.UpgradeError):
                run()
            report["checks"]["interruptedRetry"] = True
            report["allowedPreviousMigrationSha256"] = ["different"]
            with self.assertRaises(gate.UpgradeError):
                run()
            self.assertFalse(self.receipt.exists())
            report["allowedPreviousMigrationSha256"] = ["old"]
            run()
        self.assertEqual(json.loads(self.meta_path.read_bytes())["schemaUpgradeAcceptanceSha256"],
                         hashlib.sha256(self.receipt.read_bytes()).hexdigest())
