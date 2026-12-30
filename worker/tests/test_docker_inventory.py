"""Validate targeted reclamation without connecting to a Docker daemon."""
from contextlib import ExitStack
import base64
import fcntl
import gzip
import json
import os
from pathlib import Path
import subprocess
import tempfile
import time
import unittest
from unittest.mock import patch

from sspks.runtime import sspks_inventory as inventory, sspks_workspace as runtime, sspks_transport as transport
from sspks.sources import sspks_image_recovery as repair
from sspks.runtime.sspks_reclamation import Reclaimer

TASK = "8400361e-7860-4847-800d-ca347817b42d"
PROJECT = "627456bf-8795-4c18-9eb3-941bb514fcaa"
OTHER = "1a2c17c9-8601-47a9-a929-569077d53986"
IMAGE = "sha256:" + "d" * 64
CONTAINER = "a" * 64
MEMBER = "wi-" + "1" * 20


class InventoryTest(unittest.TestCase):
    def setUp(self):
        stack = ExitStack()
        self.addCleanup(stack.close)
        root = Path(stack.enter_context(tempfile.TemporaryDirectory()))
        stack.enter_context(patch.dict(os.environ, SPK_WORKER_RESOURCE_ROOT=str(root / "cache"),
                                       SPK_CACHE_POOL="test-pool"))
        stack.enter_context(patch("sspks.runtime.sspks_monitor.host_id", return_value="a"*64))
        pool = root / "pool"
        self.folder = pool / MEMBER
        self.folder.mkdir(mode=0o700, parents=True)
        stack.enter_context(patch.dict(os.environ, SPK_WORKER_INSTANCE_ROOT=str(self.folder), SPK_WORKER_NAME=MEMBER))
        self.scope = runtime.managed_scope(self.folder, MEMBER)
        self.state = self.folder / ("sspks-worker-" + self.scope)
        self.state.mkdir(mode=0o700)
        self.owner = Reclaimer(pool)
        self.env = dict(SPK_WORKER_TASK_ID=TASK, SPK_WORKER_PROJECT_ID=PROJECT, SPK_WORKER_CONTAINER_SCOPE=self.scope)
        self.command = dict(id=OTHER, imageId=IMAGE, reference=IMAGE, expiresAt=int(time.time()*1000)+10000)
        self.expires = time.time()-8*86400
        self.used = ""
        self.evidence = [IMAGE, 1024, [], [], TASK]
        self.calls = []
        stack.enter_context(patch.object(subprocess, "run", side_effect=self.docker))

    def docker(self, command, **kwargs):
        self.calls.append(command)
        if command[:3] == ["docker", "image", "inspect"]:
            text = json.dumps(self.evidence)
        elif command[:2] == ["docker", "ps"]:
            text = self.used
        elif command[:3] == ["docker", "image", "rm"]:
            self.assertEqual(command, ["docker", "image", "rm", "--no-prune", IMAGE])
            text = ""
        else:
            self.fail(f"Unexpected Docker operation {command}")
        return subprocess.CompletedProcess(command, 0, text, "")

    def create_trial(self):
        with patch.object(time, "time", return_value=self.expires):
            inventory.register_trial(IMAGE, self.env)

    def test_trial_reuse_needs_local_ownership_same_project_and_exact_composition(self):
        base, node, go = ("sha256:" + value * 64 for value in "abc")
        donors = {"node": node, "go": go}
        with patch.object(time, "time", return_value=self.expires):
            inventory.register_trial(IMAGE, self.env, inventory.composition_key(base, donors))
        self.assertFalse(inventory.reuse_trial(IMAGE, base, donors, dict(self.env, SPK_WORKER_PROJECT_ID=OTHER)))
        self.assertFalse(inventory.reuse_trial(IMAGE, base, dict(reversed(list(donors.items()))), self.env))
        self.assertFalse(inventory.reuse_trial(IMAGE, node, donors, self.env))
        self.evidence[-1] = OTHER
        self.assertFalse(inventory.reuse_trial(IMAGE, base, donors, self.env))
        self.evidence[-1] = TASK
        self.assertTrue(inventory.reuse_trial(IMAGE, base, donors, dict(self.env, SPK_WORKER_TASK_ID=OTHER)))
        self.assertEqual(inventory.reclaim(self.owner, self.command)["state"], "BLOCKED")
        self.assertTrue(inventory.sample(self.owner)["images"][0]["managed"])

    def test_approved_trial_removed_once_only_after_expiry(self):
        self.create_trial()
        self.assertEqual(inventory.reclaim(self.owner, self.command)["state"], "SUCCEEDED")
        self.assertEqual(inventory.reclaim(self.owner, self.command)["state"], "BLOCKED")
        self.assertEqual(sum(command[1:3] == ["image", "rm"] for command in self.calls), 1)

    def test_ownership_usage_and_matching_identity_required(self):
        def blocked():
            self.assertEqual(inventory.reclaim(self.owner, self.command)["state"], "BLOCKED")
            self.assertFalse(any(command[1:3] == ["image", "rm"] for command in self.calls))
        blocked()
        self.create_trial()
        with patch.dict(self.command, expiresAt=0):
            blocked()
        with patch.dict(self.command, reference="latest"):
            blocked()
        with patch.dict(self.command, lastUsedAt=0):
            blocked()
        with patch.dict(os.environ, SPK_BUILDKIT_IMAGE=IMAGE):
            blocked()
        with (self.state / "worker.lock").open("wb") as active:
            fcntl.flock(active.fileno(), fcntl.LOCK_EX)
            blocked()
        for index, value in ((0, "sha256:" + "f"*64), (2, ["app:tag"]), (3, ["app@"+IMAGE]), (4, OTHER)):
            old = self.evidence[index]
            self.evidence[index] = value
            blocked()
            self.evidence[index] = old
        self.used = CONTAINER
        blocked()
        self.used = ""
        inventory.record_image(IMAGE, IMAGE, {**self.env, "SPK_WORKER_PROJECT_ID": OTHER})
        blocked()
        sample = inventory.sample(self.owner)
        self.assertEqual(sample["status"], "READY")
        self.assertCountEqual(sample["images"][0]["projectIds"], [PROJECT, OTHER])
        self.assertFalse(sample["images"][0]["managed"])

    def test_external_untracked_image_is_never_reclaimed(self):
        inventory.record_image(IMAGE, IMAGE, self.env)
        sample = inventory.sample(self.owner)
        self.assertFalse(sample["images"][0]["managed"])
        self.assertEqual(inventory.reclaim(self.owner, self.command)["state"], "BLOCKED")

    def test_complete_snapshot_across_batches_many_projects_and_absent_images(self):
        for index in range(200):
            image = f"sha256:{index:064x}"
            inventory.record_image(image, image, self.env)
        for index in range(128):
            inventory.record_image(IMAGE, IMAGE, {**self.env, "SPK_WORKER_PROJECT_ID": f"{index:036x}"})
        missing = f"sha256:{0:064x}"
        def inspect(batch):
            self.assertLessEqual(len(batch), 64)
            return {image: (500, None) for image in batch if image != missing}
        with patch.object(inventory, "_inspect", side_effect=inspect):
            result = inventory.sample(self.owner)
        self.assertEqual(result["status"], "READY")
        self.assertEqual(len(result["images"]), 200)
        primary = next(item for item in result["images"] if item["imageId"] == IMAGE)
        self.assertEqual(len(primary["projectIds"]), 128)
        self.assertFalse(primary["managed"])
        self.assertTrue((inventory._receipts() / missing[7:]).is_file())
        payload = inventory.payload(result)
        self.assertTrue(payload.startswith("gzip:"))
        self.assertEqual(json.loads(gzip.decompress(base64.b64decode(payload[5:]))), result)
        response = subprocess.CompletedProcess([], 0, '{"code":"0","data":null}\n200', "")
        with patch.object(subprocess, "run", return_value=response) as send:
            transport.request("x", "/pool", ["dockerInventory=" + payload], name="test-mac")
            self.assertNotIn(payload, " ".join(send.call_args.args[0]))
            self.assertIn('form-string = "dockerInventory=' + payload + '"', send.call_args.kwargs["input"])

    def test_old_truncated_receipt_remains_protected_without_disabling_other_images(self):
        self.create_trial()
        entry = inventory._receipts() / IMAGE[7:]
        entry.write_text(json.dumps({**json.loads(entry.read_text()), "truncated": True}))
        sample = inventory.sample(self.owner)
        self.assertEqual(sample["status"], "READY")
        self.assertTrue(sample["images"][0]["incompleteHistory"])
        self.assertFalse(sample["images"][0]["managed"])
        self.assertEqual(inventory.reclaim(self.owner, self.command)["state"], "BLOCKED")

    def test_no_such_image_only_explains_the_exact_missing_id(self):
        other = "sha256:" + "1"*64
        failure = subprocess.CalledProcessError(1, "inspect", output=json.dumps(self.evidence),
                                                 stderr="Error: No such image: " + other)
        with patch.object(inventory, "_docker", side_effect=failure):
            self.assertEqual(list(inventory._inspect([other, IMAGE])), [IMAGE])
            with self.assertRaises(ValueError):
                inventory._inspect([other, IMAGE, "sha256:" + "2"*64])

    def test_registry_pinned_builder_attributed_to_each_project_and_never_reclaimed(self):
        reference = "docker.io/moby/buildkit@sha256:" + "b"*64
        env = dict(self.env, SPK_BUILDKIT_IMAGE=reference)
        with patch.object(inventory, "inspect_cached_image", return_value=(None, IMAGE, repair.worker_target_platform())):
            inventory.record_builder_use(env)
            inventory.record_builder_use(dict(env, SPK_WORKER_PROJECT_ID=OTHER))
        builder = inventory.sample(self.owner)["images"][0]
        self.assertTrue(builder["builder"])
        self.assertEqual(builder["reference"], reference)
        self.assertCountEqual(builder["projectIds"], [PROJECT, OTHER])
        self.assertEqual(inventory.reclaim(self.owner, self.command)["state"], "BLOCKED")

    def test_builder_maintenance_and_step_share_one_protected_receipt_with_backup(self):
        def backup(*_):
            (repair.backup_root() / (IMAGE[7:] + ".tar")).write_bytes(b"backup")
        with patch.dict(os.environ, SPK_BUILDKIT_IMAGE=IMAGE), patch.object(repair, "backup", side_effect=backup), \
                patch.object(repair, "inspect_cached_image", return_value=(None, IMAGE, repair.worker_target_platform())):
            repair.maintain_builder()
            self.assertTrue(inventory.sample(self.owner)["images"][0]["builder"])
            inventory.record_builder_use({**self.env, "SPK_BUILDKIT_IMAGE": IMAGE})
            repair.maintain_builder()
        sample = inventory.sample(self.owner)
        self.assertEqual(len(sample["images"]), 1)
        builder = sample["images"][0]
        self.assertEqual(builder["projectIds"], [PROJECT])
        self.assertFalse(builder["managed"])
        self.assertEqual((builder["bytes"], builder["backupBytes"]), (1024, 6))

    def test_container_inventory_checks_all_batches_and_rejects_silent_gaps(self):
        ids = [f"{index:064x}" for index in range(260)]
        def inspect(*command):
            if command[0] == "ps":
                return "\n".join(ids)
            batch = command[4:]
            self.assertLessEqual(len(batch), 64)
            return "\n".join(json.dumps([cid, IMAGE, "running", self.scope, PROJECT, TASK, "step"])
                             for cid in batch)
        with patch.object(inventory, "_docker", side_effect=inspect):
            report = inventory.sample(self.owner)
        self.assertEqual(len(report["containers"]), len(ids))
        self.assertEqual(report["status"], "READY")
        with patch.object(inventory, "_docker", side_effect=[CONTAINER, ""]):
            self.assertNotEqual(inventory.sample(self.owner)["status"], "READY")

    def test_pool_scope_filters_and_docker_outage(self):
        states = [json.dumps([container, IMAGE, "exited", scope, PROJECT, TASK, "builder"])
                  for container, scope in ((CONTAINER, self.scope), ("f"*64, "b"*24))]
        with patch.object(inventory, "_docker", side_effect=[CONTAINER + "\n" + "f"*64, "\n".join(states)]):
            report = inventory.sample(self.owner)
        self.assertEqual(report["status"], "READY")
        self.assertEqual(report["containers"], [dict(id=CONTAINER, imageId=IMAGE, projectId=PROJECT,
                                                     taskId=TASK, role="builder", state="exited")])
        with patch.object(inventory, "_docker", side_effect=TimeoutError()):
            self.owner.refresh()
        self.assertEqual(self.owner.observation()[0]["status"], "UNAVAILABLE")

    def test_receipt_survives_lost_ack_and_success_resamples(self):
        self.create_trial()
        self.owner.refresh()
        self.assertTrue(self.owner.observation()[0]["images"][0]["managed"])
        self.owner.acknowledge(None, self.command)
        self.owner.close()
        observed, receipt = self.owner.observation()
        self.assertEqual(observed["images"], [])
        self.assertEqual(receipt, {"id": OTHER, "imageId": IMAGE, "state": "SUCCEEDED"})
        self.assertIs(self.owner.observation()[1], receipt)
        self.owner.acknowledge(receipt, None)
        self.assertIsNone(self.owner.observation()[1])

    def test_unknown_or_manually_tagged_image_does_not_acquire_ownership(self):
        with patch.dict(self.env, SPK_WORKER_CONTAINER_SCOPE="e"*24):
            self.create_trial()
        self.assertFalse(inventory.sample(self.owner)["images"][0]["managed"])
        self.assertEqual(inventory.reclaim(self.owner, self.command)["state"], "BLOCKED")

    def test_scoped_cleanup_never_forces_running_containers(self):
        for state, removable in (("running",False),("paused",False),("created",True),("exited",True)):
            with self.subTest(state=state), patch.object(subprocess,"run") as run:
                run.side_effect = [subprocess.CompletedProcess([],0,CONTAINER),
                                   subprocess.CompletedProcess([],0,f"{self.scope} {state}"),
                                   subprocess.CompletedProcess([],0)]
                if removable:
                    self.assertEqual(runtime.remove_scoped_containers(self.scope), 1)
                    self.assertEqual(run.call_args.args[0], ["docker","rm","-v",CONTAINER])
                else:
                    with self.assertRaises(RuntimeError):
                        runtime.remove_scoped_containers(self.scope)
                    self.assertEqual(run.call_count, 2)
