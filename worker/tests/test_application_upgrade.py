"""Exercise package selection, isolation and rejection without running candidate code."""
from contextlib import nullcontext
import hashlib
import io
import os
from pathlib import Path
import sqlite3
import subprocess
import tarfile
import tempfile
from types import SimpleNamespace
import unittest
from tests import legacy_declarations
from unittest.mock import Mock, patch

from sspks.acceptance import runner as acceptance
from sspks.acceptance import sspks_app_probe as runner
from sspks.upgrade import sspks_upgrade_contract as gate


def add_file(archive, name, data, kind=tarfile.REGTYPE):
    item = tarfile.TarInfo(name)
    item.type = kind
    item.size = len(data)
    archive.addfile(item, io.BytesIO(data))


def build(path, version="1.11-2", name="qBittorrent", arch="x86_64", mode="RETAIN", bad=False):
    payload = io.BytesIO()
    with tarfile.open(fileobj=payload, mode="w:gz") as contents:
        add_file(contents, "sample", version.encode())
    with tarfile.open(path, "w:") as archive:
        add_file(archive, "package.tgz", payload.getvalue())
        add_file(archive, "INFO", f'package="{name}"\nversion="{version}"\narch="{arch}"\n'.encode())
        add_file(archive, "scripts/start-stop-status", b"#!/bin/sh\nexit 1\n")
        if mode:
            add_file(archive, "./scripts/sspks-upgrade", f"#\n# SSPKS-ACCEPTANCE-V1 {mode}\n".encode())
        if bad:
            add_file(archive, "scripts/bad", b"", tarfile.SYMTYPE)
    return hashlib.sha256(path.read_bytes()).hexdigest()


class ApplicationUpgradeTest(unittest.TestCase):
    def test_read_only_bind_roots_under_private_scratch_are_traversable(self):
        digest = build(self.artifact, name="custom-test")
        target = self.root / "fixture"
        target.mkdir(mode=0o700)
        gate.extract(self.artifact, target / "payload", digest, self.artifact.stat().st_size,
                     expected=("custom-test", "1.11-2", "x86_64"))
        self.assertEqual(target.stat().st_mode & 0o077, 0)
        for directory in ("payload", "scripts"):
            self.assertEqual((target / directory).stat().st_mode & 0o007, 5)

    def setUp(self):
        legacy_declarations.install(self)
        tmp = tempfile.TemporaryDirectory()
        self.addCleanup(tmp.cleanup)
        self.root = Path(tmp.name).resolve()
        self.artifact = self.root / "new.spk"
        self.db = sqlite3.connect(self.root / "test.db")
        self.db.execute("CREATE TABLE spk_artifacts(id,version,sha256,size_bytes,arch,package_id,state)")
        self.addCleanup(self.db.close)
        env = patch.dict(os.environ, SPK_UPGRADE_DATABASE=str(self.root / "test.db"),
                         SPK_UPGRADE_ARTIFACTS=str(self.root))
        env.start()
        self.addCleanup(env.stop)
        cmd = patch.object(gate, "run_build_command")
        self.invoke = cmd.start()
        self.addCleanup(cmd.stop)
        build(self.artifact)

    def baseline(self, version, state="PUBLISHED", arch="x86_64", name="qBittorrent"):
        ident = version.replace(".", "_")
        path = self.root / (ident + ".spk")
        digest = build(path, version, arch=arch, name=name)
        self.db.execute("INSERT INTO spk_artifacts VALUES (?,?,?,?,?,?,?)",
                        (ident, version, digest, path.stat().st_size, arch, name, state))
        self.db.commit()
        return path

    def verify(self):
        return gate.prepare_finished_upgrade(self.artifact, {}, None)

    def test_newest_lower_published_version_selected_numerically(self):
        self.baseline("1.9-2")
        self.baseline("1.10-1")
        self.baseline("1.10-2", "WITHDRAWN")
        self.baseline("1.10-3", arch="arm64")
        self.baseline("1.10-4", name="MoviePilot")
        self.baseline("1.11-2")
        self.baseline("1.11-3")

        def check(cmd, *args, **kwargs):
            self.assertEqual(Path(cmd[2]), gate.INSTALL_DIR / "sspks/acceptance/sspks_app_probe.py")
            arg = lambda key: cmd[cmd.index(key) + 1]
            self.assertEqual((Path(arg("--previous")) / "sample").read_text(), "1.10-1")
            self.assertEqual((Path(arg("--target")) / "sample").read_text(), "1.11-2")
            self.assertEqual(arg("--cleanup"), "0")
            self.assertTrue((Path(arg("--previous-scripts")) / "start-stop-status").is_file())

        self.invoke.side_effect = check
        self.assertEqual(self.verify(), "SSPKS_UPGRADE_CROSS")
        self.invoke.assert_called_once()
        self.assertFalse(list(self.root.glob("application-upgrade-*")))

    def test_versions_match_dsm_numeric_order_and_reject_ambiguous_baselines(self):
        self.assertEqual(gate.version_key("1.2"), gate.version_key("1_2-0"))
        self.assertGreater(gate.version_key("1.10"), gate.version_key("1.9-10"))
        self.baseline("bad")
        with self.assertRaisesRegex(gate.UpgradeError, "无法比较"):
            self.verify()
        self.invoke.assert_not_called()

    def test_first_release_runs_same_version_and_records_scope(self):
        build(self.artifact, mode="CLEANUP")
        self.assertEqual(self.verify(), "SSPKS_UPGRADE_REPLAY")
        cmd = self.invoke.call_args.args[0]
        self.assertEqual(cmd[cmd.index("--cleanup") + 1], "1")
        self.assertEqual(cmd[cmd.index("--previous") + 1], cmd[cmd.index("--target") + 1])
        self.assertIn("未验证跨版本升级", (self.root / "validate-spk.log").read_text())

    def test_corrupt_baseline_never_falls_back_to_replay(self):
        path = self.baseline("1.10-2")
        build(path, "1.10-3")
        with self.assertRaisesRegex(gate.UpgradeError, "摘要"):
            self.verify()
        self.invoke.assert_not_called()

    def test_compatible_baselines_use_the_original_verified_arch(self):
        for old, new in (("noarch", "x86_64"), ("x86_64 geminilake", "x86_64"),
                         ("geminilake x86_64", "geminilake x86_64"), ("x86_64", "geminilake")):
            with self.subTest(old=old, new=new):
                self.db.execute("DELETE FROM spk_artifacts")
                self.baseline("1.10-1", arch=old)
                build(self.artifact, arch=new)
                self.assertEqual(self.verify(), "SSPKS_UPGRADE_CROSS")

    def test_baseline_must_still_match_its_own_catalog_arch(self):
        self.baseline("1.10-1", arch="x86_64")
        self.db.execute("UPDATE spk_artifacts SET arch='noarch'")
        self.db.commit()
        with self.assertRaisesRegex(gate.UpgradeError, "记录不一致"):
            self.verify()
        self.invoke.assert_not_called()

    def test_generic_replay_respects_chip_specific_arch_and_arm_aliases(self):
        self.baseline("1.10-1", name="another-service", arch="armv8")
        self.baseline("1.10-2", name="another-service", arch="rtd1296")
        self.baseline("1.10-3", name="another-service", arch="x86_64")
        row = acceptance.previous_candidate("another-service", "1.11-2", "rtd1619b")
        self.assertEqual(row.arch, "armv8")
        self.assertEqual(row.version, "1.10-1")
        self.assertIsNone(acceptance.previous_candidate("unused", "1.11-2", "armv8"))

    def test_baseline_info_checked_even_when_digest_matches(self):
        self.baseline("1.10-2")
        self.db.execute("UPDATE spk_artifacts SET version='1.10-3'")
        self.db.commit()
        with self.assertRaisesRegex(gate.UpgradeError, "记录不一致"):
            self.verify()
        self.invoke.assert_not_called()

    def test_missing_store_is_not_a_first_release(self):
        with patch.dict(os.environ, SPK_UPGRADE_DATABASE=str(self.root / "missing")):
            with self.assertRaises(gate.UpgradeError):
                self.verify()
        self.invoke.assert_not_called()
        self.assertFalse((self.root / "missing").exists())

    def test_unrelated_spk_has_no_container_requirement(self):
        build(self.artifact, name="Other", mode=None)
        self.assertIsNone(self.verify())
        self.invoke.assert_not_called()

    def test_rejects_unverified_scripts_or_architecture(self):
        for options in (dict(bad=True), dict(mode=None), dict(arch="aarch64")):
            with self.subTest(**options), self.assertRaises(gate.UpgradeError):
                build(self.artifact, **options)
                self.verify()
        self.invoke.assert_not_called()

    def test_probe_failure_blocks_delivery_and_keeps_original_spk(self):
        old = self.baseline("1.10-2")
        self.invoke.side_effect = subprocess.CalledProcessError(1, "probe")
        with self.assertRaisesRegex(gate.UpgradeError, "阻止交付"):
            self.verify()
        self.assertTrue(old.is_file())
        self.assertFalse(list(self.root.glob("application-upgrade-*")))

    def test_finished_package_must_match_verified_digest_and_id(self):
        digest = build(self.artifact, name="postgresql18", version="18.6-10021", mode=None)
        self.assertIsNone(self.verify())
        self.invoke.assert_not_called()
        with patch.object(runner, "run") as run:
            with tempfile.TemporaryDirectory() as work, self.assertRaisesRegex(gate.UpgradeError, "摘要"):
                acceptance.inspect(self.artifact, "0" * 64, {}, Path(work))
            run.assert_not_called()
            with tempfile.TemporaryDirectory() as work:
                result = acceptance.inspect(self.artifact, digest, {}, Path(work))
            self.assertEqual((result["scope"], result["status"]), ("REPLAY", "PASSED"))
            run.assert_called_once()

    def test_untrusted_output_cannot_mark_the_run_successful(self):
        args = SimpleNamespace(package="qBittorrent", previous=self.root, target=self.root,
                               previous_scripts=self.root, target_scripts=self.root, version="1-1", cleanup="1")
        host = Mock()
        host.container.return_value = nullcontext("test")
        host.docker.return_value = "passed\nnot-a-result"
        with self.assertRaisesRegex(ValueError, "application-check"):
            runner.run(host, args, self.root)
        flags = host.container.call_args.args
        self.assertEqual(flags[flags.index("--network") + 1], "none")
        self.assertNotEqual(flags[flags.index("--user") + 1].split(":")[0], "0")
        self.assertTrue(all(flags[i + 1].endswith(",readonly") for i, flag in enumerate(flags) if flag == "--mount"))
        host.verify_image.assert_called_once_with(runner.RUNNER, platform="linux/amd64")


if __name__ == "__main__":
    unittest.main()
