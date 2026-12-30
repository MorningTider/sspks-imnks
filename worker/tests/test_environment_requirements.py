"""Offline checks for shell requirements across multiple projects and approved tools."""
import json
import subprocess
import unittest
from unittest.mock import patch

from sspks.build import sspks_environment as env
from sspks.runtime.sspks_core import DependencyArchiveError, worker_target_platform


class RequirementsTest(unittest.TestCase):
    def requirements(self, command, files, *, project="api", directory=".", pin="bash=5", mode="script"):
        step = dict(autoToolchain=mode, command=command, workDirectory=directory,
                    toolchainLock=worker_target_platform() + ";" + pin)
        def read(work, tree, folder, name, environment, deadline):
            self.assertEqual(tree, project + "-tree")
            self.assertNotIn("..", folder.split("/"))
            self.assertFalse(folder.startswith("/"))
            return files.get(name if folder == "." else folder + "/" + name)
        with patch.object(env, "read_lock", side_effect=read):
            return env.demands(step, None, "unused", {"SPK_WORKER_VERIFIED_TREE":project+"-tree"}, None)

    def test_direct_assignment_and_numeric_ranges(self):
        manifests = {"package.json": '{"engines":{"node":">= 28.0.0"}}'}
        required, _ = self.requirements("NODE_ENV=production node build.js", manifests)
        self.assertFalse(env.matches("22.14.0", required["node"]))
        self.assertTrue(env.matches("28.3.1", required["node"]))
        for version, expression, expected in (
                ("22.14.0", ">= 22.0.0", True), ("22.14.0", "20 - 24", True),
                ("24.3.1", "20 - 24", True), ("25.0.0", "20 - 24", False),
                ("24.0.1", "20 - 24.0.0", False), ("28.2", ">= 26, < 30", True),
                ("27.0.1", "^22.1 || ^28.0", False), ("22.5.1", "~22.5 || 24.x", True),
                ("22.1", ">= 22 ||", False), ("22.1", "1.2.3.4.5", False),
                ("3.11.4", ">=3.10, !=3.11.*", False), ("3.12.4", ">=3.10, !=3.11.*", True),
                ("3.12.4", "~=3.12.1", True), ("3.13", "~=3.12.1", False),
                ("1.5.0", "^0.4", False), ("0.4.1", "^0.4", True)):
            with self.subTest(version=version, expression=expression):
                self.assertEqual(expected, env.matches(version, [expression]))

    def test_only_read_involved_directories_and_commands(self):
        files = {"web/package.json": json.dumps({"engines":{"node":"20 - 24"}}),
                 "web/app/package.json": json.dumps({"engines":{"node":">= 27", "npm":"^10"}})}
        required, commands = self.requirements(
            'echo "go build; cargo build"\n# mvn test\ncd app && env TEST="1 2" npm ci', files,
            project="portal", directory="web")
        self.assertEqual({"node", "npm", "bash"}, set(commands))
        self.assertEqual([">= 27"], required["node"])
        self.assertEqual(["^10"], required["npm"])
        self.assertEqual({"bash": ["5"]}, self.requirements(
            "cat <<'DATA'\npython3 generator.py\nnode build.js\nDATA\ncommand -v cargo", {})[0])
        self.assertEqual({"bash":["5"]}, self.requirements("node build.js", {}, mode="buildkit")[0])

    def test_manifests_and_exact_pins_are_both_enforced(self):
        required, commands = self.requirements("python3 -m build",
            {"pyproject.toml": '[project]\nrequires-python=">=13.8"\n'}, pin="bash=5;python=13.0")
        self.assertEqual(["13.0", ">=13.8"], required["python"])
        self.assertFalse(env.matches("13.0.1", required["python"]))
        self.assertFalse(env.matches("13.8.1", required["python"]))
        self.assertEqual("python3 --version", commands["python"])
        for command, files, tool, ok, bad in (
                ("go build", {"go.mod":"module example.org/m\ngo 1.23 // minimum\n"}, "go", "1.24.1", "1.22.9"),
                ("mvn package", {"pom.xml":'<project xmlns="urn:example"><properties><java.version>21</java.version></properties></project>'}, "jdk", "21.0.2", "17.0.1"),
                ("./gradlew build", {"build.gradle.kts":"languageVersion.set(JavaLanguageVersion.of(21))"}, "jdk", "21.0.2", "17.0.1"),
                ("cargo build", {"Cargo.toml":'[package]\nrust-version = "1.80"'}, "rust", "1.85.1", "1.76"),
                ("rustc lib.rs", {"rust-toolchain.toml":'[toolchain]\nchannel = "1.81.0"'}, "rust", "1.81.0", "1.80.2"),
                ("dotnet build", {"global.json":'{"sdk":{"version":"9.0.101"}}'}, "dotnet", "9.0.102", "8.0.400"),
                ("composer install", {"composer.json":'{"require":{"php":"^8.2"}}'}, "php", "8.4.1", "8.1.8"),
                ("cmake -S .", {"CMakeLists.txt":"cmake_minimum_required(VERSION 3.27...4.0)"}, "cmake", "3.29.0", "3.26"),
                ("ruby main.rb", {".ruby-version":"3.2.5\n"}, "ruby", "3.2.5", "3.1.0"),
                ("zig build", {".tool-versions":"zig 0.13.0\nnodejs 20.5.2\n"}, "zig", "0.13.0", "0.12.0")):
            with self.subTest(command=command):
                specs, probes = self.requirements(command, files)
                self.assertTrue(env.matches(ok, specs[tool]))
                self.assertFalse(env.matches(bad, specs[tool]))
                self.assertIn(tool, probes)
                self.assertNotIn("node", probes)

    def test_invalid_source_is_never_a_probe_or_trial(self):
        with self.assertRaises(DependencyArchiveError):
            self.requirements("node app.js", {"package.json":'{"engines":{"node":["unexpected"]}}'})
        required, commands = self.requirements("gcc -c main.c && clang++ lib.cc && javac App.java && rustc hello.rs", {})
        with patch.object(env, "sandbox", return_value="jdk javac 1.8.0_462\nrust rustc 1.88.0 (abcd)\ngcc 14.2.0\nclangxx clang version 20.1.2") as call:
            self.assertEqual({"jdk":"8.0","rust":"1.88.0","gcc":"14.2.0","clangxx":"20.1.2"},
                             env.probe("base", commands, {}, None))
            env.trial("base", required, {}, None)
            scripts = [c.args[1] for c in call.call_args_list]
        for command in ("gcc", "clang++", "javac", "rustc"):
            self.assertIn(command, scripts[1])
        for script in scripts:
            self.assertNotIn("main.c", script)
            subprocess.run(["/bin/sh", "-n", "-c", script], check=True)

    def test_managers_staged_separately_keep_original_preflight(self):
        for mode, locks, expected in (("pnpm","node=18;pnpm=8", {"node"}),
                                      ("composer","php=8.2.1;composer=2.3.4", {"php"}),
                                      ("cmake","gcc=14.2.1;cmake=3.31.0", {"gcc"})):
            self.assertEqual(expected, set(self.requirements("", {}, mode=mode, pin=locks)[1]))
