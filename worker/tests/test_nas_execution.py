"""Exercise the real acceptance protocol and upgrade policy without SSH, privileges or a NAS."""
from contextlib import ExitStack, nullcontext
import hashlib
import importlib.util
import io
import json
import os
from pathlib import Path
import sqlite3
import subprocess
import sys
import tarfile
import tempfile
import unittest
from unittest.mock import patch
import uuid

from sspks.upgrade import sspks_upgrade as hooks


spec = importlib.util.spec_from_file_location(
    "execution", Path(__file__).resolve().parents[2] / "server/src/main/resources/acceptance/execute.py")
nas = importlib.util.module_from_spec(spec)
spec.loader.exec_module(nas)


class AcceptanceTest(unittest.TestCase):
    def setUp(self):
        self.stack = ExitStack()
        self.addCleanup(self.stack.close)
        self.base = Path(self.stack.enter_context(tempfile.TemporaryDirectory()))
        self.state = self.base / "state"
        self.state.mkdir(mode=0o700)
        (self.state / "device-id").write_text("test-device")
        self.menu = self.base / "menu"
        self.menu.mkdir()
        self.item = self.base / "packages" / "Example"
        self.var = self.item / "var"
        self.var.mkdir(parents=True)
        (self.var / "sample").write_text("fixture-private-value")
        self.info = self.item / "INFO"
        self.info.write_text('package="Example"\nversion="1.0"\n')
        self.new_info = 'package="Example"\nversion="2.0"\ndsmuidir="ui"\ndsmappname="Entry"\n'
        self.job = dict(id=str(uuid.uuid4()), packageId="Example", version="2.0", deviceId="test-device",
                        policy=dict(mode="UPGRADE", restart=True, checkMenu=True, checkBackup=True,
                                    timeoutSeconds=180, baseline="1.0", dataPaths=["sample"],
                                    healthPort=8080, healthPath="/health"), review=False)
        self.hook_policy = {"paths": ["sample"], "rules": {"attempts": 1, "lifecycle": {"allowRestore": True}}}
        self.build()
        self.actions = []
        self.active = False
        self.web_ok = True
        self.on_install = lambda: None
        self.stack.enter_context(patch.multiple(nas, STATE=self.state, PACKAGES=self.item.parent, MENU=self.menu,
            check_state=lambda _fd: None, account=lambda _root: None, as_owner=lambda _owner: nullcontext(),
            mount_id=lambda _fd: 1, synopkg=self.synopkg, retire=self.retire,
            service=lambda _root: ("active", [("simulated", 1)]) if self.active else ("inactive", []),
            stopped=lambda root, prior: not self.active, healthy=lambda *args: self.web_ok,
            wait=lambda callback: self.once(callback)))
        self.stack.enter_context(patch.object(hooks, "POLICY", self.hook_policy))
        self.stack.enter_context(patch.object(hooks, "ready", return_value=True))

    def build(self):
        target = self.base / "candidate"
        scripts = target / "scripts"
        scripts.mkdir(parents=True)
        (target / "INFO").write_text(self.new_info)
        service = scripts / "start-stop-status"
        service.write_text("#!/bin/sh\nexit 0\n")
        service.chmod(0o755)
        hooks.install_hooks(target, True, self.hook_policy)
        bundle = io.BytesIO()
        with tarfile.open(fileobj=bundle, mode="w") as archive:
            archive.add(target / "INFO", arcname="INFO")
            archive.add(scripts / "sspks-upgrade", arcname="scripts/sspks-upgrade")
            archive.add(target / "INFO", arcname="package.tgz")
        self.raw = bundle.getvalue()
        self.job.update(bytes=len(self.raw), sha256=hashlib.sha256(self.raw).hexdigest())

    def once(self, callback):
        value = callback()
        nas.require(value)
        return value

    def synopkg(self, action, argument):
        self.actions.append(action)
        if action == "install":
            self.assertEqual(argument.read_bytes(), self.raw)
            if self.job["policy"]["baseline"]:
                hooks.lifecycle(self.var, "Example", "2.0", True, "preupgrade")
                hooks.lifecycle(self.var, "Example", "2.0", True, "postupgrade")
            self.item.mkdir(parents=True, exist_ok=True)
            self.info.write_text(self.new_info)
            ui = self.item / "target/ui"
            ui.mkdir(parents=True)
            (ui / "config").write_text('{".url":{"Entry":{"type":"url"}}}')
            (self.menu / "Example").symlink_to(ui)
            self.on_install()
        else:
            self.assertEqual(argument, "Example")
            self.active = action == "start"
            if self.active:
                hooks.lifecycle(self.var, "Example", "2.0", True, "check")
                if self.job["policy"]["baseline"]:
                    self.assertTrue(self.snapshots(), "start prematurely deleted the upgrade snapshot")

    def retire(self, root, job, record):
        self.assertTrue(self.active)
        self.actions.append("retire")
        hooks.lifecycle(self.var, "Example", "2.0", True, "check", job["id"])

    def snapshots(self):
        return list((self.var / hooks.MANAGED).glob("*.tar"))

    def request(self, permissions=6, upload=None):
        payload = json.dumps(self.job).encode() + b"\n"
        if not self.job["review"]:
            payload += b"OK\n" + (self.raw if upload is None else upload) + b"OK\n" * (permissions-1)
        response = io.BytesIO()
        nas.Session(io.BytesIO(payload), response).handle()
        result = response.getvalue().decode().splitlines()
        self.assertEqual(result[-1], "END")
        self.assertFalse(list(self.state.glob("*.spk")))
        self.assertNotIn("private", str(result))
        return result

    def test_upgrade_restart_only_retires_own_snapshot_after_validation(self):
        manual = self.var / "manual.tar"
        manual.write_text("manual")
        result = self.request()
        self.assertIn("PASS BACKUP", result)
        self.assertLess(result.index("PASS MENU"), result.index("ALLOW CLEANUP"))
        self.assertEqual(self.actions, ["install", "start", "stop", "start", "retire"])
        self.assertFalse(self.snapshots())
        self.assertFalse((self.var / hooks.PENDING).exists())
        self.assertFalse((self.var / hooks.HOLD).exists())
        self.assertEqual(manual.read_text(), "manual")
        self.assertIn("BLOCKED BASELINE", self.request())
        self.assertEqual(self.actions.count("install"), 1)

    def test_rehearsal_digest_is_compatible_with_device_approval_hold(self):
        original = nas.archive_info
        def marked(file, job):
            return original(file, job) + b"# SSPKS-REHEARSAL-V1 " + b"f" * 64 + b"\n"
        with patch.object(nas, "archive_info", side_effect=marked):
            result = self.request()
        self.assertIn("PASS BACKUP", result)
        self.assertLess(result.index("PASS MENU"), result.index("ALLOW CLEANUP"))

    def test_database_recheck_must_precede_cleanup(self):
        original = nas.archive_info
        def marked(file, job):
            return original(file, job).replace(b"# SSPKS-ACCEPTANCE", b"# SSPKS-DATABASE-V1\n# SSPKS-ACCEPTANCE")
        with patch.object(nas, "archive_info", side_effect=marked), patch.object(nas, "invoke", side_effect=nas.Blocked) as db:
            result = self.request()
        self.assertEqual(db.call_args.args[-1], ["0", "verify-database", "--upgrade"])
        self.assertIn("BLOCKED DATABASE", result)
        self.assertNotIn("ALLOW CLEANUP", result)
        self.assertTrue(self.snapshots())

    def test_install_only_when_absent_and_stop_start_optional(self):
        self.job["policy"].update(mode="INSTALL", baseline=None, restart=False, dataPaths=[])
        self.assertIn("BLOCKED BASELINE", self.request())
        self.item.rename(self.item.with_name("Saved"))
        self.on_install = lambda: self.var.mkdir()
        self.assertIn("PASS MENU", self.request())
        self.assertEqual(self.actions, ["install", "start"])

    def test_recovery_review_blocks_install_and_subsequent_start(self):
        marker = self.var / hooks.REVIEW
        marker.touch()
        self.assertIn("BLOCKED HOLD", self.request())
        self.assertEqual(self.actions, [])
        marker.unlink()
        self.on_install = marker.touch
        self.assertIn("BLOCKED SERVICE", self.request())
        self.assertEqual(self.actions, ["install"])
        self.assertTrue(self.snapshots())
        self.active = True
        self.job.update(review=True, bytes=0)
        self.assertIn("BLOCKED SERVICE", self.request())
        self.assertEqual(self.actions, ["install"])

    def test_changed_data_retains_snapshot_marker_and_diagnostic(self):
        self.on_install = lambda: (self.var / "sample").write_text("changed")
        self.assertIn("BLOCKED DATA", self.request())
        self.assertTrue((self.var / hooks.PENDING).is_file())
        self.assertTrue(self.snapshots())
        self.assertNotIn("retire", self.actions)
        with self.assertRaises(ValueError):
            hooks.lifecycle(self.var, "Example", "2.0", True, "check", str(uuid.uuid4()))
        self.assertTrue(self.snapshots())

    def test_failed_upgrade_restores_closed_sqlite_to_private_staging_and_rechecks_rows(self):
        database = self.var / "sample"
        database.unlink()

        def sql(path, statement):
            connection = sqlite3.connect(path)
            try:
                with connection:
                    return connection.execute(statement).fetchall()
            finally:
                connection.close()

        sql(database, "CREATE TABLE sentinel(id INTEGER PRIMARY KEY, value TEXT NOT NULL)")
        sql(database, "INSERT INTO sentinel VALUES (7, 'private fixture')")
        self.on_install = lambda: sql(database, "UPDATE sentinel SET value = 'changed'")
        self.assertIn("BLOCKED DATA", self.request())
        self.assertNotIn("retire", self.actions)
        snapshot, = self.snapshots()
        helper = self.base / "candidate/scripts/sspks-upgrade"
        restore = [sys.executable, str(helper), "Example", "2.0", "1", "restore", snapshot.name]
        env = dict(os.environ, SYNOPKG_PKGVAR=str(self.var))
        staging = Path(subprocess.check_output(restore, text=True, env=env).strip())
        self.assertEqual(staging.parent, snapshot.parent)
        self.assertEqual(staging.stat().st_mode & 0o077, 0)
        self.assertEqual(sql(staging / "sample", "PRAGMA integrity_check"), [("ok",)])
        self.assertEqual(sql(staging / "sample", "SELECT * FROM sentinel"), [(7, "private fixture")])
        self.assertEqual(sql(database, "SELECT * FROM sentinel"), [(7, "changed")])
        self.assertTrue((self.var / hooks.HOLD).is_file())
        self.assertTrue((self.var / hooks.PENDING).is_file())
        self.job.update(review=True, bytes=0)
        self.assertIn("BLOCKED DATA", self.request())
        self.assertEqual(self.actions.count("install"), 1)
        self.assertTrue(snapshot.exists())

    def test_health_failure_and_interrupted_connection_keep_snapshot(self):
        self.web_ok = False
        self.assertIn("BLOCKED HTTP", self.request())
        self.assertTrue(self.snapshots())
        self.web_ok = True
        self.job.update(review=True, bytes=0)
        prior = list(self.actions)
        result = self.request()
        self.assertIn("PASS VERSION", result)
        self.assertIn("BLOCKED BACKUP", result)
        self.assertFalse(any(line.startswith("ALLOW") for line in result))
        self.assertEqual(self.actions, prior)
        self.assertTrue(self.snapshots())
        self.job["policy"]["checkMenu"] = False
        mismatch = self.request()
        self.assertIn("UNKNOWN RECEIPT", mismatch)
        self.assertIn("PASS VERSION", mismatch)
        self.assertEqual(self.actions, prior)

    def test_connection_lost_before_cleanup_never_replays_install(self):
        self.assertIn("UNKNOWN BACKUP", self.request(permissions=5))
        self.assertTrue(self.snapshots())
        self.info.write_text('package="Example"\nversion="1.0"\n')
        self.assertIn("BLOCKED RECEIPT", self.request())
        self.assertEqual(self.actions.count("install"), 1)

    def test_mismatch_or_truncated_upload_and_expired_permission_prevent_install(self):
        self.assertIn("BLOCKED SHA", self.request(upload=b"x" * len(self.raw)))
        self.assertIn("UNKNOWN SHA", self.request(upload=b""))
        self.assertIn("UNKNOWN INSTALL", self.request(permissions=1))
        self.job["version"] = "9.9"
        self.assertIn("BLOCKED SHA", self.request())
        self.job["deviceId"] = "different"
        self.assertIn("BLOCKED PREPARE", self.request())
        self.assertEqual(self.actions, [])
        self.assertFalse((self.var / hooks.HOLD).exists())

    def test_reject_symlink_submount_and_invalid_input(self):
        link = self.var / "link"
        link.symlink_to(self.var / "sample")
        self.job["policy"]["dataPaths"] = ["link"]
        self.assertIn("UNKNOWN BEFORE", self.request())
        self.job["policy"]["dataPaths"] = ["sample"]
        with patch.object(nas, "mount_id", side_effect=[1,2]):
            self.assertIn("BLOCKED BEFORE", self.request())
        for path in ("../escape", "/file", "x//cfg", "x;other", ".sspks-acceptance", "x"*241):
            self.job["policy"]["dataPaths"] = [path]
            self.assertIn("BLOCKED PREPARE", self.request())
        self.assertEqual(self.actions, [])

    def test_start_failure_or_cancellation_leaves_recovery_evidence(self):
        with patch.object(nas, "running", return_value=[]):
            self.assertIn("BLOCKED SERVICE", self.request())
        self.assertEqual(self.actions, ["install", "start"])
        self.assertTrue((self.var / hooks.HOLD).exists())
        self.assertTrue(self.snapshots())

    def test_stale_process_blocks_upgrade_even_if_info_changed(self):
        simulated = self.base / "proc"
        pid = simulated / "123"
        pid.mkdir(parents=True)
        (pid / "stat").write_text("123 (Example) S " + "0 " * 18 + "10")
        with patch.object(nas, "PROC", simulated), patch.object(nas, "service", return_value=("active", [(pid, "10")])):
            self.assertIn("BLOCKED SERVICE", self.request())
            self.assertIn("2.0", self.info.read_text())
            self.assertEqual(self.actions, ["install"])
            self.assertTrue(self.snapshots())
            self.assertTrue(nas.exited([(pid, "11")]))

    def test_real_generated_hook_checks_task_and_releases_only_once(self):
        scripts = self.base / "candidate/scripts"
        owner = self.job["id"]
        (self.var / hooks.HOLD).write_text("Example/2.0/" + owner)
        env = dict(os.environ, SYNOPKG_PKGVAR=str(self.var))
        helper = [sys.executable, str(scripts / "sspks-upgrade"), "Example", "2.0", "1"]
        for action in ("preupgrade", "postupgrade", "check"):
            subprocess.run(helper + [action], check=True, env=env)
        self.assertTrue(self.snapshots())
        self.assertNotEqual(subprocess.call(helper + ["accept", str(uuid.uuid4())], env=env, stderr=subprocess.DEVNULL), 0)
        self.assertTrue(self.snapshots())
        subprocess.run(helper + ["accept", owner], check=True, env=env)
        self.assertFalse(self.snapshots())
        self.assertNotEqual(subprocess.call(helper + ["accept", owner], env=env, stderr=subprocess.DEVNULL), 0)


class ProcessTest(unittest.TestCase):
    def test_health_requires_service_account_cgroup_and_socket_ownership(self):
        with tempfile.TemporaryDirectory() as work:
            root = Path(work)
            proc = root / "proc"
            pid = proc / "123"
            (pid / "fd").mkdir(parents=True)
            (proc / "net").mkdir()
            tcp = proc / "net/tcp"
            tcp.write_text("header\n0: 0100007F:1F90 0 0A 0 0 0 1 0 4321\n")
            (pid / "stat").write_text("123 (Example) S " + "0 " * 18 + "10")
            link = pid / "fd/7"
            link.symlink_to("socket:[4321]")
            owner = type("Owner", (), {"pw_uid": os.getuid()})()
            status = b"ActiveState=active\nControlGroup=/system.slice/pkgctl-Example.service\n"
            with patch.object(nas, "PROC", proc), patch.object(nas, "account", return_value=owner), \
                    patch.object(subprocess, "check_output", return_value=status), \
                    patch.object(nas.http.client, "HTTPConnection") as http:
                (pid / "cgroup").write_text("0::/system.slice/pkgctl-Other.service")
                self.assertFalse(nas.healthy(root / "Example", 8080, "/health"))
                (pid / "cgroup").write_text("0::/system.slice/pkgctl-Example.service")
                owner.pw_uid += 1
                self.assertFalse(nas.healthy(root / "Example", 8080, "/health"))
                owner.pw_uid -= 1
                http.assert_not_called()
                http.return_value.getresponse.return_value.status = 302
                self.assertFalse(nas.healthy(root / "Example", 8080, "/health"))
                http.return_value.getresponse.return_value.status = 204
                self.assertTrue(nas.healthy(root / "Example", 8080, "/health"))
                http.assert_called_with("127.0.0.1", 8080, timeout=3)
                link.unlink()
                self.assertFalse(nas.healthy(root / "Example", 8080, "/health"))
                self.assertEqual(http.call_count, 2)

    def test_upgrade_owner_cannot_be_forged_by_a_link_or_stale_task(self):
        with tempfile.TemporaryDirectory() as work:
            folder = Path(work)
            hold = folder / hooks.HOLD
            token = str(uuid.uuid4())
            previous = folder / "previous"
            previous.write_text("Example/2.0/" + token)
            hold.symlink_to(previous)
            with self.assertRaises(ValueError):
                hooks.acceptance_owner(folder, "Example", "2.0")
            hold.unlink()
            previous.rename(hold)
            with self.assertRaises(ValueError):
                hooks.acceptance_owner(folder, "Example", "3.0")
