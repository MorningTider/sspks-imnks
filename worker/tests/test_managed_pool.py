"""Managed pools create real ephemeral processes, independent of the fixed pool."""
from contextlib import ExitStack
import json
import fcntl
from sspks.runtime import sspks_reclamation as reclamation
from sspks.runtime import sspks_workspace as workspace
from sspks.runtime.sspks_workspace import worker_scope
from unittest.mock import call
import os
from pathlib import Path
import stat
import subprocess
import tempfile
import threading
import time
import unittest
from unittest.mock import Mock, patch

from sspks.runtime import sspks_pool as pool
from sspks.runtime import sspks_transport as transport
from tests.test_build_worker import worker


ONE = "wi-" + "a" * 20
TWO = "wi-" + "b" * 20


class ManagedPoolTest(unittest.TestCase):
    def test_release_digest_covers_file_bytes_and_ignores_unlisted_files(self):
        with patch.object(pool, "INSTALL_DIR", self.root):
            (self.root / "revision").write_text("a" * 40 + "\n")
            self.assertEqual(pool.installed_revision(), "a" * 40)
            self.assertIsNone(pool.installed_manifest())
            (self.root / "runtime.list").write_text("sample.py\n")
            (self.root / "sample.py").write_text("1")
            first = pool.installed_manifest()
            self.assertRegex(first, "^[a-f0-9]{64}$")
            (self.root / "unrelated").write_text("ignored")
            self.assertEqual(first, pool.installed_manifest())
            (self.root / "sample.py").write_text("2")
            self.assertNotEqual(first, pool.installed_manifest())
            (self.root / "runtime.list").write_text("../file.py\n")
            self.assertIsNone(pool.installed_manifest())


    def setUp(self):
        temp = tempfile.TemporaryDirectory()
        self.addCleanup(temp.cleanup)
        self.root = Path(temp.name).resolve()
        self.directory = self.root / "account"
        pool.init_manager(self.directory, "test-mac")
        stack = ExitStack()
        self.addCleanup(stack.close)
        stack.enter_context(patch.object(tempfile, "gettempdir", return_value=str(self.root)))
        stack.enter_context(patch.dict(os.environ, {
            "SPK_WORKER_POOL_MODE": "managed", "SPK_POOL_MANAGERS": "private-manager",
            "SPK_WORKER_REGISTRATIONS": "private-workers", "SPK_WORKER_PASSWORD": "private-password",
            "SPK_WORKER_POOL": str(self.directory), "TMPDIR": str(self.root),
            "PATH": f"{self.root}:/usr/bin:/bin", "HOME": str(self.root),
        }, clear=True))
        self.manager = pool.ManagedPool(self.directory, lambda: {"resources": {}, "state": "READY"})
        self.addCleanup(pool.stop_children, self.manager.children)
        self.enabled = []
        self.provision = {}
        stack.enter_context(patch.object(pool, "request", side_effect=self.control))

    def control(self, password, route, fields, *, name, timeout, instance_password=None):
        self.assertEqual(name, "test-mac")
        self.assertEqual(password, self.manager.password)
        values = dict(f.split("=", 1) for f in fields)
        self.assertEqual(values["hostId"], pool.host_id())
        if route == "/pool":
            self.assertNotIn("members", values)
            self.assertEqual(json.loads(values["resources"]), {})
            self.reported = values["processes"]
            self.metrics = json.loads(values["metrics"])
            return {"enabled": self.enabled}
        self.assertEqual(route, "/pool/provision")
        self.assertNotIn("password", values)
        self.assertRegex(instance_password, "^[a-f0-9]{64}$")
        self.provision[values["name"]] = instance_password

    def reconcile(self, enabled):
        self.enabled = enabled
        self.manager.reconcile(self.manager.inventory())

    def test_zero_members_init_private_manager_and_cannot_run_once(self):
        files = {p.name: stat.S_IMODE(p.stat().st_mode) for p in self.directory.iterdir()}
        self.assertEqual(files, {"manager-name": 0o600, "manager-password": 0o600, "registrations.env": 0o600})
        self.assertEqual(stat.S_IMODE(self.directory.stat().st_mode), 0o700)
        self.assertEqual((self.directory / "registrations.env").read_text(),
                         f"export SPK_POOL_MANAGERS=test-mac={self.manager.password}\n")
        with self.assertRaises(ValueError):
            pool.run_pool(self.directory, once=True)
        with self.assertRaises(ValueError):
            pool.init_manager(self.directory, "other")
        self.reconcile([])
        self.assertEqual(self.reported, "")
        self.assertFalse(self.provision)
        self.assertFalse(self.manager.children)
        (self.directory / "manager-password").chmod(0o644)
        with self.assertRaises(ValueError):
            pool.manager_credentials(self.directory)

    def test_provision_credentials_only_sent_to_stdin(self):
        instance, manager = "a" * 64, "b" * 64
        response = subprocess.CompletedProcess([], 0, '{"code":"0","data":null}\n200', "")
        with patch.object(subprocess, "run", return_value=response) as send:
            transport.request(manager, "/pool/provision", ["name=" + ONE], instance_password=instance, name="test-mac")
        command = " ".join(send.call_args.args[0])
        self.assertNotIn(instance, command)
        self.assertNotIn(manager, command)
        self.assertEqual(send.call_args.kwargs["input"],
                         f'user = "test-mac:{manager}"\nform-string = "password={instance}"\n')

    def test_docker_inventory_is_optional_and_receipts_survive_a_failed_heartbeat(self):
        sample = {"sampledAt": 1, "containers": [], "images": [], "cacheBytes": None, "status": "UNAVAILABLE"}
        receipt = {"imageId": "sha256:" + "a"*64, "state": "BLOCKED", "id": "f"*36}
        with patch.object(self.manager.cleanup, "observation", return_value=(sample, receipt)), \
                patch.object(self.manager.cleanup, "acknowledge") as ack, \
                patch.object(pool, "request", side_effect=[TimeoutError(), {"enabled": []}]) as send:
            with self.assertRaises(TimeoutError):
                self.reconcile([])
            ack.assert_not_called()
            self.reconcile([])
            ack.assert_called_once_with(receipt, None)
            for args in send.call_args_list:
                fields = dict(f.split("=", 1) for f in args.args[2])
                self.assertEqual(json.loads(fields["dockerInventory"]), sample)
                self.assertEqual(json.loads(fields["dockerReclaimResult"]), receipt)

    def test_malformed_or_offline_manager_never_launches_fallback_members(self):
        with patch.object(pool, "spawn") as start:
            for plan in (None, ["../../other"], ["test-mac"], [ONE, ONE], [ONE, 1],
                         ["wi-%020x" % i for i in range(17)]):
                with self.assertRaises(ValueError):
                    self.reconcile(plan)
            with patch.object(pool, "request", side_effect=transport.WorkerApiError(403, "forbidden")), \
                    self.assertRaises(transport.WorkerApiError):
                self.reconcile([ONE])
            with patch.object(pool, "request", side_effect=[{"enabled": [ONE]}, TimeoutError()]):
                self.reconcile([ONE])
            start.assert_not_called()
        self.assertEqual(list(self.manager.root.iterdir()), [])
        self.assertEqual(self.manager.failed, {ONE})

    def test_sample_failure_preserves_host_identity_and_degraded_managers_still_drain(self):
        with patch.object(worker, "check_build_environment"), patch.object(worker, "check_memory_capacity"), \
                patch.object(worker, "worker_schema_version", return_value=20), \
                patch.object(worker, "preflight", return_value={"state": "READY"}):
            capacity = worker.pool_capacity()
        self.assertEqual(capacity["resources"], {"hostId": pool.host_id(), "os": worker.system_name()})
        self.manager.capacity = lambda: {"resources": {}, "state": "DISK_LOW"}
        with patch.object(self.manager, "start") as start, patch.object(self.manager, "retire") as retire:
            self.reconcile([ONE])
            start.assert_not_called()
            retire.assert_called_once_with({ONE})

    def test_managed_member_recovers_from_resource_pressure_without_replacement(self):
        poll = Mock(side_effect=[worker.PreflightFailure("MEMORY_LOW", "low memory"), None])
        with patch.object(pool.os, "set_inheritable"), patch.object(pool.signal, "signal"), \
                patch.object(pool, "POLL_SECONDS", 0), \
                patch.object(pool.os, "getppid", side_effect=lambda: 123 if poll.call_count < 2 else -1):
            pool.managed_member(123, 0, poll)
            self.assertEqual(poll.call_count, 2)
            poll.reset_mock()
            poll.side_effect = worker.PreflightFailure("INVALID_CONFIGURATION", "bad config")
            with self.assertRaises(worker.PreflightFailure):
                pool.managed_member(123, 0, poll)

    def test_invalid_cache_settings_are_rejected_as_a_unit(self):
        with patch.dict(os.environ, SPK_CACHE_LIMIT_MIB="4096", SPK_CACHE_RETENTION_DAYS="7"):
            for limit, days in [(512, 366), (255, 7)]:
                result = {"enabled": [ONE], "cacheLimitMiB": limit, "cacheRetentionDays": days}
                with patch.object(pool, "request", return_value=result), self.assertRaises(ValueError):
                    self.reconcile([ONE])
                self.assertEqual(os.getenv("SPK_CACHE_LIMIT_MIB"), "4096")
                self.assertEqual(os.getenv("SPK_CACHE_RETENTION_DAYS"), "7")
                self.assertFalse(self.manager.children)

    def test_malformed_renewal_expires_instead_of_killing_heartbeat_thread(self):
        shutdown = Mock()
        shutdown.wait.return_value = False
        cancelled = threading.Event()
        response = subprocess.CompletedProcess([], 0, '{"code":"0"}\n200', "")
        with patch.object(transport.subprocess, "run", return_value=response) as send, \
                patch.object(transport.time, "monotonic", side_effect=[0, 2, 72]):
            transport.send_heartbeats("pw", "fixture", "lease", shutdown, cancelled, ["claimed", b""])
        self.assertTrue(cancelled.is_set())
        send.assert_called_once()

    def test_legacy_heartbeat_fallback_cannot_run_past_lease_budget(self):
        shutdown = Mock()
        shutdown.wait.return_value = False
        cancelled = threading.Event()
        monitor = Mock()
        monitor.latest.return_value = {"hostId": "host"}
        monitor.take_process.return_value = None
        with patch.object(transport, "request", side_effect=transport.WorkerApiError(400, "fixture")) as send, \
                patch.object(transport.time, "monotonic", side_effect=[0, 69, 75]):
            transport.send_heartbeats("pw", "fixture", "lease", shutdown, cancelled, ["build", b""], monitor)
        self.assertTrue(cancelled.is_set())
        send.assert_called_once()

    def test_independent_start_and_report_after_outage(self):
        with patch.object(self.manager, "start", side_effect=[OSError(), None]) as start:
            self.reconcile([ONE, TWO])
        self.assertEqual(start.call_args_list, [call(ONE), call(TWO)])
        with patch.object(pool, "request", side_effect=TimeoutError()), self.assertRaises(TimeoutError):
            self.reconcile([])
        self.reconcile([])
        self.assertEqual(self.metrics["failed"], [ONE])
        self.reconcile([])
        self.assertEqual(self.metrics["failed"], [])

    def test_drain_reports_actual_exit_early_and_backs_off_on_failed_report(self):
        now = 0
        reports = []
        first, second = Mock(pid=1234), Mock(pid=5678)
        first.poll.side_effect = lambda: 0 if now >= pool.POLL_SECONDS + 1 else None
        second.poll.side_effect = lambda: 0 if now >= pool.POLL_SECONDS + 2 else None
        self.manager.children.update({ONE: first, TWO: second})

        def advance(seconds):
            nonlocal now
            now += seconds
            self.assertLess(now, 3 * pool.POLL_SECONDS)

        def report(*args, **kwargs):
            result = self.control(*args, **kwargs)
            reports.append((now, self.reported))
            if self.reported == f"{TWO}:5678":
                raise TimeoutError()
            if not self.reported:
                self.manager.stopping = True
            return result

        with patch.object(pool.time, "monotonic", side_effect=lambda: now), \
                patch.object(pool.time, "sleep", side_effect=advance), \
                patch.object(pool, "request", side_effect=report), \
                patch.object(self.manager.cleanup, "schedule"), patch.object(self.manager, "warn") as warn:
            self.assertEqual(self.manager.run(), 0)
        both = f"{ONE}:1234,{TWO}:5678"
        self.assertEqual(reports, [(0, both), (pool.POLL_SECONDS, both),
                                   (pool.POLL_SECONDS + 1, f"{TWO}:5678"), (2 * pool.POLL_SECONDS + 1, "")])
        warn.assert_called_once()
        for child in (first, second):
            child.send_signal.assert_called_once_with(pool.signal.SIGUSR1)
            child.terminate.assert_not_called()
            child.kill.assert_not_called()

    def test_failed_exit_reported_and_recovered_only_after_safe_cleanup(self):
        with patch.object(pool, "spawn") as start:
            start.return_value.pid = 1234
            start.return_value.poll.return_value = 1
            self.reconcile([ONE])
            self.reconcile([])
            self.assertEqual(self.metrics["failed"], [ONE])
            self.assertEqual(self.metrics["cleanupPending"], 1)
            self.manager.cleanup.sweep()
            self.reconcile([])
            self.assertEqual(self.metrics["directoriesRemoved"], 1)
            self.assertEqual(self.metrics["cleanupPending"], 0)

    def test_managed_scope_survives_host_rename_and_runtime_relocation(self):
        folder = self.manager.root / ONE
        folder.mkdir(mode=0o700)
        queue = self.manager.cleanup
        with patch.dict(os.environ, SPK_WORKER_NAME=ONE, SPK_WORKER_INSTANCE_ROOT=str(folder)):
            state, scope = workspace.worker_state()
            self.assertNotEqual(scope, worker_scope(folder, ONE))
            with patch.object(workspace.os, "uname", return_value=Mock(nodename="renamed")), \
                    patch.object(workspace, "INSTALL_DIR", self.root / "new-release"):
                self.assertEqual(workspace.worker_state(), (state, scope))
                with (state / "worker.lock").open("wb") as live:
                    fcntl.flock(live, fcntl.LOCK_EX)
                    self.manager.inventory()
                    self.assertTrue(folder.exists())
                self.manager.inventory()
        pending = queue.pending / ONE / state.name
        with patch.object(reclamation, "remove_scoped_containers", return_value=1) as remove:
            with (pending / "worker.lock").open("rb") as live:
                fcntl.flock(live, fcntl.LOCK_EX)
                queue.sweep()
                self.assertTrue(pending.exists())
                remove.assert_not_called()
            queue.sweep()
            remove.assert_called_once_with(scope)
        self.assertFalse(pending.exists())

    def test_old_workspace_after_host_rename_requires_manual_review(self):
        queue = self.manager.cleanup
        folder = self.manager.root / ONE
        folder.mkdir(mode=0o700)
        scope = worker_scope(folder, ONE)
        state = folder / ("sspks-worker-" + scope)
        state.mkdir(mode=0o700)
        with patch.object(reclamation, "remove_scoped_containers", return_value=1) as remove:
            with patch.object(workspace.os, "uname", return_value=Mock(nodename="renamed")):
                with self.assertRaises(ValueError):
                    queue.stage(folder)
                self.assertTrue(state.exists())
            queue.stage(folder)
            with patch.object(workspace.os, "uname", return_value=Mock(nodename="renamed")):
                queue.sweep()
                self.assertEqual(queue.metrics()["cleanupErrors"], 1)
                self.assertTrue((queue.pending / ONE / state.name).exists())
                remove.assert_not_called()
            queue.sweep()
            remove.assert_called_once_with(scope)

    def test_conflicting_or_unsafe_workspaces_are_preserved_in_both_phases(self):
        queue = self.manager.cleanup
        original = self.manager.root / ONE
        with patch.object(reclamation, "remove_scoped_containers") as remove:
            for base in (self.manager.root, queue.pending):
                folder = base / ONE
                folder.mkdir(mode=0o700)
                state = folder / ("sspks-worker-" + workspace.managed_scope(original, ONE))
                legacy = folder / ("sspks-worker-" + worker_scope(original, ONE))
                for case in ("duplicate", "symlink", "nonprivate", "foreign"):
                    with self.subTest(base=base, case=case):
                        if case == "symlink":
                            state.symlink_to(self.directory)
                        else:
                            state.mkdir(mode=0o700)
                            if case == "duplicate":
                                legacy.mkdir(mode=0o700)
                            elif case == "nonprivate":
                                state.chmod(0o755)
                            else:
                                state.rename(folder / "unknown")
                        before = set(folder.iterdir())
                        if base == self.manager.root:
                            with self.assertRaises(ValueError):
                                queue.stage(folder)
                        else:
                            errors = queue.metrics()["cleanupErrors"]
                            queue.sweep()
                            self.assertEqual(queue.metrics()["cleanupErrors"], errors + 1)
                        self.assertEqual(set(folder.iterdir()), before)
                        remove.assert_not_called()
                        for path in before:
                            if path.is_symlink():
                                path.unlink()
                            else:
                                path.rmdir()

    def test_do_not_reclaim_surviving_build_retry_scoped_cleanup_on_restart(self):
        folder = self.manager.root / ONE
        folder.mkdir(mode=0o700)
        scope = worker_scope(folder, ONE)
        state = folder / ("sspks-worker-" + scope)
        state.mkdir(mode=0o700)
        (folder / "worker-password").touch(mode=0o600)
        with (state / "worker.lock").open("wb") as live:
            fcntl.flock(live.fileno(), fcntl.LOCK_EX)
            self.manager.inventory()
            self.assertTrue(folder.exists())
        self.manager.inventory()
        queue = self.manager.cleanup
        self.assertFalse(folder.exists())
        self.assertFalse((queue.pending / ONE / "worker-password").exists())
        with patch.object(reclamation, "remove_scoped_containers", side_effect=TimeoutError()):
            queue.sweep()
        self.assertEqual(queue.metrics()["cleanupErrors"], 1)
        other = reclamation.Reclaimer(self.manager.root)
        self.assertEqual(other.metrics()["cleanupPending"], 1)
        with patch.object(reclamation, "remove_scoped_containers", return_value=2) as remove:
            other.sweep()
        remove.assert_called_once_with(scope)
        self.assertEqual(other.metrics()["containersRemoved"], 2)
        self.assertEqual(other.metrics()["cleanupPending"], 0)

    def test_unrecognized_or_symlink_directory_is_never_erased(self):
        queue = self.manager.cleanup
        foreign = self.root / "retained"
        foreign.mkdir()
        (foreign / "data").touch()
        (queue.pending / ONE).symlink_to(foreign)
        (queue.pending / "not-a-worker").mkdir()
        with patch.object(reclamation, "remove_scoped_containers") as remove:
            queue.sweep()
        remove.assert_not_called()
        self.assertTrue((foreign / "data").exists())
        self.assertTrue((queue.pending / "not-a-worker").exists())

    def test_manager_advertises_resources_without_executors(self):
        with patch.object(worker, "check_build_environment"), patch.object(worker, "check_memory_capacity"), \
                patch.object(worker, "worker_schema_version", return_value=20), \
                patch.object(worker, "preflight", return_value={"resources": {"hostId": pool.host_id()}}):
            values = worker.pool_capacity()
            self.assertEqual(values["state"], "READY")
            self.assertEqual(values["pipelineSchemaVersion"], 20)
            self.assertEqual(values["pythonWheels"], "true")
            with patch.object(worker, "worker_schema_version", return_value=worker.SCRIPT_TOOLS_SCHEMA):
                self.assertEqual(worker.pool_capacity()["pythonWheels"], "false")
            self.assertGreater(values["freeBytes"], 0)
            self.assertGreater(values["buildSeconds"], 0)
            self.assertFalse(self.manager.children)

    def test_draining_before_claim_skips_both_claim_endpoints(self):
        with patch.object(worker, "request", return_value=None) as request:
            worker.run_task("pw", self.root, 0, lambda: False)
            request.assert_not_called()
            with patch.object(worker, "worker_schema_version", return_value=0):
                worker.run_task("pw", self.root, 0, iter([True, False]).__next__)
            request.assert_called_once()
            self.assertEqual(request.call_args.args[1], "/image-preparations/claim")

    def wait_for(self, marker):
        until = time.monotonic() + 12
        while not (self.root / marker).exists():
            if time.monotonic() >= until:
                self.fail(f"Timed out waiting for {marker}")
            for child in self.manager.children.values():
                self.assertIsNone(child.poll())
            time.sleep(.05)

    @unittest.skipIf(os.geteuid() == 0, "The production worker forbids root")
    def test_actual_pids_zero_to_two_drain_busy_and_return_to_zero(self):
        # Only the Docker CLI and HTTP server responses are replaced.
        (self.root / "docker").write_text("""#!/bin/sh
if [ "$1" = image ]; then
    touch "$HOME/busy"
    while [ -d "$HOME" ] && [ ! -f "$HOME/complete" ]; do sleep .05; done
    echo 'sha256:aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa linux/amd64'
fi
""")
        (self.root / "curl").write_text(r"""#!/bin/sh
set -eu
test -z "${SPK_WORKER_REGISTRATIONS-}${SPK_POOL_MANAGERS-}${SPK_WORKER_PASSWORD-}${SPK_WORKER_POOL-}"
auth=$(cat)
test "$auth" = "user = \"$SPK_WORKER_NAME:$(cat "$CREDENTIALS_DIRECTORY/worker-password")\""
data=null
case "$*" in
    */image-preparations/claim*)
        if [ "$SPK_WORKER_NAME" = wi-bbbbbbbbbbbbbbbbbbbb ]; then
            data='{"id":"aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa","leaseId":"bbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbb","image":"registry.example/test@sha256:aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa"}'
        fi ;;
    */finish*) touch "$HOME/finished" ;;
    */claim*) touch "$HOME/idle" ;;
esac
echo '{"code":"0","data":'"${data}"'}'
printf 200
""")
        for cli in ("docker", "curl"):
            (self.root / cli).chmod(0o700)
        shared = self.root / ".cache" / "sspks" / "resources"
        shared.mkdir(parents=True)
        (shared / "data").touch()
        self.reconcile([ONE, TWO])
        idle, busy = self.manager.children[ONE], self.manager.children[TWO]
        self.wait_for("idle")
        self.wait_for("busy")
        self.assertNotEqual(idle.pid, busy.pid)
        self.assertNotEqual(self.provision[ONE], self.provision[TWO])
        for name in (ONE, TWO):
            directory = self.manager.root / name
            self.assertEqual(stat.S_IMODE(directory.stat().st_mode), 0o700)
            password = directory / "worker-password"
            self.assertEqual(stat.S_IMODE(password.stat().st_mode), 0o600)
            self.assertEqual(password.read_text().strip(), self.provision[name])
            self.assertTrue(list(directory.glob("sspks-worker-*")))
        with patch.object(pool, "request", side_effect=TimeoutError()), self.assertRaises(TimeoutError):
            self.reconcile([])
        self.reconcile([ONE])
        self.assertEqual(self.reported, f"{ONE}:{idle.pid},{TWO}:{busy.pid}")
        self.assertIsNone(busy.poll())
        self.assertIsNone(idle.poll())
        # A new supervisor cannot clean up still-owned workspaces.
        other = pool.ManagedPool(self.directory, self.manager.capacity)
        self.assertEqual(other.inventory(), {ONE: idle.pid, TWO: busy.pid})
        (self.root / "complete").touch()
        self.assertEqual(busy.wait(timeout=8), 0)
        self.assertTrue((self.root / "finished").exists())
        self.reconcile([])
        self.assertEqual(self.reported, f"{ONE}:{idle.pid}")
        self.assertFalse((self.manager.root / TWO).exists())
        self.assertEqual(idle.wait(timeout=8), 0)
        self.reconcile([])
        self.assertEqual(self.reported, "")
        self.assertFalse(list(self.manager.root.iterdir()))
        self.assertTrue((shared / "data").exists())

    def test_unreadable_disk_still_reports_members_and_accepts_drain_before_recovery(self):
        self.manager.capacity = worker.pool_capacity
        member = Mock(pid=1234)
        member.poll.return_value = None
        self.manager.children[ONE] = member
        self.addCleanup(self.manager.children.clear)
        with patch.object(worker, "check_build_environment"), patch.object(worker, "check_memory_capacity"), \
                patch.object(worker, "worker_schema_version", return_value=20), \
                patch.object(worker, "preflight", return_value={"resources": {"hostId": pool.host_id()}}), \
                patch.object(pool, "request", return_value={"enabled": [TWO]}) as request, \
                patch.object(self.manager, "start") as start:
            with patch.object(worker.shutil, "disk_usage", side_effect=OSError("statvfs unavailable")):
                self.manager.reconcile(self.manager.inventory())
            _, route, fields = request.call_args.args
            self.assertEqual(route, "/pool")
            self.assertIn("state=WORKSPACE_UNAVAILABLE", fields)
            self.assertIn(f"processes={ONE}:1234", fields)
            self.assertFalse(any(field.startswith("freeBytes=") for field in fields))
            member.send_signal.assert_called_once_with(pool.signal.SIGUSR1)
            start.assert_not_called()
            with patch.object(worker.shutil, "disk_usage", return_value=Mock(free=8 * 1024**3)):
                self.manager.reconcile(self.manager.inventory())
            self.assertIn("state=READY", request.call_args.args[2])
            start.assert_called_once_with(TWO)


if __name__ == "__main__":
    unittest.main()
