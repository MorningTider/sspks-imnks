"""A host pool outlives its members. Tests use temporary roots and no external downloads."""

from concurrent.futures import ThreadPoolExecutor
import hashlib
import os
from pathlib import Path
import shutil
import tempfile
import time
import unittest
from unittest.mock import patch

from sspks.build import sspks_auto_dependencies as auto
from sspks.sources import sspks_cache as cache
from sspks.build import sspks_steps as steps
from sspks.sources.sspks_git_cache import partition_lock
from sspks.sources.sspks_resources import POLICY, SOURCE, private_directory, resource_cache_root


class SharedCacheTest(unittest.TestCase):
    def setUp(self):
        self.home = Path(self.enterContext(tempfile.TemporaryDirectory())).resolve()
        self.enterContext(patch.dict(os.environ, SPK_CACHE_POOL="east", SPK_CACHE_LIMIT_MIB="4096",
                                     SPK_CACHE_RETENTION_DAYS="7", SPK_WORKER_LAYER_CACHE_MIB="4096",
                                     SPK_WORKER_RESOURCE_ROOT=str(self.home / "resources")))
        self.addCleanup(POLICY.reset, POLICY.set({}))
        self.addCleanup(SOURCE.reset, SOURCE.set({"gitCredentialId": "private"}))
        self.root = resource_cache_root()
        self.env = {"SPK_WORKER_CACHE_SCOPE": "proj/rev1", "SPK_WORKER_TARGET_PLATFORM": "linux/amd64"}
        self.step = {"executor": "buildkit-shell", "command": "# sspks-cache=project\ndocker buildx build ."}

    def directory(self, name):
        work = self.home / name / "attempt"
        work.mkdir(parents=True)
        return work

    def test_mount_reused_across_destroyed_instances_and_isolated_by_scope(self):
        first = self.directory("instance-one")
        slot = steps.prepare_layer_cache(self.step, first, dict(self.env), 1)
        (slot.staged / "1").mkdir()
        (slot.staged / "1/index.json").write_text('{"schemaVersion":2,"manifests":[{}]}')
        steps.promote_layer_cache(slot)
        shutil.rmtree(first.parent)
        self.assertTrue(slot.current.is_dir())
        second = self.directory("instance-two")
        env = dict(self.env)
        cached = steps.prepare_layer_cache(self.step, second, env, 1)
        self.assertEqual(env["SPK_LAYER_IMPORT"], str(slot.current))
        self.assertIsNone(steps.prepare_layer_cache(self.step, second, dict(self.env), 2))
        cache.prune_kind(slot.current.parent, 0)
        self.assertTrue(slot.current.is_dir())  # never evict an in-use mount
        steps.promote_layer_cache(cached)
        for index, extra in enumerate(({"SPK_WORKER_CACHE_SCOPE": "proj/rev2"},
                                       {"SPK_WORKER_CACHE_SCOPE": "second/rev1"},
                                       {"SPK_WORKER_TARGET_PLATFORM": "linux/arm64"},
                                       {"SPK_BUILDKIT_IMAGE": "other"}), 3):
            env = {**self.env, **extra}
            isolated = steps.prepare_layer_cache(self.step, second, env, index)
            self.assertNotIn("SPK_LAYER_IMPORT", env)
            steps.promote_layer_cache(isolated)
        SOURCE.set({"gitCredentialId": "other"})
        isolated = steps.prepare_layer_cache(self.step, second, dict(self.env), 7)
        self.assertNotEqual(isolated.current, slot.current)
        steps.promote_layer_cache(isolated)
        self.assertEqual(cache.maintain(), {"cacheHits": 1, "cacheMisses": 6, "cacheBytesRemoved": 0})
        self.assertEqual(sum(cache.maintain().values()), 0)
        POLICY.set({"cacheEnabled": False})
        self.assertIsNone(steps.prepare_layer_cache(self.step, second, dict(self.env), 8))

    def test_sweep_respects_git_locks_and_other_pools(self):
        root = private_directory(self.root / "git")
        key = "a" * 64
        repo = private_directory(root / key)
        (repo / "file").write_bytes(b"repository")
        os.utime(repo, (1, 1))
        other = self.home / "user-files"
        other.write_bytes(b"private")
        link = root / ("b" * 64)
        link.symlink_to(other)
        with patch.dict(os.environ, SPK_CACHE_POOL="west"):
            self.assertNotEqual(self.root, resource_cache_root())
            self.assertEqual(sum(cache.maintain().values()), 0)
        with partition_lock(root, key, time.monotonic() + 5):
            self.assertEqual(sum(cache.maintain().values()), 0)
            self.assertTrue(repo.exists())
        with patch.dict(os.environ, SPK_CACHE_RETENTION_DAYS="3"):
            self.assertEqual(cache.maintain()["cacheBytesRemoved"], len(b"repository"))
        self.assertFalse(repo.exists())
        self.assertTrue(link.is_symlink())
        self.assertTrue(other.exists())

    def test_lru_across_downloads_and_automatic_dependencies(self):
        old = private_directory(self.root / "downloads") / ("a" * 64 + ".part")
        new = private_directory(self.root / "auto-dependencies") / ("b" * 64)
        old.write_bytes(b"abc")
        os.utime(old, (time.time()-90, time.time()-90))
        new.write_bytes(b"defg")
        self.assertEqual(cache._sweep(self.root, 4, cache.ttl()), 3)
        self.assertFalse(old.exists())
        self.assertTrue(new.exists())
        with cache.lease(new):
            self.assertEqual(cache._sweep(self.root, 0, cache.ttl()), 0)
        self.assertEqual(cache._sweep(self.root, 0, cache.ttl()), 4)

    def test_concurrent_dependencies_reverify_and_share_only_verified_files(self):
        payload = b"correct"
        folder = private_directory(self.root / "auto-dependencies")
        blob = auto.Blob("lib.zip", auto.NPM, "/example/one.zip", hashlib.sha256(payload).hexdigest())

        def fetch(host, resource, deadline, limit, write, *, base=None):
            time.sleep(.1)
            write(payload)

        def populate(index):
            target = self.directory(f"worker-{index}")
            stage = auto.Stage(target, folder, time.monotonic()+10, "same-namespace", shared=True)
            stage.materialize(blob)
            self.assertEqual((target / blob.path).read_bytes(), payload)

        with patch.object(auto, "fetch", side_effect=fetch) as download, ThreadPoolExecutor(max_workers=3) as pool:
            list(pool.map(populate, range(3)))
            download.assert_called_once()
            next(folder.iterdir()).write_bytes(b"corrupt")
            populate(4)
            self.assertEqual(download.call_count, 2)
        self.assertEqual(cache.maintain(), {"cacheHits": 2, "cacheMisses": 2, "cacheBytesRemoved": len(b"corrupt")})

    def test_policy_write_failure_preserves_previous_live_budget(self):
        cache.maintain()
        with patch.dict(os.environ, SPK_CACHE_LIMIT_MIB="256", SPK_CACHE_RETENTION_DAYS="2"):
            with patch.object(cache.os, "replace", side_effect=OSError("volume full")), self.assertRaises(OSError):
                cache.maintain()
            with patch.dict(os.environ, SPK_WORKER_INSTANCE_ROOT=str(self.home / "running")):
                self.assertEqual(cache.byte_limit(8192 * cache.MIB), 4096 * cache.MIB)
                self.assertEqual(cache.ttl(), 7 * 86400)
            cache.maintain()
            self.assertFalse((self.root / ".cache-policy.new").exists())

    def test_running_members_pick_up_new_budgets_without_restart(self):
        cache.maintain()
        with patch.dict(os.environ, SPK_CACHE_LIMIT_MIB="256", SPK_CACHE_RETENTION_DAYS="2"):
            cache.maintain()
        with patch.dict(os.environ, SPK_WORKER_INSTANCE_ROOT=str(self.home / "running")):
            self.assertEqual(cache.byte_limit(4096 * cache.MIB), 256 * cache.MIB)
            self.assertEqual(cache.byte_limit(128 * cache.MIB), 128 * cache.MIB)
            self.assertEqual(cache.ttl(), 2 * 86400)

    def test_legacy_pool_not_subject_to_managed_eviction(self):
        with patch.dict(os.environ, SPK_CACHE_POOL=""):
            self.assertEqual(resource_cache_root(), self.home / "resources")
            cache.account(hits=1)
            self.assertEqual(sum(cache.maintain().values()), 0)
