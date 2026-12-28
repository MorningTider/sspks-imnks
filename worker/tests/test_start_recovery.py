"""Run generated hooks against a disposable package and SQLite data."""
import contextlib
import json
import os
from pathlib import Path
import sqlite3
import subprocess
import tempfile
import unittest
from unittest.mock import patch

from sspks.upgrade import sspks_upgrade as upgrade


class RecoveryPermissionsTest(unittest.TestCase):
    def test_root_cannot_invoke_recovery_or_status(self):
        with tempfile.TemporaryDirectory() as root, patch.object(os, "geteuid", return_value=0), \
                patch.object(upgrade, "service_status") as status:
            for operation in ("guarded-start", "restore"):
                with self.assertRaisesRegex(ValueError, "root"):
                    upgrade.recovery_action(Path(root), "Demo", "1.0", True, operation, [])
            status.assert_not_called()


@unittest.skipIf(os.geteuid() == 0, "The generated hooks require a non-root package account")
class FirstStartRecoveryTest(unittest.TestCase):
    def setUp(self):
        temporary = tempfile.TemporaryDirectory()
        self.addCleanup(temporary.cleanup)
        self.base = Path(temporary.name)
        self.state = self.base / "var"
        self.data = self.state / "state"
        self.data.mkdir(parents=True)
        self.scripts = self.base / "scripts"
        self.scripts.mkdir()
        self.managed = self.state / upgrade.MANAGED
        self.review = self.state / upgrade.REVIEW
        self.policy = {"paths": ["state"], "rules": {"attempts": 1, "lifecycle": {
            "allowRestore": True, "verifyStart": True, "restoreOnStartFailure": True}}}
        self.update_db("before", initial=True)
        (self.data / "settings").write_text("original")
        (self.data / "settings").chmod(0o640)

    def update_db(self, value, initial=False):
        with contextlib.closing(sqlite3.connect(self.data / "sample.db")) as db, db:
            if initial:
                db.execute("create table records (value text)")
                db.execute("insert into records values (?)", (value,))
            else:
                db.execute("update records set value = ?", (value,))

    def read_db(self, root):
        with contextlib.closing(sqlite3.connect(root / "sample.db")) as db:
            self.assertEqual(db.execute("pragma integrity_check").fetchone()[0], "ok")
            return db.execute("select value from records").fetchone()[0]

    def install(self, cleanup=True):
        (self.base / "INFO").write_text('package="Sample"\nversion="2.0-1"\n')
        script = self.scripts / "start-stop-status"
        script.write_text("""#!/bin/sh
case "$1" in
    status) [ ! -e "$SYNOPKG_PKGVAR/running" ] || exit 0; exit 3;;
    start)
        echo "$2" >> "$SYNOPKG_PKGVAR/attempts"
        if [ "$2" = ok ] || [ "$2" = partial ]; then touch "$SYNOPKG_PKGVAR/running"; fi
        if [ "$2" = partial ] || [ "$2" = fail ]; then exit 8; fi
        exit 0;;
    stop) rm -f "$SYNOPKG_PKGVAR/running";;
esac
""")
        script.chmod(0o755)
        upgrade.install_hooks(self.base, cleanup, self.policy)

    def hook(self, name, *args, success=True):
        result = subprocess.run([str(self.scripts / name), *args], timeout=10, capture_output=True,
                                text=True, env=dict(os.environ, SYNOPKG_PKGVAR=str(self.state)))
        self.assertEqual(result.returncode == 0, success, msg=str((name, result.stderr)))
        return result

    def stage(self, cleanup=True):
        self.install(cleanup)
        self.hook("preupgrade")
        self.archive, = self.managed.glob("*.tar")
        self.update_db("after")
        (self.data / "settings").write_text("new")
        self.hook("postupgrade")

    def test_failure_switches_once_preserves_both_trees_and_blocks_retry_until_review(self):
        self.stage()
        result = self.hook("start-stop-status", "start", "fail", success=False)
        self.assertEqual(result.returncode, 8)
        self.assertEqual(self.read_db(self.data), "before")
        self.assertEqual((self.data / "settings").stat().st_mode & 0o777, 0o640)
        self.assertEqual((self.data / "settings").read_text(), "original")
        failure = self.managed / json.loads(self.review.read_text())["staging"] / "state"
        self.assertEqual(self.read_db(failure), "after")
        self.assertTrue(self.archive.exists())
        self.hook("start-stop-status", "start", "ok", success=False)
        self.hook("preupgrade", success=False)
        self.assertEqual((self.state / "attempts").read_text(), "fail\n")
        self.hook("sspks-restore", "--acknowledge", "other.tar", success=False)
        self.hook("sspks-restore", "--acknowledge", self.archive.name)
        self.assertFalse(self.review.exists())
        self.hook("start-stop-status", "start", "ok")
        self.assertTrue(self.archive.exists())
        self.assertFalse((self.state / upgrade.PENDING).exists())
        self.assertEqual(self.read_db(failure), "after")

    def test_failed_health_check_with_stopped_process_even_when_cleanup_disabled(self):
        self.stage(cleanup=False)
        self.hook("start-stop-status", "start", "exited", success=False)
        self.assertTrue(self.review.is_file())
        self.assertEqual(self.read_db(self.data), "before")
        self.assertTrue(self.archive.exists())

    def test_data_directory_can_share_the_review_label(self):
        self.data = self.data.rename(self.state / "review")
        self.policy["paths"] = ["review"]
        self.stage()
        self.hook("start-stop-status", "start", "fail", success=False)
        self.assertEqual(self.read_db(self.data), "before")
        self.assertTrue(self.review.is_file())

    def test_active_service_never_exchanges_data_or_releases_review(self):
        self.stage()
        self.hook("start-stop-status", "start", "partial", success=False)
        self.assertTrue(self.review.is_file())
        self.hook("sspks-restore", "--acknowledge", self.archive.name, success=False)
        self.assertEqual(self.read_db(self.data), "after")
        self.assertFalse(list(self.managed.glob("restore-*")))

    def test_successful_first_start_disarms_recovery_before_future_restarts(self):
        self.stage()
        self.hook("start-stop-status", "start", "ok")
        self.assertFalse(self.archive.exists())
        self.hook("start-stop-status", "stop")
        self.hook("start-stop-status", "start", "fail", success=False)
        self.assertFalse(self.review.exists())
        self.assertEqual(self.read_db(self.data), "after")

    def test_delayed_first_start_does_not_change_intervening_writes(self):
        self.stage()
        self.update_db("edited")
        self.hook("start-stop-status", "start", "fail", success=False)
        self.assertFalse((self.state / "attempts").exists())
        self.assertTrue(self.review.is_file())
        self.assertEqual(self.read_db(self.data), "edited")
        self.assertTrue(self.archive.exists())

    def test_modified_snapshot_or_replaced_directory_cannot_be_used_to_restore(self):
        self.stage()
        moved = self.data.rename(self.state / "saved")
        self.data.symlink_to(moved)
        self.hook("start-stop-status", "start", "fail", success=False)
        self.assertTrue(self.data.is_symlink())
        self.assertTrue(self.review.is_file())
        self.assertFalse((self.state / "attempts").exists())
        self.assertEqual(self.read_db(moved), "after")

    def test_review_rejects_untrusted_filename_and_link(self):
        self.stage()
        (self.state / upgrade.FIRST_START).rename(self.review)
        record = json.loads(self.review.read_text())
        record["file"] = "../outside"
        self.review.write_text(json.dumps(record))
        self.hook("sspks-restore", "--acknowledge", record["file"], success=False)
        self.assertFalse((self.state / "outside.reviewed").exists())
        other = self.review.rename(self.state / "other")
        self.review.symlink_to(other)
        self.hook("sspks-restore", "--acknowledge", record["file"], success=False)
        self.assertTrue((self.state / upgrade.PENDING).exists())

    def test_directory_changes_during_unpack_prevent_exchange(self):
        self.stage()
        marker = self.state / upgrade.FIRST_START
        record = json.loads(marker.read_text())
        marker.rename(self.review)
        restore = upgrade.restore_snapshot

        def delayed(*args, **kwargs):
            path = restore(*args, **kwargs)
            (self.data / "settings").write_text("modified")
            return path

        with patch.object(upgrade, "POLICY", self.policy), patch.object(upgrade, "service_status", return_value=3), \
                patch.object(upgrade, "restore_snapshot", delayed):
            with self.assertRaisesRegex(ValueError, "取消切换"):
                upgrade.switch_after_failure(self.state, "Sample", "2.0-1", record)
        self.assertEqual((self.data / "settings").read_text(), "modified")
        self.assertEqual(self.read_db(self.data), "after")

    def test_wrong_archive_refused(self):
        self.stage()
        self.archive.write_bytes(b"changed")
        self.hook("start-stop-status", "start", "ok", success=False)
        self.assertFalse((self.state / "attempts").exists())
        self.assertEqual(self.read_db(self.data), "after")

    def test_no_second_start_after_interrupted_attempt(self):
        self.stage()
        (self.state / upgrade.FIRST_START).rename(self.review)
        self.hook("start-stop-status", "start", "ok", success=False)
        self.assertFalse((self.state / "attempts").exists())
        self.assertTrue(self.archive.exists())

    def test_unsupported_exchange_and_unknown_status_do_not_touch_live_directory(self):
        with patch.object(upgrade, "service_status", return_value=3), patch.object(
                upgrade, "exchange_directories", side_effect=ValueError("unsupported")):
            with self.assertRaisesRegex(ValueError, "unsupported"):
                upgrade.check_recovery_target(self.state, "state")
        with patch.object(upgrade, "service_status", return_value=None), self.assertRaises(ValueError):
            upgrade.check_recovery_target(self.state, "state")
        self.assertEqual(self.read_db(self.data), "before")

    def test_refuses_multiple_roots_optional_files_script_backup_and_missing_checks(self):
        for paths in ([], ["config", "state"], ["nested/data"], ["*.db"]):
            with self.assertRaises(ValueError):
                upgrade.validate_policy(dict(self.policy, paths=paths))
        for rules in ({"optionalPaths": ["config"]}, {"scriptBackup": {"archive": "file.tar", "requiredEntries": ["a"]}},
                      {"lifecycle": {"restoreOnStartFailure": True, "verifyStart": True}},
                      {"lifecycle": {"restoreOnStartFailure": True, "allowRestore": True}}):
            with self.assertRaises(ValueError):
                upgrade.validate_policy(dict(self.policy, rules=dict(self.policy["rules"], **rules)))
