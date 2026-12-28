"""Offline tests for policy hand-off, concurrent workers and explicitly pinned inputs."""
import hashlib
import io
import json
import os
from pathlib import Path
import subprocess
import tempfile
import time
import unittest
from unittest.mock import Mock, patch

from tests.test_build_worker import worker
from sspks.sources import sspks_downloads as downloads
from sspks.runtime import sspks_pool as pool
from sspks.runtime.sspks_core import DependencyArchiveError, stage_log_report
from sspks.sources.sspks_resources import Adapters, POLICY, SOURCE, claimed_inputs, resource_cache_root, retry_transient


class Response(io.BytesIO):
    def __init__(self, body=b"", status=200, **headers):
        super().__init__(body)
        self.status = status
        self.headers = headers

    def getheader(self, key, default=None):
        return self.headers.get(key, default)


class ResourceTest(unittest.TestCase):
    def setUp(self):
        directory = tempfile.TemporaryDirectory()
        self.addCleanup(directory.cleanup)
        self.root = Path(directory.name)
        self.cache = self.root / "resources"
        env = patch.dict(os.environ, SPK_WORKER_RESOURCE_ROOT=str(self.cache), SPK_WORKER_MIN_FREE_BYTES="1",
                         SPK_WORKER_DOWNLOAD_HOSTS="downloads.example.org")
        env.start()
        self.addCleanup(env.stop)
        self.data = b"this is the exact file"
        self.digest = "sha256:" + hashlib.sha256(self.data).hexdigest()
        self.asset = {"name": "binary.zip", "size": len(self.data), "digest": self.digest}
        self.task = {"projectId": "public", "repository": "https://github.com/org/project.git",
                     "refName": "v1.0", "releaseAssets": [self.asset]}
        self.addCleanup(SOURCE.reset, SOURCE.set(self.task))
        self.addCleanup(POLICY.reset, POLICY.set({"maxAttempts": 2, "resume": True}))
        self.release = "#!/bin/sh\n# sspks-release=binary.zip\nunzip $SPK_RESOURCES/binary.zip"
        self.url = f"# sspks-https=binary.zip {len(self.data)} {self.digest} https://downloads.example.org/pkg"
        self.env = {}
        self.log = self.root / "step.log"
        self.client = Mock()
        stub = patch.object(downloads, "https_client", return_value=self.client)
        self.open = stub.start()
        self.addCleanup(stub.stop)

    def stage(self, command, index=1):
        downloads.stage_downloads({"command": command}, self.root, index, self.env, time.monotonic() + 10, self.log)

    def test_release_only_on_request_cache_rechecked_and_scoped(self):
        self.stage("true")
        self.open.assert_not_called()
        redirect = Response(status=302, Location="https://release-assets.githubusercontent.com/path?sig=opaque")
        self.client.getresponse.side_effect = [redirect, Response(self.data), Response(self.data), Response(self.data)]
        self.stage(self.release)
        self.assertEqual(self.client.request.call_args_list[0].args,
                         ("GET", "/org/project/releases/download/v1.0/binary.zip"))
        self.assertEqual(self.client.request.call_args_list[1].args, ("GET", "/path?sig=opaque"))
        self.assertNotIn("opaque", self.log.read_text())
        mounted = Path(self.env["SPK_WORKER_RESOURCES"]) / self.asset["name"]
        self.assertEqual(mounted.read_bytes(), self.data)
        self.assertEqual(mounted.stat().st_mode & 0o777, 0o444)
        self.stage(self.release, 2)
        self.assertEqual(self.open.call_count, 2)
        entry = next((self.cache / "downloads").glob("[a-f0-9]*"))
        entry.write_bytes(b"X" * len(self.data))
        self.stage(self.release, 3)
        self.assertEqual(self.open.call_count, 3)
        self.task["projectId"] = "other"
        self.stage(self.release, 4)
        self.assertEqual(self.open.call_count, 4)

    @patch("time.sleep")
    def test_range_transfer_and_server_ignoring_range(self, sleep):
        for n, reply in enumerate((Response(self.data[4:], 206,
                                            **{"Content-Range": f"bytes 4-{len(self.data)-1}/{len(self.data)}"}),
                                   Response(self.data))):
            self.task["projectId"] = str(n)
            self.client.getresponse.side_effect = [Response(self.data[:4]), reply]
            self.stage(self.url, n + 1)
            self.assertEqual(self.client.request.call_args.kwargs["headers"]["Range"], "bytes=4-")
            self.assertEqual((Path(self.env["SPK_WORKER_RESOURCES"]) / "binary.zip").read_bytes(), self.data)
        self.assertEqual(sleep.call_count, 2)

    def test_disallowed_pin_redirect_replay_and_corrupt_responses_do_not_retry(self):
        for command in [self.url.replace("https://", "http://"), self.url + "?token=untrusted",
                        self.url.replace("downloads.example.org", "127.0.0.1"),
                        self.url.replace("binary.zip", "../other"), self.release.replace("binary.zip", "absent.zip"),
                        self.url + "\n" + self.url]:
            with self.assertRaises(DependencyArchiveError):
                self.stage(command)
        self.task["replay"] = True
        with self.assertRaises(DependencyArchiveError):
            self.stage(self.url)
        self.open.assert_not_called()
        self.task["replay"] = False
        self.client.getresponse.side_effect = [Response(status=302, Location="https://example.org/untrusted"),
                                               Response(b"X" * len(self.data)), Response(status=403)]
        for n in range(3):
            with self.assertRaises(DependencyArchiveError):
                self.stage(self.release, n)
            self.assertNotIn("SPK_WORKER_RESOURCES", self.env)
            self.assertEqual(self.open.call_count, n+1)
        self.assertFalse(list((self.cache / "downloads").glob("*.part")))

    def test_policy_override_private_directory_and_no_cache(self):
        task = claimed_inputs({}, {"gitFetchSettings": {"maxAttempts": 2, "lowSpeedSeconds": 40},
                                   "resourceFetchSettings": {"maxAttempts": 1, "cacheEnabled": False}})
        self.assertEqual(task["gitFetchSettings"], {"maxAttempts": 1, "lowSpeedSeconds": 40, "cacheEnabled": False})
        POLICY.set(task["resourceFetchSettings"])
        self.client.getresponse.side_effect = [Response(self.data), Response(self.data)]
        self.stage(self.url)
        self.stage(self.url, 2)
        self.assertEqual(self.open.call_count, 2)
        self.assertFalse(self.cache.exists())
        self.cache.symlink_to(self.root)
        with self.assertRaises(ValueError):
            resource_cache_root()
        with self.assertRaises(ValueError):
            Adapters({"safe": lambda: None}).acquire("importlib")

    @patch("time.sleep")
    def test_policy_backoff_and_deadline(self, sleep):
        POLICY.set({"maxAttempts": 3, "backoff": "fixed"})
        call = Mock(side_effect=TimeoutError("temporary"))
        with self.assertRaises(TimeoutError):
            retry_transient(call, time.monotonic() + 30, lambda _: None, TimeoutError)
        self.assertEqual([c.args for c in sleep.call_args_list], [(1,), (1,)])
        with self.assertRaises(TimeoutError):
            retry_transient(call, time.monotonic() + .5, lambda _: None, TimeoutError)
        self.assertEqual(call.call_count, 4)

    @patch("time.sleep")
    @patch.object(worker, "prepare_image")
    def test_standalone_image_lease_obeys_retry_limit(self, prepare, sleep):
        previous = POLICY.get()
        prepare.side_effect = [{"failure": "REGISTRY_UNAVAILABLE"}, {"failure": "REGISTRY_AUTH"}]
        result = worker.prewarm_image("image", self.root, {"maxAttempts": 4})
        self.assertEqual(result, {"failure": "REGISTRY_AUTH"})
        self.assertEqual(prepare.call_count, 2)
        sleep.assert_called_once_with(1)
        self.assertIs(POLICY.get(), previous)
        prepare.side_effect = [{"failure": "PULL_TIMEOUT"}]
        result = worker.prewarm_image("image", self.root, {"maxAttempts": 1})
        self.assertEqual(result, {"failure": "PULL_TIMEOUT"})

    def test_failure_is_one_phase_with_the_transfer_log(self):
        task = {"id": "test", "executionBudget": {"revision": 1}}
        def fail(*args, **kwargs):
            (self.root / "fetch-source.log").write_text("interrupted\n")
            raise subprocess.CalledProcessError(128, ["git"], output=b"curl 56")
        with patch.object(worker, "build", side_effect=fail), patch.object(worker, "execution_budget",
                                                                          return_value={"buildSeconds": 60}):
            _, result = worker.execute_attempt(self.root, task, None, None, lambda: None, None)
        self.assertEqual(result["failureStage"], "source-transient")
        self.assertEqual([part.split(":")[0] for part in result["phaseTrace"]],
                         ["claimed", "source-transient", "attempt-end"])
        preview = json.loads(stage_log_report(self.root, result["phaseTrace"]).read_text())
        self.assertIn("interrupted", preview["source-transient"])


class PoolTest(unittest.TestCase):
    def test_concurrent_registered_workers_get_private_state_and_credentials(self):
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            new = root / "workers"
            pool.init_pool(new, 2)
            with self.assertRaises(ValueError):
                pool.init_pool(new, 2)
            registrations = (new / "registrations.env").read_text().strip().split("=", 1)[1]
            expected = dict(pair.split("=") for pair in registrations.split(","))
            # Each child must see the other worker before exiting. No Docker or live API required.
            (root / "build-worker.py").write_text("""
import os, time
from pathlib import Path
from sspks.runtime.sspks_workspace import worker_state
from sspks.runtime.sspks_transport import worker_api
name, _ = worker_api()
assert "SPK_WORKER_POOL" not in os.environ and "SPK_WORKER_REGISTRATIONS" not in os.environ
state, scope = worker_state()
password = (Path(os.environ["CREDENTIALS_DIRECTORY"]) / "worker-password").read_text().strip()
here = Path(__file__).parent
(here / (name + ".result")).write_text(scope + "/" + password)
for _ in range(100):
    if len(list(here.glob("*.result"))) == 2:
        break
    time.sleep(.04)
else:
    raise RuntimeError("workers did not overlap")
""")
            with patch.object(pool, "INSTALL_DIR", root), patch.dict(
                    os.environ, TMPDIR=tmp, SPK_WORKER_POOL=str(new), SPK_WORKER_REGISTRATIONS=registrations,
                    PYTHONPATH=str(Path(__file__).resolve().parents[1])):
                self.assertEqual(pool.run_pool(new, once=True), 0)
            scopes = set()
            for name, secret in expected.items():
                scope, password = (root / (name + ".result")).read_text().split("/")
                self.assertEqual(secret, password)
                self.assertTrue((root / ("sspks-worker-" + scope)).is_dir())
                scopes.add(scope)
            self.assertEqual(len(scopes), 2)
            password = new / "worker-1/worker-password"
            password.write_text(expected["worker-2"])
            with self.assertRaises(ValueError):
                pool.pool_members(new)
            password.chmod(0o644)
            with self.assertRaises(ValueError):
                pool.pool_members(new)
