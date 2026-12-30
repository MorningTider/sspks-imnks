"""Network policy tests use local fixtures and mocked transports only."""
import os
from pathlib import Path
import subprocess
import tempfile
import time
import unittest
from unittest.mock import patch

from sspks.build.sspks_auto_dependencies import https_client
from sspks.build.sspks_catalog import expanded_candidates
from sspks.build.sspks_steps import check_pipeline_images
from sspks.runtime.sspks_core import DependencyArchiveError
from sspks.sources import sspks_images as images
from sspks.sources import sspks_image_recovery as recovery
from sspks.sources.sspks_resources import POLICY, approved_proxy

PIN = "docker.io/library/sample@sha256:" + "a" * 64
MIRROR = PIN.replace("docker.io", "mirror.example")
BACKUP = PIN.replace("docker.io", "spare.example")
IMAGE_ID = "sha256:" + "b" * 64


class NetworkRouteTest(unittest.TestCase):
    def setUp(self):
        environment = patch.dict(os.environ, {
            "SPK_WORKER_TARGET_PLATFORM": "linux/amd64",
            "SPK_TOOLCHAIN_MIRRORS": "selected=https://mirror.example",
            "SPK_TOOLCHAIN_MIRROR_FALLBACKS": "",
            "SPK_GIT_HTTPS_PROXY": "http://legacy.example:8123",
            "SPK_APPROVED_PROXIES": "gateway=http://proxy.example:8080",
        })
        environment.start()
        self.addCleanup(environment.stop)
        self.routes = {"imageMirror": "selected", "github": "@direct", "dependency": "gateway"}
        self.addCleanup(POLICY.reset, POLICY.set({"network": self.routes}))

    def test_git_inheritance_explicit_direct_and_unknown_proxy(self):
        self.assertEqual(approved_proxy("git", "SPK_GIT_HTTPS_PROXY"), "http://legacy.example:8123")
        self.routes["git"] = "@direct"
        self.assertEqual(approved_proxy("git", "SPK_GIT_HTTPS_PROXY"), "")
        self.routes["git"] = "gateway"
        self.assertEqual(approved_proxy("git", None), "http://proxy.example:8080")
        with patch.dict(os.environ, SPK_APPROVED_PROXIES="gateway=http://user:secret@proxy.example:8080"):
            with self.assertRaises(DependencyArchiveError) as error:
                approved_proxy("git", None)
            self.assertNotIn("secret", str(error.exception))
        self.routes["git"] = "unapproved"
        with self.assertRaises(DependencyArchiveError):
            approved_proxy("git", "SPK_GIT_HTTPS_PROXY")

    def test_dependency_and_github_use_distinct_routes(self):
        client = https_client("registry.npmjs.org", time.monotonic() + 10)
        self.assertEqual(("proxy.example", 8080, "registry.npmjs.org"),
                         (client.host, client.port, client._tunnel_host))
        direct = https_client("github.com", time.monotonic() + 10, kind="github")
        self.assertEqual(("github.com", None), (direct.host, direct._tunnel_host))

    @patch.object(images.subprocess, "run")
    def test_missing_mirror_never_falls_back_to_docker_hub(self, run):
        self.routes["imageMirror"] = "missing"
        self.assertEqual({"failure": "MIRROR_UNAVAILABLE"}, images.prepare_image(PIN))
        run.assert_not_called()
        for unrelated in (IMAGE_ID, PIN.replace("library", "private"), PIN.replace("docker.io", "other.example")):
            self.assertEqual(unrelated, images.image_reference(unrelated, {}))

    @patch.object(images.subprocess, "run")
    def test_official_and_mirrored_cache_hits_do_not_repull(self, run):
        for source in (PIN, MIRROR):
            def inspect(command, **options):
                self.assertEqual(command[:3], ["docker", "image", "inspect"])
                return subprocess.CompletedProcess(command, int(command[-1] != source), IMAGE_ID + " linux/amd64")
            run.side_effect = inspect
            self.assertEqual({"actualImageId": IMAGE_ID}, images.prepare_image(PIN))
            self.assertEqual(source, images.image_reference(PIN, {}))

    @patch.object(images.subprocess, "run")
    def test_pull_keeps_repository_target_and_digest(self, run):
        pulled = []

        def docker(command, **options):
            if command[1] == "pull":
                pulled.append(command)
                return subprocess.CompletedProcess(command, 0)
            return subprocess.CompletedProcess(command, int(not pulled or command[-1] != MIRROR),
                                               IMAGE_ID + " linux/amd64")

        run.side_effect = docker
        self.assertEqual({"actualImageId": IMAGE_ID}, images.prepare_image(PIN))
        self.assertEqual([["docker", "pull", "--platform", "linux/amd64", MIRROR]], pulled)

    @patch.object(images.subprocess, "run")
    def test_frozen_catalog_manual_download_and_preflight_recovery_use_same_route(self, run):
        pinned = PIN.replace("sample", "python")
        mirror = MIRROR.replace("sample", "python")
        pulled = []

        def docker(command, **options):
            if command[1] == "pull":
                pulled.append(command)
                return subprocess.CompletedProcess(command, 0)
            self.assertEqual(["docker", "image", "inspect"], command[:3])
            found = bool(pulled and command[-1] in (mirror, IMAGE_ID))
            return subprocess.CompletedProcess(command, int(not found), IMAGE_ID + " linux/amd64")

        run.side_effect = docker
        with tempfile.TemporaryDirectory() as tmp, patch.dict(
                os.environ, SPK_TOOLCHAIN_PUBLIC_ENABLED="true", SPK_CACHE_POOL="", SPK_BUILD_IMAGE_ARCHIVES="",
                SPK_WORKER_RESOURCE_ROOT=tmp, SPK_BUILD_IMAGE_REGISTRIES="docker.io"):
            deadline = time.monotonic() + 15
            folder = Path(tmp)
            messages = []
            base = "sha256:" + "c" * 64
            row = dict(tool="python", image=pinned, version="3.13.2", tag="3.13.2")
            task = dict(environmentPlan=dict(enabled=True, baseImage=base,
                                             catalog=dict(autoResolve=True, trialBuild=True, resolved=[row])))
            step = dict(image=base, autoToolchain="script")
            self.assertEqual([IMAGE_ID], list(expanded_candidates(
                [], task, step, {"python": ["3.13"]}, {"python"}, {}, folder, deadline, messages.append)))
            expected = [["docker", "pull", "--platform", "linux/amd64", mirror]]
            self.assertEqual(expected, pulled)
            pulled.clear()
            self.assertTrue(recovery.download_candidate(pinned, IMAGE_ID, {}, folder, deadline, messages.append))
            self.assertEqual(expected, pulled)
            pulled.clear()
            recovery.remember_origin(pinned, IMAGE_ID)
            check_pipeline_images([IMAGE_ID], {}, folder, messages.append, deadline=deadline)
            self.assertEqual(expected, pulled)
            pulled.clear()
            self.routes["imageMirror"] = "missing"
            with self.assertRaises(subprocess.CalledProcessError):
                check_pipeline_images([IMAGE_ID], {}, folder, messages.append, deadline=deadline)
            self.assertFalse(pulled)


@patch.dict(os.environ, SPK_WORKER_TARGET_PLATFORM="linux/amd64",
            SPK_TOOLCHAIN_MIRRORS="main=https://mirror.example,spare=https://spare.example",
            SPK_TOOLCHAIN_MIRROR_FALLBACKS="main=spare,spare=main",
            SPK_BUILD_IMAGE_REGISTRIES="docker.io,mirror.example,spare.example")
class MirrorFailoverTest(unittest.TestCase):
    def setUp(self):
        self.routes = {"imageMirror": "main"}
        self.addCleanup(POLICY.reset, POLICY.set({"network": self.routes}))
        self.errors = ["error: unexpected HTTP status 503 Service Unavailable"]
        self.pulls = []
        self.cache = {}
        mock = patch.object(images.subprocess, "run", side_effect=self.docker)
        mock.start()
        self.addCleanup(mock.stop)

    def docker(self, command, **options):
        ref = command[-1]
        if command[1] == "pull":
            self.assertEqual(command[:-1], ["docker", "pull", "--platform", "linux/amd64"])
            self.pulls.append((ref, options["timeout"]))
            if self.errors:
                error = self.errors.pop(0)
                if isinstance(error, Exception):
                    raise error
                return subprocess.CompletedProcess(command, 1, stderr=error)
            self.cache[ref] = IMAGE_ID + " linux/amd64"
            return subprocess.CompletedProcess(command, 0)
        self.assertEqual(command[:3], ["docker", "image", "inspect"])
        return subprocess.CompletedProcess(command, int(ref not in self.cache), self.cache.get(ref))

    def test_official_fallback_inspection_and_execution_keep_the_pin(self):
        self.assertEqual({"actualImageId": IMAGE_ID}, images.prepare_image(PIN, timeout=30))
        self.assertEqual([MIRROR, BACKUP], [ref for ref, _ in self.pulls])
        self.assertEqual(BACKUP, images.image_reference(PIN, {}))
        self.assertEqual(IMAGE_ID, images.inspect_cached_image(PIN)[1])
        self.assertEqual({"actualImageId": IMAGE_ID}, images.prepare_image(PIN))
        self.assertEqual(2, len(self.pulls))

    def test_manual_registry_preserves_nested_path_and_reverse_order_at_most_once(self):
        self.routes.clear()
        primary = BACKUP.replace("library/sample", "public/group/compiler")
        secondary = MIRROR.replace("library/sample", "public/group/compiler")
        self.errors = ["429 Too Many Requests", "dial tcp: connection reset by peer"]
        self.assertEqual({"failure": "REGISTRY_UNAVAILABLE"}, images.prepare_image(primary))
        self.assertEqual([primary, secondary], [ref for ref, _ in self.pulls])
        self.assertEqual([], self.errors)

    def test_timeout_reserves_time_for_backup(self):
        self.errors = [subprocess.TimeoutExpired("docker", 5)]
        self.assertEqual({"actualImageId": IMAGE_ID}, images.prepare_image(MIRROR, timeout=20))
        self.assertEqual([MIRROR, BACKUP], [ref for ref, _ in self.pulls])
        self.assertLess(self.pulls[0][1], 20)
        self.assertLessEqual(self.pulls[1][1], 20)

    def test_unauthorized_missing_or_corrupt_images_never_switch(self):
        for error, expected in (("unauthorized: 503", "REGISTRY_AUTH"), ("x509: certificate denied", "REGISTRY_AUTH"),
                                ("tls: handshake timeout", "PULL_FAILED"), ("unknown: manifest unknown", "PULL_FAILED"),
                                ("digest mismatch: 502 Bad Gateway", "PULL_FAILED"), ("no matching manifest", "PULL_FAILED")):
            with self.subTest(error=error):
                self.errors = [error]
                self.pulls.clear()
                self.assertEqual({"failure": expected}, images.prepare_image(PIN))
                self.assertEqual([MIRROR], [ref for ref, _ in self.pulls])
        self.cache[MIRROR] = IMAGE_ID + " linux/arm64"
        self.assertEqual({"failure": "WRONG_PLATFORM"}, images.prepare_image(PIN))

    def test_legacy_lease_and_unlisted_manual_site_never_switch(self):
        self.routes.clear()
        self.errors = ["connection refused"] * 3
        with patch.dict(os.environ, SPK_BUILD_IMAGE_REGISTRIES="mirror.example"):
            for ref in (PIN, MIRROR, PIN.replace("docker.io", "elsewhere.example")):
                self.pulls.clear()
                self.assertEqual({"failure": "REGISTRY_UNAVAILABLE"}, images.prepare_image(ref))
                self.assertEqual([ref], [site for site, _ in self.pulls])

    def test_missing_self_and_ambiguous_deployment_authorization_fail_closed(self):
        for fallback in ("main=unknown", "main=main", "main=spare,main=spare"):
            with self.subTest(fallback=fallback), patch.dict(os.environ, SPK_TOOLCHAIN_MIRROR_FALLBACKS=fallback):
                self.assertEqual({"failure": "MIRROR_UNAVAILABLE"}, images.prepare_image(PIN))
                self.assertFalse(self.pulls)
