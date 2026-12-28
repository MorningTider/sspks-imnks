"""Managed pools create real ephemeral processes, independent of the fixed pool."""
import json
import os
from pathlib import Path
import stat
import subprocess
import tempfile
import time
import unittest
from unittest.mock import patch

import sspks_pool as pool
import sspks_transport as transport
from test_build_worker import worker


ONE = "wi-" + "a" * 20
TWO = "wi-" + "b" * 20


class ManagedPoolTest(unittest.TestCase):
    def setUp(self):
        temp = tempfile.TemporaryDirectory()
        self.addCleanup(temp.cleanup)
        self.root = Path(temp.name).resolve()
        self.directory = self.root / "account"
        pool.init_manager(self.directory, "test-mac")
        self.enterContext(patch.object(tempfile, "gettempdir", return_value=str(self.root)))
        self.enterContext(patch.dict(os.environ, {
            "SPK_WORKER_POOL_MODE": "managed", "SPK_POOL_MANAGERS": "private-manager",
            "SPK_WORKER_REGISTRATIONS": "private-workers", "SPK_WORKER_PASSWORD": "private-password",
            "SPK_WORKER_POOL": str(self.directory), "TMPDIR": str(self.root),
            "PATH": f"{self.root}:/usr/bin:/bin", "HOME": str(self.root),
        }, clear=True))
        self.manager = pool.ManagedPool(self.directory, lambda: {"resources": {}, "state": "READY"})
        self.addCleanup(pool.stop_children, self.manager.children)
        self.enabled = []
        self.provision = {}
        self.enterContext(patch.object(pool, "request", side_effect=self.control))

    def control(self, password, route, fields, *, name, timeout, instance_password=None):
        self.assertEqual(name, "test-mac")
        self.assertEqual(password, self.manager.password)
        values = dict(f.split("=", 1) for f in fields)
        self.assertEqual(values["hostId"], pool.host_id())
        if route == "/pool":
            self.assertNotIn("members", values)
            self.assertEqual(json.loads(values["resources"]), {})
            self.reported = values["processes"]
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

    def test_malformed_or_offline_manager_never_launches_fallback_members(self):
        with patch.object(pool, "spawn") as start:
            for plan in (None, ["../../other"], ["test-mac"], [ONE, ONE], [ONE, 1],
                         ["wi-%020x" % i for i in range(17)]):
                with self.assertRaises(ValueError):
                    self.reconcile(plan)
            with patch.object(pool, "request", side_effect=transport.WorkerApiError(403, "forbidden")), \
                    self.assertRaises(transport.WorkerApiError):
                self.reconcile([ONE])
            with patch.object(pool, "request", side_effect=[{"enabled": [ONE]}, TimeoutError()]), \
                    self.assertRaises(TimeoutError):
                self.reconcile([ONE])
            start.assert_not_called()
        self.assertEqual(list(self.manager.root.iterdir()), [])

    def test_manager_advertises_resources_without_executors(self):
        with patch.object(worker, "check_build_environment"), patch.object(worker, "check_memory_capacity"), \
                patch.object(worker, "worker_schema_version", return_value=20), \
                patch.object(worker, "preflight", return_value={"resources": {"hostId": pool.host_id()}}):
            values = worker.pool_capacity()
            self.assertEqual(values["state"], "READY")
            self.assertEqual(values["pipelineSchemaVersion"], 20)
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


if __name__ == "__main__":
    unittest.main()
