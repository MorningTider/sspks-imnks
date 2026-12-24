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
            self.assertFalse(upgrade.ready("1", policy))
            client.return_value.getresponse.return_value.status = 204
            self.assertTrue(upgrade.ready("1", policy))
            client.assert_called_with("127.0.0.1", 8103, timeout=2)
            client.return_value.request.assert_called_with("GET", "/status")

    def test_script_directory_snapshot_from_json_marker(self):
        spec = {"pointer": "snapshot.json", "pointerField": "copy.path",
                "parent": "copies", "requiredEntries": ["service.json"]}
        self.install("NewService", policy={"paths": [], "rules": {"scriptBackup": spec}})
        folder = self.state / "copies"
        manual = folder / "manual"
        manual.mkdir(parents=True)
        (manual / "service.json").touch()
        script = self.scripts / "sspks-original-preupgrade"
        script.write_text('#!/bin/sh\nset -e\ncd "$SYNOPKG_PKGVAR"\nmkdir copies/new\n'
                          'touch copies/new/service.json\n'
                          'echo \'{"copy":{"path":"copies/new"}}\' > snapshot.json\n')
        self.assertEqual(self.run_hook("preupgrade"), 0)
        self.assertEqual(self.run_hook("postupgrade", fail=""), 8)
        self.assertFalse((self.state / upgrade.PENDING).exists())
        self.assertEqual(self.run_hook("postupgrade"), 0)
        self.assertEqual(self.run_hook("start-stop-status", "start", "start"), 8)
        self.assertEqual(self.run_hook("start-stop-status", "status"), 0)
        self.assertTrue((folder / "new").exists())
        self.assertEqual(self.run_hook("start-stop-status", "start"), 0)
        self.assertFalse((folder / "new").exists())
        self.assertTrue((manual / "service.json").exists())
        self.assertFalse((self.state / "snapshot.json").exists())

    def test_script_pointer_retains_existing_or_replaced_content(self):
        spec = {"pointer": ".last", "requiredEntries": ["config"], "optionalEntries": ["extensions"]}
        user = self.state / "manual"
        (user / "config").mkdir(parents=True)
        marker = self.state / ".last"
        upgrade.track_script(self.state, "1", spec, True)
        marker.write_text("./manual")
        upgrade.track_script(self.state, "1", spec, False)
        upgrade.retire_script(self.state, "1", spec)
        self.assertTrue(user.exists())
        upgrade.track_script(self.state, "2", spec, True)
        copy = self.state / "new"
        (copy / "config").mkdir(parents=True)
        marker.write_text("./new")
        upgrade.track_script(self.state, "2", spec, False)
        (copy / "config/link").symlink_to(user)
        with self.assertRaises(ValueError):
            upgrade.retire_script(self.state, "2", spec)
        self.assertTrue(user.exists())
        self.assertTrue(copy.exists())
        marker.write_text("../manual")
        with self.assertRaises(ValueError):
            upgrade.retire_script(self.state, "2", spec)

    def test_new_files_nested_in_script_copy_are_preserved(self):
        spec = {"pointer": ".last", "requiredEntries": ["settings"]}
        upgrade.track_script(self.state, "3", spec, True)
        nested = self.state / "snapshot/settings/nested"
        nested.mkdir(parents=True)
        (self.state / ".last").write_text("snapshot")
        upgrade.track_script(self.state, "3", spec, False)
        changed = nested / "extra.txt"
        changed.write_text("keep")
        with self.assertRaisesRegex(ValueError, "内容已变化"):
            upgrade.retire_script(self.state, "3", spec)
        self.assertEqual(changed.read_text(), "keep")

    def test_same_policy_generates_same_helper_for_unrelated_ids(self):
        policy = {"paths": ["settings"], "rules": {"checkPorts": [7821]}}
        self.install("Client-One", policy=policy)
        helper = (self.scripts / "sspks-upgrade").read_bytes()
        for package in ("org.example.Service", "Other_Name"):
            with tempfile.TemporaryDirectory() as directory:
                metadata = Path(directory)
                scripts = metadata / "scripts"
                scripts.mkdir()
                (metadata / "INFO").write_text(f'package="{package}"\nversion="9.4-8"\n')
                (scripts / "start-stop-status").touch()
                upgrade.install_hooks(metadata, True, policy)
                self.assertEqual(helper, (scripts / "sspks-upgrade").read_bytes())
                self.assertIn(package, (scripts / "preupgrade").read_text())

    def test_script_archive_requires_matching_new_contents(self):
        spec = {"archive": "snapshot.tar", "requiredEntries": ["profile", "key"]}
        path = self.state / spec["archive"]
        upgrade.track_script(self.state, "3", spec, True)
        with tarfile.open(path, "w") as archive:
            for name in spec["requiredEntries"]:
                (self.state / name).touch()
                archive.add(self.state / name, arcname=name)
        upgrade.track_script(self.state, "3", spec, False)
        upgrade.track_script(self.state, "4", spec, True)
        upgrade.track_script(self.state, "4", spec, False)
        upgrade.retire_script(self.state, "4", spec)
        self.assertTrue(path.exists())
        upgrade.retire_script(self.state, "3", spec)
        self.assertFalse(path.exists())
        self.assertTrue((self.state / "key").exists())

    def test_offline_archive_optional_paths_and_wrong_revision(self):
        policy = {"paths": ["config", "data"], "rules": {"optionalPaths": ["extras"]}}
        for name in policy["paths"]:
            (self.state / name).mkdir()
        (self.state / "data/library.db").write_bytes(b"database")
        with patch.object(upgrade, "POLICY", policy):
            upgrade.lifecycle(self.state, "FreshProject", "4.0-4", True, "preupgrade")
            archive, = (self.state / upgrade.MANAGED).glob("*.tar")
            with tarfile.open(archive) as source:
                self.assertEqual(source.extractfile("data/library.db").read(), b"database")
            upgrade.lifecycle(self.state, "FreshProject", "4.0-4", True, "postupgrade")
            with patch.object(upgrade, "ready", return_value=True):
                upgrade.lifecycle(self.state, "FreshProject", "4.0-3", True, "check")
                self.assertTrue(archive.exists())
                upgrade.lifecycle(self.state, "FreshProject", "4.0-4", True, "check")
            self.assertFalse(archive.exists())
            self.assertTrue((self.state / "data/library.db").exists())

    def test_readiness_checks_configured_version_and_port(self):
        policy = {"paths": ["conf"], "healthPort": 9200, "healthPath": "/v",
                  "rules": {"usePackagePort": True, "versionField": "app.release",
                            "versionMode": "APPLICATION", "healthStatuses": "200,204"}}
        with patch("subprocess.call", return_value=0), patch("http.client.HTTPConnection") as client, \
                patch.dict(os.environ, {"SYNOPKG_PKGPORT": "7010"}):
            response = client.return_value.getresponse.return_value
            response.status = 200
            response.read.return_value = b'{"app":{"release":"1.2"}}'
            self.assertTrue(upgrade.ready("1.2-8", policy))
            self.assertFalse(upgrade.ready("1.3-8", policy))
            client.assert_called_with("127.0.0.1", 7010, timeout=2)
            response.status = 401
            self.assertFalse(upgrade.ready("1.2-8", policy))
            policy["rules"] = {"healthStatuses": "200-399,401,403"}
            self.assertTrue(upgrade.ready("1.2-8", policy))
            client.assert_called_with("127.0.0.1", 9200, timeout=2)

    def test_port_and_conflict_rules(self):
        with patch.object(Path, "exists", return_value=True), patch.object(
                Path, "read_text", return_value="header\n0: 00000000:1388 00000000:0000 0A\n"):
            with self.assertRaisesRegex(ValueError, "5000"):
                upgrade.preflight(self.state, {"checkPorts": [5000]})
            upgrade.preflight(self.state, {"checkPorts": [5001]})
            with self.assertRaisesRegex(ValueError, "Another"):
                upgrade.preflight(self.state, {"conflictPackages": ["Another"]})
            (self.state / "done").touch()
            upgrade.preflight(self.state, {"conflictPackages": ["Another"], "migrationMarker": "done"})

    def test_invalid_extended_rules(self):
        for rules in ({"checkPorts": [False]}, {"conflictPackages": ["../bad"]},
                      {"optionalPaths": ["config"]}, {"healthStatuses": "200"}, {"attempts": -1},
                      {"scriptBackup": {"pointer": "../ptr", "requiredEntries": ["data"]}},
                      {"scriptBackup": {"archive": "data.tar", "requiredEntries": ["../key"]}},
                      {"custom": "invalid"}):
            with self.assertRaises(ValueError):
                upgrade.validate_policy({"paths": ["config"], "rules": rules})

    def test_unconfigured_package_and_legacy_switch(self):
        self.install("Other", enabled=None)
        self.assertFalse((self.scripts / "sspks-upgrade").exists())
        for enabled in (True, False):
            with self.assertRaisesRegex(ValueError, "缺少升级策略"):
                self.install("Other", enabled=enabled)

    def test_packaged_hooks_are_executable_and_pass_metadata_checks(self):
        import sys
        from sspks_package import validate_spk
        with tempfile.TemporaryDirectory() as out:
            payload = Path(out) / "app"
            payload.mkdir()
            (payload / "info").write_text("sample")
            self.install("DemoService", policy={"paths": ["files"], "rules": {"checkPorts": [4444]}})
            target = Path(out) / "test.spk"
            subprocess.run([sys.executable, str(Path(__file__).with_name("package-spk.py")),
                            str(payload), str(self.root), str(target)], check=True)
            validate_spk(target, self.root)
            with tarfile.open(target) as package:
                for script in ("preinst", "preupgrade", "postupgrade", "start-stop-status"):
                    content = package.extractfile("scripts/" + script).read()
                    self.assertIn(b"sspks-upgrade", content)
                    subprocess.run(["/bin/sh", "-n"], input=content, check=True)
