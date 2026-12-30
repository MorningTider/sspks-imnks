"""Exercise production Git commands against a local upload-pack without network access."""

import hashlib
import os
from pathlib import Path
import shlex
import shutil
import subprocess
import sys
import tempfile
import threading
import time
import unittest
from unittest.mock import patch

from sspks.sources.sspks_git_acquire import Git
from sspks.sources.sspks_git_cache import partition_lock, prune, scope_key
from sspks.sources.sspks_sources import fetch_pinned_source, source_failure


class GitAcquisitionTest(unittest.TestCase):
    def setUp(self):
        temporary = tempfile.TemporaryDirectory()
        self.addCleanup(temporary.cleanup)
        self.root = Path(temporary.name).resolve()
        self.remote = self.root / "remote"
        self.remote.mkdir()
        self.cache = self.root / "resources"
        self.env = {"PATH": os.environ["PATH"], "HOME": str(self.root), "GIT_CONFIG_GLOBAL": "/dev/null",
                    "GIT_CONFIG_NOSYSTEM": "1", "GIT_TERMINAL_PROMPT": "0"}
        config = patch.dict(os.environ, {**self.env, "SPK_WORKER_RESOURCE_ROOT": str(self.cache),
                                          "SPK_WORKER_MIN_FREE_BYTES": "1"}, clear=True)
        config.start()
        self.addCleanup(config.stop)
        self.git("init", "--quiet", "--template=")
        self.git("config", "uploadpack.allowFilter", "true")
        self.git("config", "uploadpack.allowAnySHA1InWant", "true")
        for i in range(9):
            (self.remote / f"file-{i}").write_text(f"source {i}")
        self.policy = {"cacheEnabled": True, "incremental": True, "batchEnabled": True,
                       "batchSize": 3, "concurrency": 1, "adaptive": True, "resume": True,
                       "maxAttempts": 1, "archiveFallback": False,
                       "strategies": ["local-cache", "git-batch-fetch", "git-fetch"]}
        self.task = {"repository": "https://git.example.invalid/team/demo", "projectId": "demo",
                     "commitSha": self.commit(), "gitFetchSettings": self.policy}
        self.requests = []
        self.budgets = []
        self.interrupt = False
        self.offline = False
        origin_fetch = Git.remote_fetch
        for reason, detail in (("disconnect", "early EOF"), ("unsupported", "upload-pack: not our ref"),
                               ("reset", "the remote end hung up unexpectedly do-not-record"),
                               ("integrity", "pack checksum mismatch do-not-record; early EOF"),
                               ("certificate", "SSL certificate problem do-not-record; early EOF"),
                               ("auth", "Authentication failed: do-not-record")):
            script = self.root / reason
            script.write_text(f"#!/bin/sh\necho 'fatal: {detail}' >&2\nexit 128\n")
            script.chmod(0o700)

        def transport(git, repo, arguments, *, blobs=False):
            if self.offline:
                raise AssertionError("Unexpected network fetch")
            self.requests.append(("blobs", tuple(arguments[2:])) if blobs else
                                 ("metadata" if "--filter=blob:none" in arguments else "direct", ()))
            self.budgets.append(git.remaining())
            git.transport["GIT_ALLOW_PROTOCOL"] = "file"
            args = [self.remote.as_uri() if part == git.remote else part for part in arguments]
            failure = self.interrupt and self.interrupt(git, arguments, blobs)
            if failure:
                fixture = "disconnect" if failure is True else failure
                args.insert(0, "--upload-pack=" + shlex.quote(str(self.root / fixture)))
            return origin_fetch(git, repo, args, blobs=blobs)

        replacement = patch.object(Git, "remote_fetch", transport)
        replacement.start()
        self.addCleanup(replacement.stop)

    def git(self, *args, repo=None):
        return subprocess.check_output(["git", *args], cwd=repo or self.remote, env=self.env,
                                       text=True, stderr=subprocess.PIPE).strip()

    def commit(self):
        self.git("add", "--all")
        self.git("-c", "user.name=Tester", "-c", "user.email=test@example.invalid", "commit", "-qm", "sample")
        return self.git("rev-parse", "HEAD")

    def acquire(self, name, access=None, *, exact=True):
        workspace = self.root / name
        workspace.mkdir()
        with tempfile.TemporaryFile() as lock:
            fetch_pinned_source(self.task, workspace, dict(self.env), lock.fileno(), access, require_git_checkout=exact)
        self.assertEqual(self.git("rev-parse", "FETCH_HEAD", repo=workspace), self.task["commitSha"])
        self.git("fsck", "--full", "--no-reflogs", "--no-dangling", self.task["commitSha"], repo=workspace)
        self.assertFalse((workspace / ".git/objects/info/alternates").exists())
        return workspace

    def test_single_component_repository(self):
        self.task["repository"] = "https://git.example.invalid/demo.git"
        self.acquire("single")

    def test_configured_mirror_requires_the_pin_and_never_receives_private_traffic(self):
        folder = self.root / "mirrors"
        folder.mkdir()
        mirror = folder / (hashlib.sha256(self.task["repository"].encode()).hexdigest() + ".git")
        self.git("clone", "--quiet", "--bare", "--no-local", str(self.remote), str(mirror))
        with patch.dict(os.environ, SPK_WORKER_MIRROR_DIRECTORY=str(folder)):
            hit = self.acquire("available")
            self.assertFalse(self.requests)
            log = (hit / "fetch-source.log").read_text()
            self.assertIn("configured local mirror", log)
            self.assertNotIn(str(folder), log)
            self.acquire("private", {"username": "other", "secret": "not-for-mirror"})
            self.assertTrue(self.requests)
            self.requests.clear()
            (self.remote / "new").write_text("new pin")
            self.task["commitSha"] = self.commit()
            miss = self.acquire("unavailable")
            self.assertTrue(self.requests)
            self.assertIn("unavailable in local mirror", (miss / "fetch-source.log").read_text())

    def test_resumes_only_missing_batches_then_offline_cache_hit(self):
        self.interrupt = lambda git, args, blobs: not blobs and "--filter=blob:none" not in args or (
            blobs and len(self.requests) >= 3)
        with self.assertRaises(subprocess.CalledProcessError):
            self.acquire("interrupted")
        self.assertEqual([row[0] for row in self.requests], ["metadata", "blobs", "blobs", "direct"])
        complete = set(self.requests[1][1])
        self.interrupt = False
        # A later lease may prefer regular transfers. A partial inventory
        # must still take precedence over downloading the whole commit again.
        self.policy["strategies"] = ["local-cache", "git-fetch", "git-batch-fetch"]
        self.requests.clear()
        self.acquire("resumed")
        self.assertEqual([kind for kind, _ in self.requests], ["blobs", "blobs"])
        self.assertFalse(complete.intersection(item for _, batch in self.requests for item in batch))
        self.offline = True
        shutil.rmtree(self.remote)
        workspace = self.acquire("offline")
        self.assertIn("Git cache hit", (workspace / "fetch-source.log").read_text())
        shutil.rmtree(self.cache)
        self.assertEqual("source 0", self.git("show", "FETCH_HEAD:file-0", repo=workspace))

    def test_changed_commit_only_downloads_new_blob(self):
        self.acquire("initial")
        self.requests.clear()
        (self.remote / "file-1").write_text("changed")
        self.task["commitSha"] = self.commit()
        self.acquire("next")
        self.assertEqual(self.requests, [("metadata", ()), ("blobs", (self.git("rev-parse", "HEAD:file-1"),))])

    def test_regular_incremental_fetch_and_isolation(self):
        self.policy["strategies"] = ["local-cache", "git-fetch"]
        self.acquire("initial")
        self.acquire("offline")
        (self.remote / "file-1").write_text("changed")
        self.task["commitSha"] = self.commit()
        self.acquire("next")
        self.assertEqual([kind for kind, _ in self.requests], ["direct", "direct"])
        packs = [self.git("verify-pack", "-v", str(idx)) for idx in self.cache.rglob("*.idx")]
        self.assertEqual(sorted(summary.count(" blob ") for summary in packs), [1, 9])
        access = {"username": "private", "secret": "must-not-leak"}
        self.acquire("private", access)
        self.acquire("private-hit", access)
        self.acquire("new-credentials", {**access, "secret": "changed"})
        self.task["projectId"] = "another-project"
        self.acquire("isolated-project", access)
        self.assertEqual(len(self.requests), 5)
        for path in self.cache.rglob("*"):
            if path.is_file():
                self.assertNotIn(b"must-not-leak", path.read_bytes())
                self.assertNotIn(b"Authorization: Basic", path.read_bytes())

    def test_adaptive_split_on_transfer_interruption(self):
        self.policy.update(maxAttempts=2, concurrency=2)
        failed = threading.Event()

        def once(git, args, blobs):
            if blobs and not failed.is_set():
                failed.set()
                return True
            return False

        self.interrupt = once
        with patch.object(Git, "backoff") as backoff:
            self.acquire("split")
        backoff.assert_called_once_with(1)
        self.assertEqual(sorted(len(group) for kind, group in self.requests if kind == "blobs"), [1, 2, 3, 3, 3])

    def test_same_project_concurrent_workers_only_download_once(self):
        from concurrent.futures import ThreadPoolExecutor

        self.policy["strategies"] = ["local-cache", "git-fetch"]
        with ThreadPoolExecutor(max_workers=2) as pool:
            list(pool.map(self.acquire, ("worker-1", "worker-2")))
        self.assertEqual(len(self.requests), 1)

    def test_eviction_skips_active_store(self):
        self.policy["batchEnabled"] = False
        self.acquire("initial")
        key = scope_key(self.task, None, self.policy)
        root = self.cache / "git"
        with partition_lock(root, key, time.monotonic() + 5):
            subprocess.run([sys.executable, "-B", "-c", """
import sys
from pathlib import Path
from sspks.sources.sspks_git_cache import partition_lock
with partition_lock(Path(sys.argv[1]), sys.argv[2], None) as acquired:
    if acquired:
        raise RuntimeError("Another process obtained an active repository lock")
""", str(root), key], cwd=Path(__file__).resolve().parents[1], env=self.env, check=True)
            prune(root, 0)
            self.assertTrue((root / key).is_dir())
        prune(root, 0)
        self.assertFalse((root / key).exists())

    def test_disabled_cache_is_ephemeral_and_batches_still_work(self):
        self.policy["cacheEnabled"] = False
        self.acquire("no-cache")
        self.assertFalse(self.cache.exists())
        self.assertEqual([kind for kind, _ in self.requests], ["metadata", "blobs", "blobs", "blobs"])

    def test_default_direct_interruption_recovers_using_batches(self):
        del self.policy["strategies"]
        self.interrupt = lambda git, args, blobs: len(self.requests) == 1
        self.acquire("recovered")
        self.assertEqual([kind for kind, _ in self.requests], ["direct", "metadata", "blobs", "blobs", "blobs"])
        self.assertLessEqual(self.budgets[0], 300)
        self.assertGreater(self.budgets[1], self.budgets[0])

    def test_server_without_blob_wants_falls_back_to_regular_deadline(self):
        self.interrupt = lambda git, args, blobs: "unsupported" if blobs else False
        self.acquire("unsupported-blobs")
        self.assertEqual([kind for kind, _ in self.requests], ["metadata", "blobs", "direct"])
        self.assertLessEqual(self.budgets[0], 450)
        self.assertGreater(self.budgets[-1], self.budgets[0])
        self.assertFalse(list(self.cache.rglob("partial-*.git")))

    def test_unsupported_batches_restore_unused_direct_attempts(self):
        del self.policy["strategies"]
        self.policy.update(maxAttempts=2, resume=False)
        self.interrupt = lambda git, args, blobs: "unsupported" if blobs else len(self.requests) == 1
        self.acquire("retry")
        self.assertEqual([kind for kind, _ in self.requests], ["direct", "metadata", "blobs", "direct"])

    def test_interrupted_batch_metadata_restores_unused_direct_attempt_before_archive(self):
        self.task["repository"] = "https://github.com/other/source"
        self.policy.update(maxAttempts=2, archiveFallback=True,
                           strategies=["git-fetch", "git-batch-fetch", "source-archive"])
        self.interrupt = lambda *_: "reset" if len(self.requests) <= 3 else False
        with patch("sspks.sources.sspks_sources.prepare_github_source") as archive, patch.object(Git, "backoff"):
            self.acquire("recover", exact=False)
            archive.assert_not_called()
        self.assertEqual([kind for kind, _ in self.requests], ["direct", "metadata", "metadata", "direct"])
        log = (self.root / "recover/fetch-source.log").read_text()
        self.assertNotIn("do-not-record", log)
        self.assertIn("connection interrupted", log)

    def test_integrity_and_certificate_errors_take_precedence_over_transport_errors(self):
        self.task["repository"] = "https://github.com/team/demo"
        self.policy.update(maxAttempts=3, archiveFallback=True, strategies=["git-fetch", "source-archive"])
        for fixture, stage in (("integrity", "source-integrity"), ("certificate", "fetch-source")):
            self.requests.clear()
            self.interrupt = lambda *_: fixture
            with self.subTest(fixture=fixture), patch("sspks.sources.sspks_sources.prepare_github_source") as archive:
                with self.assertRaises(subprocess.CalledProcessError) as rejected:
                    self.acquire("reject-" + fixture, exact=False)
                archive.assert_not_called()
                self.assertEqual(source_failure(rejected.exception), stage)
                self.assertEqual(len(self.requests), 1)
                log = (self.root / ("reject-" + fixture) / "fetch-source.log").read_text()
                self.assertIn(fixture, log)
                self.assertNotIn("do-not-record", log)

    def test_authentication_is_not_retried_or_downgraded(self):
        del self.policy["strategies"]
        self.task["repository"] = "https://github.com/team/demo"
        self.policy.update(maxAttempts=3, archiveFallback=True)
        self.interrupt = lambda *_: "auth"
        with patch("sspks.sources.sspks_sources.prepare_github_source") as archive:
            with self.assertRaises(subprocess.CalledProcessError) as caught:
                self.acquire("denied", exact=False)
            archive.assert_not_called()
        self.assertEqual(source_failure(caught.exception), "source-auth")
        self.assertEqual(len(self.requests), 1)
        self.assertNotIn("do-not-record", (self.root / "denied/fetch-source.log").read_text())

    def test_cache_not_private_bypasses_existing_hits(self):
        self.policy["batchEnabled"] = False
        self.acquire("first")
        self.cache.chmod(0o755)
        workspace = self.acquire("second")
        self.assertEqual(len(self.requests), 2)
        self.assertIn("isolated temporary", (workspace / "fetch-source.log").read_text())
        self.assertEqual(self.cache.stat().st_mode & 0o777, 0o755)

    def test_invalid_cache_requires_another_verified_fetch(self):
        self.policy["batchEnabled"] = False
        self.acquire("first")
        next(self.cache.rglob("*.pack")).unlink()
        second = self.acquire("second")
        self.assertIn("Git cache verification failed", (second / "fetch-source.log").read_text())
        self.assertEqual(len(self.requests), 2)

    def test_resume_disabled_drops_incomplete_objects(self):
        self.policy.update(resume=False)
        self.interrupt = lambda git, args, blobs: len(self.requests) >= 3
        with self.assertRaises(subprocess.CalledProcessError):
            self.acquire("partial")
        self.assertFalse(list(self.cache.rglob("partial-*.git")))
        self.interrupt = False
        self.requests.clear()
        self.acquire("fresh")
        self.assertEqual([kind for kind, _ in self.requests], ["metadata", "blobs", "blobs", "blobs"])

    def test_replay_and_disabled_incremental_are_isolated(self):
        self.policy["incremental"] = False
        self.acquire("initial")
        self.requests.clear()
        (self.remote / "file-1").write_text("new")
        self.task["commitSha"] = self.commit()
        self.acquire("new-commit")
        self.assertEqual(sum(len(group) for _, group in self.requests), 9)
        self.requests.clear()
        self.task["replay"] = True
        self.acquire("replay")
        self.assertEqual(sum(len(group) for _, group in self.requests), 9)

    def test_exact_checkout_and_private_access_cannot_use_archive(self):
        self.task["repository"] = "https://github.com/team/demo"
        self.policy.update(strategies=["git-fetch", "source-archive"], archiveFallback=True)
        self.interrupt = lambda *_: True
        with patch("sspks.sources.sspks_sources.prepare_github_source") as archive:
            with self.assertRaises(subprocess.CalledProcessError):
                self.acquire("exact")
            with self.assertRaises(subprocess.CalledProcessError):
                self.acquire("private", {"username": "private", "secret": "not-for-archive"}, exact=False)
            with patch.dict(os.environ, SPK_GIT_CA_FILE="custom-ca"), self.assertRaises(subprocess.CalledProcessError):
                self.acquire("managed", exact=False)
            archive.assert_not_called()
        self.assertIn("exact Git checkout", (self.root / "exact/fetch-source.log").read_text())
        self.assertIn("managed Git transport", (self.root / "managed/fetch-source.log").read_text())


if __name__ == "__main__":
    unittest.main()
