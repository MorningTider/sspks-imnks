import json
import os
from pathlib import Path
import subprocess
import tarfile
import tempfile
import unittest
from unittest.mock import patch

import sspks_upgrade as upgrade


class UpgradeTest(unittest.TestCase):
    def setUp(self):
        temporary = tempfile.TemporaryDirectory()
        self.addCleanup(temporary.cleanup)
        self.root = Path(temporary.name)
        self.scripts = self.root / "scripts"
        self.scripts.mkdir()
        self.state = self.root / "var"
        self.state.mkdir()

    def install(self, package, enabled=True, policy=None):
        (self.root / "INFO").write_text('package="' + package + '"\nversion="1.2-3"\n')
        for name in ("preupgrade", "postupgrade", "start-stop-status"):
            script = self.scripts / name
            script.write_text('#!/bin/sh\n[ "$FAIL" != "$1" ] || exit 8\nexit 0\n')
            script.chmod(0o755)
        upgrade.install_hooks(self.root, enabled, policy)

    def run_hook(self, name, action="", fail="never"):
        result = subprocess.run([str(self.scripts / name), action],
                                env=dict(os.environ, SYNOPKG_PKGVAR=str(self.state), FAIL=fail))
        return result.returncode

    def test_standard_policy_for_arbitrary_package(self):
        self.install("CustomService", policy={"paths": ["config", "data/*.db"]})
        for name in ("config", "data"):
            (self.state / name).mkdir()
        for name in ("config/file", "data/state.db", "data/log"):
            (self.state / name).write_text("value")
        self.assertEqual(self.run_hook("preupgrade"), 0)
        folder = self.state / upgrade.MANAGED
        backup, = folder.glob("*.tar")
        with tarfile.open(backup) as archive:
            self.assertEqual(archive.getnames(), ["config", "config/file", "data/state.db"])
        manual = folder / "manual.tar"
        manual.touch()
        self.assertEqual(self.run_hook("postupgrade"), 0)
        self.assertEqual(self.run_hook("start-stop-status", "start", "start"), 8)
        self.assertTrue(backup.exists())
        self.assertEqual(self.run_hook("start-stop-status", "start"), 0)
        self.assertFalse(backup.exists())
        self.assertTrue(manual.exists())
        self.assertTrue((self.state / "data/state.db").exists())

    def test_standard_policy_retains_backups_when_disabled_or_snapshot_incomplete(self):
        self.install("Reader", enabled=False, policy={"paths": ["config"]})
        config = self.state / "config"
        config.mkdir()
        (config / "outside").symlink_to(self.root)
        with self.assertRaises(ValueError):
            upgrade.managed_snapshot(self.state, "Reader", {"paths": ["config"]})
        folder = self.state / upgrade.MANAGED
        self.assertEqual(list(folder.iterdir()), [])
        (config / "outside").unlink()
        self.assertEqual(self.run_hook("preupgrade"), 0)
        self.assertEqual(self.run_hook("postupgrade"), 0)
        self.assertEqual(self.run_hook("start-stop-status", "start"), 0)
        self.assertEqual(len(list(folder.glob("Reader-*.tar"))), 1)

    def test_policy_guards_and_http_check(self):
        for pattern in ("/var", "..", "data/../x", "*.db/*", "data/*", ".sspks-snapshots"):
            with self.assertRaises(ValueError):
                upgrade.validate_policy({"paths": [pattern]})
        (self.state / "link").symlink_to(self.root)
        with self.assertRaises(ValueError):
            upgrade.snapshot_paths(self.state, ["link/scripts"])
        policy = {"paths": ["data"], "healthPort": 8103, "healthPath": "/status"}
        with patch.object(upgrade, "POLICY", policy), patch("subprocess.call", return_value=0), \
                patch("http.client.HTTPConnection") as client:
            client.return_value.getresponse.return_value.status = 503
            self.assertFalse(upgrade.ready("Any", "1"))
            client.return_value.getresponse.return_value.status = 204
            self.assertTrue(upgrade.ready("Any", "1"))
            client.assert_called_with("127.0.0.1", 8103, timeout=2)
            client.return_value.request.assert_called_with("GET", "/status")

    def test_hooks_preserve_data_until_success(self):
        self.install("bookorbit-native")
        base = self.state / "backups"
        old = base / "20261222T090000123456Z"
        old.mkdir(parents=True)
        (old / "service.json").write_text("{}")
        (self.state / "upgrade-guard.json").write_text(json.dumps({"configurationBackup": str(old)}))
        (base / "20261222T090001123456Z").symlink_to(old)
        (base / "manual").mkdir()
        (base / "manual/service.json").touch()
        self.assertEqual(self.run_hook("start-stop-status", "start"), 0)
        self.assertEqual(self.run_hook("preupgrade"), 0)
        self.assertEqual(self.run_hook("postupgrade", fail=""), 8)
        self.assertFalse((self.state / upgrade.PENDING).exists())
        self.assertEqual(self.run_hook("postupgrade"), 0)
        self.assertEqual(self.run_hook("start-stop-status", "start", "start"), 8)
        self.assertEqual(self.run_hook("start-stop-status", "status"), 0)
        self.assertTrue(old.exists())
        self.assertEqual(self.run_hook("start-stop-status", "start"), 0)
        self.assertFalse(old.exists())
        self.assertTrue((base / "manual/service.json").exists())
        self.assertTrue((base / "20261222T090001123456Z").is_symlink())

    def test_offline_archive_and_wrong_revision(self):
        for name in ("config", "data", "plugins"):
            (self.state / name).mkdir()
        (self.state / "data/library.db").write_bytes(b"database")
        with patch.object(upgrade, "preflight_emby"):
            upgrade.lifecycle(self.state, "EmbyServerSSPKS", "4.10.3.0-4", True, "preupgrade")
        archive, = self.state.glob("*.tar")
        with tarfile.open(archive) as source:
            self.assertEqual(source.extractfile("data/library.db").read(), b"database")
        upgrade.lifecycle(self.state, "EmbyServerSSPKS", "4.10.3.0-4", True, "postupgrade")
        with patch.object(upgrade, "ready", return_value=True):
            upgrade.lifecycle(self.state, "EmbyServerSSPKS", "4.10.3.0-3", True, "check")
            self.assertTrue(archive.exists())
            upgrade.lifecycle(self.state, "EmbyServerSSPKS", "4.10.3.0-4", True, "check")
        self.assertFalse(archive.exists())
        self.assertTrue((self.state / "data/library.db").exists())

    def test_moviepilot_and_disabled(self):
        (self.state / ".moviepilot-upgrade").write_text("./before-upgrade.abcd1234\n")
        snapshot = self.state / "before-upgrade.abcd1234"
        (snapshot / "config").mkdir(parents=True)
        (snapshot / "plugins").mkdir()
        user = self.state / "config/backups"
        user.mkdir(parents=True)
        (snapshot / "plugins/link").symlink_to(user)
        upgrade.lifecycle(self.state, "MoviePilot", "3.3.8-1", False, "postupgrade")
        self.assertFalse((self.state / upgrade.PENDING).exists())
        upgrade.retire(self.state, "MoviePilot")
        self.assertFalse(snapshot.exists())
        self.assertTrue(user.exists())

    def test_siyuan_backup(self):
        with tarfile.open(self.state / "preupgrade.tar", "w") as archive:
            for name in ("home", "workspace", "access-code"):
                (self.state / name).touch()
                archive.add(self.state / name, arcname=name)
        upgrade.retire(self.state, "siyuan-native")
        self.assertFalse((self.state / "preupgrade.tar").exists())
        self.assertTrue((self.state / "access-code").exists())

    def test_port_conflict(self):
        with patch.object(Path, "exists", return_value=True), patch.object(
                Path, "read_text", return_value="header\n0: 00000000:1FA0 00000000:0000 0A\n"):
            with self.assertRaisesRegex(ValueError, "8096"):
                upgrade.preflight_emby(self.state)

    def test_other_package_unchanged(self):
        self.install("Other")
        self.assertFalse((self.scripts / "sspks-upgrade").exists())

    def test_packaged_hooks_are_executable_and_pass_metadata_checks(self):
        import sys
        from sspks_package import validate_spk
        with tempfile.TemporaryDirectory() as out:
            payload = Path(out) / "app"
            payload.mkdir()
            (payload / "info").write_text("sample")
            self.install("EmbyServerSSPKS")
            target = Path(out) / "test.spk"
            subprocess.run([sys.executable, str(Path(__file__).with_name("package-spk.py")),
                            str(payload), str(self.root), str(target)], check=True)
            validate_spk(target, self.root)
            with tarfile.open(target) as package:
                for script in ("preinst", "preupgrade", "postupgrade", "start-stop-status"):
                    content = package.extractfile("scripts/" + script).read()
                    self.assertIn(b"sspks-upgrade", content)
                    subprocess.run(["/bin/sh", "-n"], input=content, check=True)
