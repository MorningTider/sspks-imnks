"""End-to-end boundaries of automatic preparation. No real registry or Docker required."""
import hashlib
import os
from pathlib import Path
import tempfile
import time
import unittest
from unittest.mock import patch

import sspks_toolchain as tools
from sspks_core import DependencyArchiveError
from sspks_auto_dependencies import DependencyFetchUnavailable


class ToolchainTest(unittest.TestCase):
    def setUp(self):
        tmp = tempfile.TemporaryDirectory()
        self.addCleanup(tmp.cleanup)
        self.workspace = Path(tmp.name) / "workspace"
        self.workspace.mkdir()
        self.log = self.workspace / "stage.log"
        self.deadline = time.monotonic() + 30
        env = patch.dict(os.environ, SPK_WORKER_TARGET_PLATFORM="linux/amd64",
                         SPK_TOOLCHAIN_PUBLIC_ENABLED="true", SPK_BUILD_IMAGE_REGISTRIES="")
        env.start()
        self.addCleanup(env.stop)
        self.stage = {"executor": "npm", "image": "docker.io/library/node@sha256:" + "a" * 64,
                      "autoToolchain": "npm", "toolchainLock": "linux/amd64;node=22.14.0"}

    def prepare(self, *stages, replay=False):
        tools.prepare_tools(stages, self.workspace, lambda _: None, self.deadline, replay=replay)

    @patch("sspks_toolchain.prepare_image")
    def test_no_egress_on_invalid_job_and_replay(self, pull):
        for invalid in (dict(toolchainLock="linux/arm64;node=22.1.1"),
                        dict(toolchainLock="linux/amd64;node=22;node=23"),
                        dict(image="docker.io/library/node:latest"),
                        dict(image=self.stage["image"].replace("docker.io", "mirror.invalid")),
                        dict(dependencyArchiveSha256="b"*64), dict(executor="shell"),
                        dict(autoToolchain="unknown"), dict(toolchainLock="linux/amd64;node=1;pnpm=1")):
            with self.subTest(invalid=invalid), self.assertRaises(DependencyArchiveError):
                self.prepare(self.stage, {**self.stage, **invalid})
        with self.assertRaises(DependencyArchiveError):
            self.prepare(self.stage, replay=True)
        for policy in (dict(SPK_BUILD_IMAGE_REGISTRIES="other.example"),
                       dict(SPK_TOOLCHAIN_PUBLIC_ENABLED="false")):
            with patch.dict(os.environ, policy), self.assertRaises(DependencyArchiveError):
                self.prepare(self.stage)
        pull.assert_not_called()

    @patch("sspks_images.subprocess.run")
    def test_cold_docker_cache_requires_same_pinned_digest_and_platform(self, run):
        import subprocess
        miss = subprocess.CompletedProcess([], 1, "", "no such image")
        hit = subprocess.CompletedProcess([], 0, "sha256:" + "a"*64 + " linux/amd64", "")
        run.side_effect = [miss, subprocess.CompletedProcess([], 0, "", ""), hit, hit]
        self.prepare(self.stage)
        self.prepare(self.stage)
        self.assertEqual(4, run.call_count)
        self.assertEqual(["docker", "pull", "--platform", "linux/amd64", self.stage["image"]],
                         run.call_args_list[1].args[0])

    @patch("sspks_toolchain.time.sleep")
    @patch("sspks_toolchain.prepare_image")
    def test_transient_errors_only_and_deduplication(self, pull, sleep):
        pull.side_effect = [{"failure": "PULL_TIMEOUT"}, {"failure": "REGISTRY_UNAVAILABLE"},
                            {"actualImageId": "sha256:" + "c"*64}]
        self.prepare(self.stage, self.stage)
        self.assertEqual(3, pull.call_count)
        self.assertEqual(2, sleep.call_count)
        self.assertIn("Retrying download 2/2", (self.workspace/"prepare-toolchain.log").read_text())
        for reason, count in (("REGISTRY_AUTH", 1), ("WRONG_PLATFORM", 1), ("VERIFY_FAILED", 1),
                              ("PULL_TIMEOUT", 3)):
            pull.reset_mock()
            pull.side_effect = None
            pull.return_value = {"failure": reason}
            with self.assertRaises(DependencyArchiveError):
                self.prepare(self.stage)
            self.assertEqual(count, pull.call_count)
        pull.reset_mock()
        self.deadline = time.monotonic() - 1
        with self.assertRaises(DependencyArchiveError):
            self.prepare(self.stage)
        pull.assert_not_called()

    @patch("sspks_toolchain.time.sleep")
    @patch("sspks_toolchain.stage_auto_dependencies")
    def test_mount_verified_dependency_path_only(self, stage, sleep):
        env = {"SPK_WORKER_DEPENDENCY_ROOT": "/legacy"}
        directory = self.workspace / "verified"
        stage.side_effect = [DependencyFetchUnavailable("timeout"), directory]
        tools.prepare_inputs(self.workspace, 1, self.stage, "a"*40, env, self.deadline, self.log)
        self.assertEqual(self.stage["toolchainLock"], env["SPK_WORKER_TOOLCHAIN"])
        self.assertNotIn("SPK_WORKER_DEPENDENCY_ROOT", env)
        self.assertEqual(str(directory), env["SPK_WORKER_STAGE_DEPENDENCIES"])
        sleep.assert_called_once_with(1)
        stage.reset_mock()
        stage.side_effect = DependencyArchiveError("Invalid checksum")
        with self.assertRaises(DependencyArchiveError):
            tools.prepare_inputs(self.workspace, 2, self.stage, "a"*40, {}, self.deadline, self.log)
        self.assertEqual(1, stage.call_count)
        self.assertIn("Invalid checksum", self.log.read_text())

    @patch("sspks_toolchain.stage_auto_dependencies", return_value=None)
    @patch("sspks_auto_dependencies.fetch")
    def test_native_manager_architecture(self, fetch, stage):
        body = b"arm64 fixture"
        fetch.side_effect = lambda host, path, deadline, limit, write: write(body)
        pin = "linux/arm64;node=22.1.0;pnpm=12.1.0;native512=" + hashlib.sha512(body).hexdigest()
        step = {**self.stage, "autoToolchain":"pnpm", "executor":"pnpm", "toolchainLock":pin}
        env = {}
        with patch.dict(os.environ, SPK_WORKER_TARGET_PLATFORM="linux/arm64"), patch("sspks_core.host_architecture",return_value="arm64"):
            tools.prepare_inputs(self.workspace, 1, step, "a"*40, env, self.deadline, self.log)
        self.assertEqual("/@pnpm/exe.linux-arm64/-/exe.linux-arm64-12.1.0.tgz", fetch.call_args.args[1])
        self.assertEqual("1",env["SPK_WORKER_MANAGER_NATIVE"])

    @patch("sspks_toolchain.stage_auto_dependencies", return_value=None)
    @patch("sspks_auto_dependencies.fetch")
    def test_manager_cache_revalidated_before_every_mount(self, fetch, stage):
        body = b"manager-tarball"
        def serve(host, path, deadline, limit, write):
            self.assertEqual(("registry.npmjs.org", "/pnpm/-/pnpm-10.4.0.tgz"), (host, path))
            write(body)
        fetch.side_effect = serve
        pin = self.stage["toolchainLock"] + ";pnpm=10.4.0;sha512=" + hashlib.sha512(body).hexdigest()
        step = {**self.stage, "autoToolchain":"pnpm", "executor":"pnpm", "toolchainLock":pin}
        for index in (1, 2):
            env = {}
            tools.prepare_inputs(self.workspace, index, step, "a"*40, env, self.deadline, self.log)
            self.assertEqual(body, Path(env["SPK_WORKER_MANAGER"]).read_bytes())
            self.assertNotIn("sha512", env["SPK_WORKER_TOOLCHAIN"])
        self.assertEqual(1, fetch.call_count)
        entry, = (self.workspace.parent / "auto-dependencies").iterdir()
        entry.write_bytes(b"broken")
        tools.prepare_inputs(self.workspace, 3, step, "a"*40, {}, self.deadline, self.log)
        self.assertEqual(2, fetch.call_count)
        step["toolchainLock"] = pin.split("sha512=")[0] + "sha512=" + "0"*128
        with self.assertRaises(DependencyArchiveError):
            tools.prepare_inputs(self.workspace, 4, step, "a"*40, {}, self.deadline, self.log)
        self.assertEqual(3, fetch.call_count)
        self.assertEqual(3, stage.call_count)
