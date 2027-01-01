"""A host pool outlives its members. Tests use temporary roots and no external downloads."""

from concurrent.futures import ThreadPoolExecutor
import hashlib
import os
from pathlib import Path
import shutil
import subprocess
import sys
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

    def docker_client(self, command, *, cache=True, authorize=False, mount=False):
        root = self.directory(f"client-{cache}-{authorize}-{mount}")
        script = (Path(__file__).resolve().parents[1] / "build-application.sh").read_text()
        script = script[:script.index("\n# Only automatic mounts")]
        for name in ("stage-command", "spk-cache-in", "spk-cache-out", "tmp/spk-docker", "sspks-buildkit-pnpm.py"):
            script = script.replace("/" + name, str(root / Path(name).name))
        if cache:
            (root / "spk-cache-out").mkdir()
            (root / "spk-cache-in/1").mkdir(parents=True)
            (root / "spk-cache-in/1/index.json").write_text("{}")
        if mount:
            (root / "sspks-buildkit-pnpm.py").write_text("""
import os, sys
from pathlib import Path
assert sys.flags.isolated and os.path.isabs(sys.argv[1])
Path('helper').write_text(sys.argv[1])
os.execv(sys.argv[1], sys.argv[1:])
""")
        (root / "stage-command").write_text(command)
        docker = root / "docker"
        docker.write_text('#!/bin/bash\nif [[ "$2" == build ]]; then printf "%s\\n" "$@" >> "$TEST/args"; fi\n')
        docker.chmod(0o700)
        env = dict(PATH=f"{root}:{Path(sys.executable).parent}:/bin:/usr/bin", TEST=str(root),
                   SPK_STAGE_EXECUTOR="buildkit-shell")
        if authorize:
            env["SPK_BUILDKIT_PNPM"] = "1"
        subprocess.run(["/bin/bash", "-c", script + "\nbuild_custom\n", "bash", "custom", "dist", root / "payload"],
                       cwd=root, env=env, check=True, capture_output=True, text=True)
        return root, (root / "args").read_text().splitlines()

    def test_worker_helper_uses_real_client_with_and_without_layer_cache(self):
        for cache in (True, False):
            root, args = self.docker_client("""
python3 -I -c 'import subprocess; subprocess.run(["docker","buildx","build","child directory"], check=True)'
""", cache=cache, authorize=True, mount=True)
            self.assertEqual((root / "helper").read_text(), str(root / "docker"))
            self.assertEqual("--cache-to" in args, cache)
            self.assertEqual(args[:2], ["buildx", "build"])
            self.assertEqual(args[-1], "child directory")

    def test_worker_helper_requires_authorization_before_the_stage_and_mounted_file(self):
        for options in (dict(authorize=True), dict(mount=True), dict(cache=False)):
            root, args = self.docker_client("SPK_BUILDKIT_PNPM=1 docker buildx build .", **options)
            self.assertFalse((root / "helper").exists())
            self.assertEqual(args[-1], ".")

    def test_project_cache_reaches_python_and_shell_children(self):
        root, args = self.docker_client("""
python3 -I -c 'import subprocess; subprocess.run(["docker","buildx","build","child directory"], check=True)'
docker buildx build --target stage .
""")
        self.assertEqual(args, ["buildx", "build", "--cache-to",
                                f"type=local,dest={root}/spk-cache-out/1,mode=max,ignore-error=true",
                                "--cache-from", f"type=local,src={root}/spk-cache-in/1", "child directory",
                                "buildx", "build", "--cache-to",
                                f"type=local,dest={root}/spk-cache-out/2,mode=max,ignore-error=true",
                                "--target", "stage", "."])

    def test_no_cache_or_explicit_buildx_options_take_precedence(self):
        root, args = self.docker_client("""
docker buildx build --no-cache .
docker buildx build --cache-to=type=local,dest=ours .
docker buildx build --cache-from 'type=local,src=input cache' .
""")
        self.assertEqual(list((root / "spk-cache-out").iterdir()), [])
        self.assertEqual(args, ["buildx", "build", "--no-cache", ".",
                                "buildx", "build", "--cache-to=type=local,dest=ours", ".",
                                "buildx", "build", "--cache-from", "type=local,src=input cache", "."])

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

    def test_automatic_cache_requires_a_pinned_approved_build_and_respects_policy(self):
        work = self.directory("automatic")
        step = dict(self.step, command="python3 pack.py", autoToolchain="buildkit",
                    toolchainLock="linux/amd64;docker=27.0.0;python=3.12.1")
        with patch.dict(os.environ, SPK_BUILDKIT_PROJECT_CACHE="false"):
            self.assertIsNone(steps.prepare_layer_cache(step, work, dict(self.env), 1))
        with patch.dict(os.environ, SPK_BUILDKIT_PROJECT_CACHE="true"):
            for override in ({"autoToolchain": None}, {"toolchainLock": None}, {"executor": "shell"}):
                self.assertIsNone(steps.prepare_layer_cache({**step, **override}, work, dict(self.env), 1))
            for flag in ({"SPK_WORKER_PROJECT_TRIAL": "1"}, {"SPK_WORKER_REPLAY": "1"},
                         {"SPK_WORKER_CACHE_SCOPE": ""}):
                self.assertIsNone(steps.prepare_layer_cache(step, work, {**self.env, **flag}, 1))
            first = steps.prepare_layer_cache(step, work, dict(self.env, SPK_SOURCE_COMMIT="a"*40), 1)
            (first.staged / "1").mkdir()
            (first.staged / "1/index.json").write_text('{"schemaVersion":2,"manifests":[{}]}')
            steps.promote_layer_cache(first)
            later = dict(self.env, SPK_SOURCE_COMMIT="b"*40)
            slot = steps.prepare_layer_cache(step, work, later, 2)
            self.assertEqual(later["SPK_LAYER_IMPORT"], str(first.current))
            steps.promote_layer_cache(slot)
            POLICY.set({"cacheEnabled": False})
            self.assertIsNone(steps.prepare_layer_cache(step, work, dict(self.env), 3))

    def test_corrupt_previous_layer_index_is_rebuilt_without_import(self):
        work = self.directory("repair")
        prior = steps.prepare_layer_cache(self.step, work, dict(self.env), 1)
        (prior.staged / "1").mkdir()
        (prior.staged / "1/index.json").write_text('{"schemaVersion":2,"manifests":[{}]}')
        steps.promote_layer_cache(prior)
        (prior.current / "1/index.json").write_text("{")
        env = dict(self.env)
        cold = steps.prepare_layer_cache(self.step, work, env, 2)
        self.assertNotIn("SPK_LAYER_IMPORT", env)
        (cold.staged / "1").mkdir()
        (cold.staged / "1/index.json").write_text('{"schemaVersion":2,"manifests":[{}]}')
        steps.promote_layer_cache(cold)
        restored = dict(self.env)
        warm = steps.prepare_layer_cache(self.step, work, restored, 3)
        self.assertEqual(restored["SPK_LAYER_IMPORT"], str(prior.current))
        steps.promote_layer_cache(warm)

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
