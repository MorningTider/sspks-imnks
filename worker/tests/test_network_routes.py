"""Network policy tests use local fixtures and mocked transports only."""
import os
import subprocess
import time
import unittest
from unittest.mock import patch

from sspks.build.sspks_auto_dependencies import https_client
from sspks.runtime.sspks_core import DependencyArchiveError
from sspks.sources import sspks_images as images
from sspks.sources.sspks_resources import POLICY, approved_proxy

PIN = "docker.io/library/sample@sha256:" + "a" * 64
MIRROR = PIN.replace("docker.io", "mirror.example")
IMAGE_ID = "sha256:" + "b" * 64


class NetworkRouteTest(unittest.TestCase):
    def setUp(self):
        environment = patch.dict(os.environ, {
            "SPK_WORKER_TARGET_PLATFORM": "linux/amd64",
            "SPK_TOOLCHAIN_MIRRORS": "selected=https://mirror.example",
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
