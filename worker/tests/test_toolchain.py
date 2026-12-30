"""End-to-end boundaries of automatic preparation. No real registry or Docker required."""
import hashlib
import os
from pathlib import Path
import subprocess
import tempfile
import time
import unittest
from unittest.mock import patch

from sspks.build import sspks_toolchain as tools
from sspks.runtime.sspks_core import DependencyArchiveError
from sspks.build.sspks_auto_dependencies import DependencyFetchUnavailable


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

    def test_managed_compilers_never_download_and_reject_forged_probes(self):
        for tool,probe in (("crystal","long"),("zig","version")):
            step = dict(autoToolchain=f"preset:custom:{tool}:{probe}", executor="shell",
                        image="sha256:" + "a"*64, toolchainLock=f"linux/amd64;{tool}=1.2.3")
            with patch.dict(os.environ, SPK_TOOLCHAIN_PUBLIC_ENABLED="false"), patch.object(tools,"prepare_image") as download:
                self.prepare(step,replay=True)
                environment = {}
                tools.prepare_inputs(self.workspace, 0, step, "commit", environment,self.deadline,self.log)
                self.assertEqual(probe, environment["SPK_WORKER_PROBE"])
                self.assertEqual(step["toolchainLock"],environment["SPK_WORKER_TOOLCHAIN"])
                download.assert_not_called()
            for invalid in (dict(image="latest"), dict(executor="python"), dict(toolchainLock="linux/amd64;other=1.2.3"),
                            dict(autoToolchain="preset:custom:bad;name:long"),dict(autoToolchain=f"preset:custom:{tool}:--help")):
                with self.assertRaises(DependencyArchiveError):
                    self.prepare(dict(step,**invalid))

    def test_managed_wrapper_accepts_unambiguous_major_versions_without_weaker_script_checks(self):
        runner = (Path(__file__).resolve().parents[1] / "sspks/build/sspks_tools.sh").read_text()
        runner = runner.replace("/build-application.sh", '"$APP"')
        app = self.workspace / "app.sh"
        app.write_text('echo compiled')
        for tool in ("compiler", "git"):
            stub = self.workspace / tool
            stub.write_text('#!/bin/sh\nprintf "%s\\n" "$OUTPUT"\n')
            stub.chmod(0o755)

        def probe(lock, output, managed=True):
            env = dict(PATH=str(self.workspace), APP=str(app), OUTPUT=output,
                       SPK_SCRIPT_TOOLS="1", SPK_TOOLCHAIN_LOCK="linux/amd64;" + lock)
            if managed:
                env["SPK_MANAGED_PROBE"] = "long"
            return subprocess.run(["/bin/bash", "-c", runner], cwd=self.workspace, env=env,
                                  capture_output=True, text=True)

        for output, actual in (("21", "21"), ("compiler 21", "21"), ("compiler version v21", "21"),
                               ("Compiler 21", "21"), ("compiler 21.2", "21.2")):
            with self.subTest(output=output):
                result = probe("compiler=21", output)
                self.assertEqual(0, result.returncode, result.stderr)
                self.assertIn("Verified compiler " + actual + "\n", result.stdout)
                self.assertIn("compiled", result.stdout)
        self.assertEqual(0, probe("compiler=21.0", "Compiler 21.0.2 [deadbeef] (release)\nLinux").returncode)
        for lock, output in (("compiler=21.0", "compiler 21.0-beta"), ("compiler=21.0", "compiler 21.0.2rc1"),
                             ("compiler=21.0.0", "compiler 21.0.0.1"), ("compiler=21.0", "error 21.0"),
                             ("compiler=21.0", "compiler 21.0 22"), ("compiler=21", "21\n22"),
                             ("compiler=21.2", "compiler 21"), ("compiler=21", "compiler 210"),
                             ("compiler=21", "Error 21"), ("compiler=21", "compiler 21-beta"),
                             ("compiler=21", "compiler 21-04-11"), ("compiler=21", "compiler 21."),
                             ("compiler=21", "compiler 21 22"), ("compiler=21", "compiler")):
            with self.subTest(output=output):
                result = probe(lock, output)
                self.assertEqual(2, result.returncode)
                self.assertNotIn("compiled", result.stdout)
        self.assertEqual(2, probe("git=21", "git 21", managed=False).returncode)

    def prepare(self, *stages, replay=False):
        tools.prepare_tools(stages, self.workspace, lambda _: None, self.deadline, replay=replay)

    @patch("sspks.build.sspks_toolchain.prepare_image", return_value={"actualImageId":"sha256:" + "d"*64})
    def test_public_sources_are_locked_per_template_and_per_registry(self, pull):
        for name, repo, fields in (("dotnet","mcr.microsoft.com/dotnet/sdk","dotnet=8.0.410"),
                                   ("cmake","docker.io/library/gcc","gcc=15.2.0;cmake=4.2.1;sha256=" + "3"*64),
                                   ("composer","docker.io/library/php","php=8.4.2;composer=2.10.1;sha256=" + "4"*64)):
            stage = dict(autoToolchain=name, image=repo+"@sha256:"+"1"*64, executor="shell",
                         toolchainLock="linux/amd64;"+fields)
            self.prepare(stage)
            self.assertEqual(stage["image"],pull.call_args.args[0])
            pull.reset_mock()
            with patch.dict(os.environ, SPK_BUILD_IMAGE_REGISTRIES="mcr.microsoft.com" if name != "dotnet" else "docker.io"), \
                    self.assertRaises(DependencyArchiveError):
                self.prepare(stage)
            for incorrect in (";sha256="+"1"*64 if name=="dotnet" else "", ";sha512="+"a"*128):
                lock = stage["toolchainLock"].split(";sha256=")[0] + incorrect
                with self.assertRaises(DependencyArchiveError):
                    self.prepare({**stage, "toolchainLock": lock})
            with self.assertRaises(DependencyArchiveError):
                self.prepare({**stage,"image":stage["image"].replace(".", "x")})
            with self.assertRaises(DependencyArchiveError):
                self.prepare({**stage,"toolchainLock":stage["toolchainLock"].replace(fields.split(";")[0],name+"=1")})
            pull.assert_not_called()

    def test_supplement_versions_are_checked_before_build(self):
        wrapper = (Path(__file__).resolve().parents[1]/"sspks/build/sspks_tools.sh").read_text().replace("/build-application.sh", '"$APP"')
        app = self.workspace/"application"
        app.write_text("echo compiled")
        env = {"PATH":str(self.workspace)+":/bin:/usr/bin","APP":str(app)}
        for executable, output in {"cmake":"cmake version 4.1.3", "gcc":"15.2.0", "php":"8.3.7",
                                   "composer":"Composer version 2.11.1 2026-01-01", "dotnet":"10.0.100"}.items():
            stub = self.workspace/executable
            stub.write_text("#!/bin/sh\necho '"+output+"'\n")
            stub.chmod(0o755)
        for lock in ["cmake=4.1.3;gcc=15.2.0","php=8.3.7;composer=2.11.1","dotnet=10.0.100"]:
            for tail in ("", "5"):
                env["SPK_TOOLCHAIN_LOCK"]="linux/amd64;"+lock+tail
                outcome = subprocess.run(["/bin/bash","-c",wrapper],cwd=self.workspace,env=env,capture_output=True,text=True)
                self.assertEqual(outcome.returncode,2 if tail else 0,outcome.stderr)
                self.assertEqual("compiled" in outcome.stdout,not tail)

    def test_client_lock_rejects_untrusted_images_and_invalid_versions(self):
        pin = "linux/amd64;bash=5.2;docker=28.0.1;buildx=0.21.1"
        client = dict(executor="buildkit-shell", image="sha256:" + "a"*64, command="true",
                      autoToolchain="buildkit", toolchainLock=pin)
        tools.validate_script_pin(client)
        for invalid in (dict(image="runner:latest"), dict(image=self.stage["image"]), dict(command=" "),
                        dict(autoToolchain="script"), dict(toolchainLock="linux/amd64;bash=5;docker=28"),
                        dict(command="git describe"), dict(command="python3 ./build.py"),
                        dict(toolchainLock=pin.replace(";bash=5.2", "")),
                        dict(toolchainLock=pin.replace("amd64", "arm64")), dict(dependencyInput="archive"),
                        *(dict(toolchainLock=pin + ";" + field) for field in (
                            "docker=28", "jdk=21", "python=1.2.3.4.5", "git=v2.50", "git=123456789",
                            "sha512=" + "f"*128, "native512=" + "e"*128))):
            with self.subTest(invalid=invalid), self.assertRaises(DependencyArchiveError):
                tools.validate_script_pin({**client, **invalid})

    def test_real_script_wrapper_checks_all_client_versions_before_project_code(self):
        runner = (Path(__file__).resolve().parents[1] / "sspks/build/sspks_tools.sh").read_text()
        runner = runner.replace("/build-application.sh", '"$TEST_APPLICATION"')
        app = self.workspace / "app.sh"
        app.write_text('test -z "${SPK_TOOLCHAIN_LOCK:-}${SPK_SCRIPT_TOOLS:-}" && echo "Started $1"')
        for executable, body in {
            "python3": 'echo "Python 3.12.10"',
            "git": 'echo "git version 2.49.0"',
            "bash": 'echo "GNU bash, version 5.2.4(1)-release"',
            "docker": """case "$*" in
                         --version) echo "Docker version 28.0.1, build cccc" ;;
                         "buildx version") echo "github.com/docker/buildx v0.21.1 cccc" ;;
                         *) exit 1 ;;
                         esac""",
        }.items():
            stub = self.workspace / executable
            stub.write_text("#!/bin/sh\n" + body + "\n")
            stub.chmod(0o755)
        pin = "linux/amd64;bash=5.2.4;python=3.12.10;git=2.49.0;docker=28.0.1;buildx=0.21.1"

        def probe(lock):
            env = dict(PATH=str(self.workspace), TEST_APPLICATION=str(app),
                       SPK_SCRIPT_TOOLS="1", SPK_TOOLCHAIN_LOCK=lock)
            return subprocess.run(["/bin/bash", "-c", runner, "fixture", "custom"], env=env,
                                  capture_output=True, text=True)

        result = probe(pin)
        self.assertEqual(0, result.returncode, result.stderr)
        self.assertEqual(5, result.stdout.count("Verified "))
        self.assertIn("Started custom", result.stdout)
        mismatch = probe(pin.replace("0.21.1", "0.21.2"))
        self.assertEqual(2, mismatch.returncode)
        self.assertIn("buildx 0.21.1, expected 0.21.2", mismatch.stderr)
        self.assertNotIn("Started", mismatch.stdout)
        (self.workspace / "git").unlink()
        missing = probe(pin)
        self.assertEqual(2, missing.returncode)
        self.assertIn("Missing or unusable locked tool: git", missing.stderr)
        self.assertNotIn("Started", missing.stdout)

    @patch("sspks.build.sspks_toolchain.prepare_image")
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

    @patch("sspks.sources.sspks_images.subprocess.run")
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

    @patch("sspks.build.sspks_toolchain.time.sleep")
    @patch("sspks.build.sspks_toolchain.prepare_image")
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

    @patch("sspks.build.sspks_toolchain.time.sleep")
    @patch("sspks.build.sspks_toolchain.stage_auto_dependencies")
    def test_mount_verified_dependency_path_only(self, stage, sleep):
        env = {"SPK_WORKER_DEPENDENCY_ROOT": "/legacy"}
        directory = self.workspace / "verified"
        stage.return_value = directory
        tools.prepare_inputs(self.workspace, 1, self.stage, "a"*40, env, self.deadline, self.log)
        self.assertEqual(self.stage["toolchainLock"], env["SPK_WORKER_TOOLCHAIN"])
        self.assertNotIn("SPK_WORKER_DEPENDENCY_ROOT", env)
        self.assertEqual(str(directory), env["SPK_WORKER_STAGE_DEPENDENCIES"])
        for error in (DependencyFetchUnavailable("timeout"), DependencyArchiveError("Invalid checksum")):
            stage.reset_mock()
            stage.side_effect = error
            with self.assertRaises(DependencyArchiveError):
                tools.prepare_inputs(self.workspace, 2, self.stage, "a"*40, {}, self.deadline, self.log)
            self.assertEqual(1, stage.call_count, "retry only individual transfers, never the whole stage")
        sleep.assert_not_called()
        self.assertIn("Invalid checksum", self.log.read_text())

    @patch("sspks.build.sspks_toolchain.stage_auto_dependencies", return_value=None)
    @patch("sspks.build.sspks_auto_dependencies.fetch")
    def test_native_manager_architecture(self, fetch, stage):
        body = b"arm64 fixture"
        fetch.side_effect = lambda host, path, deadline, limit, write, *, base=None: write(body)
        pin = "linux/arm64;node=22.1.0;pnpm=12.1.0;native512=" + hashlib.sha512(body).hexdigest()
        step = {**self.stage, "autoToolchain":"pnpm", "executor":"pnpm", "toolchainLock":pin}
        env = {}
        with patch.dict(os.environ, SPK_WORKER_TARGET_PLATFORM="linux/arm64"), patch("sspks.runtime.sspks_core.host_architecture",return_value="arm64"):
            tools.prepare_inputs(self.workspace, 1, step, "a"*40, env, self.deadline, self.log)
        self.assertEqual("/@pnpm/exe.linux-arm64/-/exe.linux-arm64-12.1.0.tgz", fetch.call_args.args[1])
        self.assertEqual("1",env["SPK_WORKER_MANAGER_NATIVE"])

    @patch("sspks.build.sspks_toolchain.stage_auto_dependencies", return_value=None)
    @patch("sspks.build.sspks_auto_dependencies.fetch")
    def test_manager_cache_revalidated_before_every_mount(self, fetch, stage):
        body = b"manager-tarball"
        def serve(host, path, deadline, limit, write, *, base=None):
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
