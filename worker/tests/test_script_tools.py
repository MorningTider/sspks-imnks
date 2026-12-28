"""Verify client locks and pinned source manifests without a registry or Docker daemon."""
import os
from pathlib import Path
import subprocess
import tempfile
import time
import unittest
from unittest.mock import patch

from sspks.build import sspks_script_tools as tools
from sspks.runtime.sspks_core import DependencyArchiveError
from sspks.build.sspks_toolchain import prepare_script_tools


IMAGE = "sha256:" + "b" * 64
NODE = "docker.io/library/node:24-bookworm@sha256:" + "a" * 64
PYTHON = "python:3.14-slim@sha256:" + "c" * 64


@patch.dict(os.environ, SPK_WORKER_TARGET_PLATFORM="linux/amd64")
class ScriptRunnerTest(unittest.TestCase):
    @patch.object(tools.subprocess, "run")
    @patch.object(tools, "inspect_cached_image", return_value=(None, IMAGE, "linux/amd64"))
    def test_plan_probes_each_tool_set_once_without_executing_stage_commands(self, inspect, run):
        build = dict(image=IMAGE, executor="buildkit-shell", stepKey="build",
                     command="git describe\npython3 build.py --private-input")
        binary = dict(image=IMAGE, executor="shell", stepKey="unpack", command="python3 unwrap.py")
        run.side_effect = [
            subprocess.CompletedProcess([], 0, "GNU bash, version 5.2.37(1)-release\n"
                                        "git version 2.49.0\nPython 3.13.11\nDocker version 28.0.1, build abc\n"
                                        "github.com/docker/buildx v0.21.1 bcdef\n"),
            subprocess.CompletedProcess([], 0, "GNU bash, version 5.2.37(1)-release\nPython 3.13.11\n"),
        ]
        result = tools.plan([build, dict(build, stepKey="smoke"), binary])
        self.assertEqual(2, inspect.call_count)
        self.assertEqual(2, run.call_count)
        for call in run.call_args_list:
            args = call.args[0]
            self.assertEqual(["docker", "run"], args[:2])
            for flag in ("--pull=never", "--network=none", "--read-only", "--cap-drop=ALL",
                         "--security-opt=no-new-privileges", "--user=65534:65534", IMAGE):
                self.assertIn(flag, args)
            self.assertNotIn("private-input", str(args))
            self.assertNotIn("unwrap.py", str(args))
        self.assertEqual(["build", "smoke", "unpack"], [row["stepKey"] for row in result])
        self.assertEqual(["buildkit", "buildkit", "script"], [row["autoToolchain"] for row in result])
        self.assertEqual("linux/amd64;bash=5.2.37;git=2.49.0;python=3.13.11;docker=28.0.1;buildx=0.21.1",
                         result[0]["toolchainLock"])
        self.assertEqual(result[0]["toolchainLock"], result[1]["toolchainLock"])
        self.assertEqual("linux/amd64;bash=5.2.37;python=3.13.11", result[2]["toolchainLock"])
        self.assertNotIn("private-input", str(result))

    @patch.object(tools.subprocess, "run")
    @patch.object(tools, "inspect_cached_image")
    def test_measure_rejects_unapproved_runner_or_ambiguous_output(self, inspect, run):
        with self.assertRaises(DependencyArchiveError):
            tools.measure("local:latest", {"bash"})
        inspect.assert_not_called()
        for info in (None, (None, IMAGE, "linux/arm64"), (None, "sha256:" + "a"*64, "linux/amd64")):
            inspect.return_value = info
            with self.assertRaises(DependencyArchiveError):
                tools.measure(IMAGE, {"bash"})
        run.assert_not_called()
        inspect.return_value = (None, IMAGE, "linux/amd64")
        for code, output in ((1, "5.2\n"), (0, ""), (0, "unknown\n"), (0, "5.2\n5.3\n")):
            run.return_value = subprocess.CompletedProcess([], code, output)
            with self.subTest(output=output), self.assertRaises(DependencyArchiveError):
                tools.measure(IMAGE, {"bash"})

    def test_tool_detection_uses_executable_names_and_validates_lock(self):
        stage = dict(executor="shell", command="echo build.git python3.11 git-lfs .git")
        self.assertEqual({"bash"}, tools.required_tools(stage))
        stage.update(image=IMAGE, autoToolchain="script", toolchainLock="linux/amd64;bash=5.2",
                     command="/usr/bin/python3 -m pip --version")
        with tempfile.TemporaryDirectory() as folder, self.assertRaises(DependencyArchiveError):
            prepare_script_tools({"stages": [stage]}, Path(folder), "a"*40, {"SPK_WORKER_EMPTY_SOURCE": "1"},
                                 time.monotonic() + 10, lambda _: None)


class ScriptSourceTest(unittest.TestCase):
    def setUp(self):
        work = tempfile.TemporaryDirectory()
        self.addCleanup(work.cleanup)
        self.root = Path(work.name)
        self.environment = dict(PATH=os.environ["PATH"], HOME=work.name, GIT_CONFIG_GLOBAL="/dev/null",
                                GIT_CONFIG_NOSYSTEM="1")
        self.git("init", "-q")
        self.stage = dict(executor="buildkit-shell", autoToolchain="buildkit", workDirectory=".",
                          command="python3 scripts/build.py",
                          toolchainLock="linux/amd64;bash=5;docker=28;buildx=0.21;python=3.13")

    def git(self, *args):
        return subprocess.check_output(["git", *args], cwd=self.root, env=self.environment, text=True).strip()

    def pin(self, files):
        for name, content in files.items():
            path = self.root / name
            path.parent.mkdir(exist_ok=True, parents=True)
            path.write_text(content)
        self.git("add", ".")
        return self.git("write-tree")

    def inspect(self, tree):
        messages = []
        tools.inspect_source({"stages": [self.stage]}, self.root, tree, self.environment,
                             time.monotonic() + 20, messages.append)
        return "\n".join(messages)

    def test_uses_git_objects_for_adjacent_and_inline_multistage_recipes(self):
        self.stage.update(workDirectory="src", command="python3 scripts/build.py\ncat <<'EOF'\n"
                          f"FROM {PYTHON} AS Backend\nFROM backend AS run\nFROM scratch\nEOF")
        tree = self.pin({
            "Dockerfile": "FROM ignored:1",
            "src/scripts/build.py": "raise RuntimeError('must never execute')",
            "src/scripts/Source.Dockerfile": f'ARG BASE="{NODE}"\n'
                                             "FROM --platform=linux/amd64 ${BASE} AS ui\nFROM UI AS test\nFROM scratch\n",
            "src/package.json": '{"engines":{"node":">=24.6 <25"}}',
            "src/pyproject.toml": '[project]\nrequires-python = ">=3.14.1,<3.15"',
        })
        (self.root / "src/scripts/Source.Dockerfile").write_text("FROM changed")
        (self.root / "src/pyproject.toml").write_text('[project]\nrequires-python = ">=4"')
        log = self.inspect(tree)
        for value in ("inline", "src/scripts/Source.Dockerfile", "3.14", "24"):
            self.assertIn(value, log)
        self.assertNotIn("changed", log)
        self.assertNotIn("ignored", log)
        self.assertEqual([NODE], list(tools.bases(f"ARG BASE={NODE}\nfrom $BASE as UI\nFROM ui\nFROM scratch")))

    def test_missing_generated_directory_does_not_hide_inline_conflict(self):
        self.stage["command"] = f"python3 generated/build.py\nFROM {NODE} AS frontend\n"
        tree = self.pin({"package.json": '{"engines":{"node":">=25"}}'})
        with self.assertRaisesRegex(DependencyArchiveError, "node"):
            self.inspect(tree)
        tree = self.pin({"package.json": '{"engines":{"node":">=24"}}'})
        self.assertIn("inline", self.inspect(tree))

    def test_disjoint_python_image_fails_while_ambiguous_stages_defer_to_build(self):
        self.stage["command"] = "echo start"
        tree = self.pin({"Dockerfile": f"FROM {PYTHON}\n", "pyproject.toml": '[project]\nrequires-python = "<3.14"'})
        with self.assertRaisesRegex(DependencyArchiveError, "python"):
            self.inspect(tree)
        tree = self.pin({"Dockerfile": f"FROM {PYTHON}\nFROM python:3.13@sha256:" + "d"*64})
        self.assertIn("Dockerfile", self.inspect(tree))

    def test_inline_dynamic_base_and_script_text_remain_private(self):
        self.stage["command"] = ("cat <<'EOF'\nARG BASE=private.example/team/temporary:latest\n"
                                 "FROM $BASE AS stage\nRUN echo private-input\nEOF")
        self.environment["SPK_WORKER_EMPTY_SOURCE"] = "1"
        with patch.object(tools.subprocess, "check_output") as git:
            log = self.inspect("0"*40)
        git.assert_not_called()
        self.assertNotIn("private.example", log)
        self.assertNotIn("private-input", log)

    def test_dockerfile_symlink_is_not_read_from_the_working_directory(self):
        self.stage["command"] = "echo start"
        (self.root / "Dockerfile").symlink_to("other.txt")
        tree = self.pin({"other.txt": f"FROM {PYTHON}\n"})
        with self.assertRaises(DependencyArchiveError):
            self.inspect(tree)

    def test_compatible_uses_the_declared_precision_and_defers_complex_ranges(self):
        for version, requirement, expected in (
            ("3.14", ">=3.14.7,<3.15", True), ("3.14.6", ">=3.14.7", False),
            ("3.14.7", ">=3.14.7", True), ("3.14.7", ">3.14.7", False),
            ("24", ">=24.6 <25", True), ("24", ">=25", False),
            ("24.6.1", "==24.6.1", True), ("24.6.1", "==24.6.2", False),
            ("24", "==24.6.2", True), ("24", "^22 || ^24", None), ("latest", ">=22", None),
        ):
            with self.subTest(version=version, requirement=requirement):
                self.assertIs(expected, tools.compatible(version, requirement))
