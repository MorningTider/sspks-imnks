import json
import os
from pathlib import Path
import subprocess
import tarfile
import tempfile
import unittest
from unittest.mock import patch

from sspks.upgrade import sspks_upgrade as upgrade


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
            upgrade.managed_snapshot(self.state, "Reader", {"paths": ["config"]}, "1.2-3")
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

    def test_lifecycle_requires_scoped_paths_and_recognized_options(self):
        for config in ({"minimumFreeMiB": True}, {"minimumFreeMiB": 0}, {"minimumVersion": "current"},
                       {"persistentPaths": ["../data"]}, {"persistentPaths": ["dir/*.db"]},
                       {"persistentPaths": [".sspks-snapshots"]}, {"verifyStart": "yes"},
                       {"verifyStop": True, "other": True}, {"verifyStart": False},
                       {"protectUninstall": True}, {"allowRestore": True}):
            with self.subTest(config=config), self.assertRaises(ValueError):
                upgrade.validate_policy({"paths": [], "rules": {"lifecycle": config}})

    def test_preflight_uses_target_volume_and_requires_recognized_upgrade_path(self):
        rules = {"lifecycle": {"minimumFreeMiB": 16, "minimumVersion": "1.10-1"}}
        with patch("shutil.disk_usage") as usage, patch.dict(os.environ, {"SYNOPKG_PKGDEST_VOL": str(self.state)}):
            usage.return_value.free = 16 * 1024 * 1024 - 1
            with self.assertRaisesRegex(ValueError, "16 MiB"):
                upgrade.preflight(self.state / "new", rules)
            usage.assert_called_once_with(self.state)
            usage.return_value.free += 1
            upgrade.preflight(self.state / "new", rules)
            for old in ("", "1.9-2", "unknown"):
                os.environ["SYNOPKG_OLD_PKGVER"] = old
                with self.assertRaises(ValueError):
                    upgrade.preflight(self.state, rules, True)
            for old in ("1.10-1", "1.10.1-0", "2.0-1"):
                os.environ["SYNOPKG_OLD_PKGVER"] = old
                upgrade.preflight(self.state, rules, True)

    def test_manage_data_directories_preserves_original_install_and_uninstall_scripts(self):
        for name in ("postinst", "preuninst"):
            path = self.scripts / name
            path.write_text('#!/bin/sh\necho original >> "$SYNOPKG_PKGVAR/' + name + '"\n')
            path.chmod(0o755)
        self.install("Service", policy={"paths": [], "rules": {
            "lifecycle": {"persistentPaths": ["data/settings"], "protectUninstall": True}}})
        data = self.state / "data/settings"
        self.assertNotEqual(self.run_hook("preupgrade"), 0)
        with patch.dict(os.environ, {"SYNOPKG_PKG_STATUS": "INSTALL"}):
            self.assertEqual(self.run_hook("postinst"), 0)
        self.assertEqual((self.state / "postinst").read_text(), "original\n")
        self.assertTrue(data.is_dir())
        (data / "config").write_text("kept")
        self.assertEqual(self.run_hook("preupgrade"), 0)
        with patch.dict(os.environ, {"SYNOPKG_PKG_STATUS": "UNINSTALL"}):
            self.assertNotEqual(self.run_hook("preuninst"), 0)
        self.assertFalse((self.state / "preuninst").exists())
        with patch.dict(os.environ, {"SYNOPKG_PKG_STATUS": "UPGRADE"}):
            self.assertEqual(self.run_hook("preuninst"), 0)
            self.assertEqual((self.state / "preuninst").read_text(), "original\n")
            data.rename(self.state / "saved")
            self.assertEqual(self.run_hook("postinst"), 0)
            self.assertNotEqual(self.run_hook("postupgrade"), 0)
        data.symlink_to(self.state / "saved")
        self.assertNotEqual(self.run_hook("preupgrade"), 0)
        self.assertNotEqual(self.run_hook("postinst"), 0)
        self.assertEqual((self.state / "saved/config").read_text(), "kept")

    def test_snapshot_requires_confirmed_stop_and_restores_nested_directory(self):
        path = "persist/data"
        self.install("FreshService", enabled=False, policy={"paths": [path], "rules": {
            "attempts": 1, "lifecycle": {"persistentPaths": [path], "verifyStart": True,
                                          "verifyStop": True, "allowRestore": True}}})
        service = self.scripts / "sspks-original-start-stop-status"
        service.write_text('#!/bin/sh\nif [ "$1" = status ]; then exit "$FAIL"; fi\n')
        self.assertEqual(self.run_hook("postinst"), 0)
        sample = self.state / path / "artifact"
        sample.write_text("before")
        for status in ("0", "4"):
            self.assertNotEqual(self.run_hook("preupgrade", fail=status), 0)
        store = self.state / upgrade.MANAGED
        self.assertFalse(list(store.glob("*.tar")))
        self.assertEqual(self.run_hook("preupgrade", fail="3"), 0)
        sample.write_text("after")
        self.assertEqual(self.run_hook("postupgrade"), 0)
        self.assertEqual(self.run_hook("start-stop-status", "start", "0"), 0)
        backup, = store.glob("*.tar")
        self.assertEqual(self.run_hook("sspks-restore", backup.name), 0)
        isolated, = store.glob("restore-*")
        self.assertEqual((isolated / path / "artifact").read_text(), "before")
        self.assertEqual(sample.read_text(), "after")

    def test_explicit_start_stop_checks_continue_when_cleanup_disabled(self):
        self.install("Service", enabled=False, policy={"paths": [], "rules": {
            "attempts": 1, "lifecycle": {"verifyStart": True, "verifyStop": True}}})
        original = self.scripts / "sspks-original-start-stop-status"
        original.write_text('#!/bin/sh\nif [ "$1" = status ]; then exit "$FAIL"; fi\n')
        self.assertNotEqual(self.run_hook("start-stop-status", "start", "3"), 0)
        self.assertEqual(self.run_hook("start-stop-status", "start", "0"), 0)
        self.assertEqual(self.run_hook("start-stop-status", "stop", "3"), 0)
        self.assertNotEqual(self.run_hook("start-stop-status", "stop", "4"), 0)
        self.assertEqual(self.run_hook("start-stop-status", "status", "3"), 3)

    def test_isolated_restore_verifies_manifest_and_leaves_live_data_intact(self):
        policy = {"paths": ["data"], "rules": {"lifecycle": {"allowRestore": True}}}
        self.install("Bridge", enabled=False, policy=policy)
        folder = self.state / upgrade.MANAGED
        data = self.state / "data"
        data.mkdir()
        (data / "db").write_bytes(b"first")
        os.link(data / "db", data / "copy")
        self.assertEqual(self.run_hook("preupgrade"), 0)
        archive, = folder.glob("*.tar")
        (data / "db").write_bytes(b"second")
        self.assertEqual(self.run_hook("sspks-restore", archive.name), 0)
        restored, = folder.glob("restore-*")
        self.assertEqual((restored / "data/db").read_bytes(), b"first")
        self.assertEqual((restored / "data/copy").read_bytes(), b"first")
        self.assertEqual((data / "db").read_bytes(), b"second")
        self.assertTrue(archive.exists())
        with self.assertRaises(ValueError):
            upgrade.restore_snapshot(self.state, "Bridge", "../" + archive.name)
        with self.assertRaises(ValueError):
            upgrade.restore_snapshot(self.state, "Other", archive.name)
        manifest = archive.with_suffix(".json")
        record = json.loads(manifest.read_text())
        record["sha256"] = "0" * 64
        manifest.write_text(json.dumps(record))
        with self.assertRaisesRegex(ValueError, "摘要"):
            upgrade.restore_snapshot(self.state, "Bridge", archive.name)
        self.assertEqual(list(folder.glob("restore-*")), [restored])

    def test_isolated_restore_rejects_links_and_traversal(self):
        for name, kind in (("../outside", tarfile.REGTYPE), ("/escape", tarfile.REGTYPE),
                           ("link", tarfile.SYMTYPE), ("hardlink", tarfile.LNKTYPE)):
            path = self.root / "test.tar"
            with tarfile.open(path, "w") as archive:
                member = tarfile.TarInfo(name)
                member.type = kind
                member.linkname = "../other"
                archive.addfile(member)
            with path.open("rb") as source, self.assertRaises(ValueError):
                upgrade.unpack_snapshot(source, self.state)
        self.assertFalse((self.root / "outside").exists())
        self.assertEqual(list(self.state.iterdir()), [])

    def test_failed_check_retries_only_for_matching_and_unchanged_managed_snapshots(self):
        policy = {"paths": ["data"], "rules": {"attempts": 1, "lifecycle": {"verifyStart": True}}}
        (self.state / "data").mkdir()
        folder = self.state / upgrade.MANAGED
        with patch.object(upgrade, "POLICY", policy), patch.object(upgrade, "ready", return_value=False) as ready:
            upgrade.lifecycle(self.state, "Service", "1.0", True, "preupgrade")
            previous, = folder.glob("*.tar")
            manual = folder / ("Service-" + "a"*24 + ".tar")
            manual.touch()
            upgrade.lifecycle(self.state, "Service", "2.0", False, "preupgrade")
            retained, = set(folder.glob("*.tar")) - {previous, manual}
            upgrade.lifecycle(self.state, "Service", "2.0", True, "preupgrade")
            current, = set(folder.glob("*.tar")) - {previous, manual, retained}
            upgrade.lifecycle(self.state, "Service", "2.0", True, "postupgrade")
            with self.assertRaises(ValueError):
                upgrade.lifecycle(self.state, "Service", "2.0", True, "check")
            self.assertTrue(current.exists())
            self.assertTrue((self.state / upgrade.PENDING).exists())
            ready.return_value = True
            upgrade.lifecycle(self.state, "Service", "2.0", True, "check")
            self.assertEqual(set(folder.glob("*.tar")), {previous, manual, retained})
            self.assertFalse((self.state / upgrade.PENDING).exists())
            previous.write_bytes(b"changed")
            with self.assertRaisesRegex(ValueError, "已变化"):
                upgrade.snapshot_record(previous, "Service")
            self.assertEqual(previous.read_bytes(), b"changed")

    def test_unconfigured_package_and_legacy_switch(self):
        self.install("Other", enabled=None)
        self.assertFalse((self.scripts / "sspks-upgrade").exists())
        for enabled in (True, False):
            with self.assertRaisesRegex(ValueError, "缺少升级策略"):
                self.install("Other", enabled=enabled)

    def test_packaged_hooks_are_executable_and_pass_metadata_checks(self):
        import sys
        from sspks.packaging.sspks_package import validate_spk
        with tempfile.TemporaryDirectory() as out:
            payload = Path(out) / "app"
            payload.mkdir()
            (payload / "info").write_text("sample")
            self.install("DemoService", policy={"paths": ["files"], "rules": {"checkPorts": [4444]}})
            target = Path(out) / "test.spk"
            subprocess.run([sys.executable, str((Path(__file__).resolve().parents[1] / "package-spk.py")),
                            str(payload), str(self.root), str(target)], check=True)
            validate_spk(target, self.root)
            with tarfile.open(target) as package:
                for script in ("preinst", "preupgrade", "postupgrade", "start-stop-status"):
                    content = package.extractfile("scripts/" + script).read()
                    self.assertIn(b"sspks-upgrade", content)
                    subprocess.run(["/bin/sh", "-n"], input=content, check=True)
