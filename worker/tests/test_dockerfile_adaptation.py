"""BuildKit source adaptation on real Git objects and disposable checkouts, no registry needed."""
import hashlib
from pathlib import Path
import os
import subprocess
import tempfile
import time
import unittest
from unittest.mock import patch

from sspks.build.sspks_dockerfile import apply_checkout
from sspks.build.sspks_steps import STEP_EXECUTORS
from sspks.build.sspks_toolchain import prepare_script_tools
from sspks.runtime.sspks_core import DependencyArchiveError, INSTALL_DIR
from sspks.sources.sspks_resources import POLICY
from sspks.sources.sspks_images import buildkit_reference


BASE = "sha256:" + "a" * 64
OLD = "sha256:" + "b" * 64
NEW = "sha256:" + "c" * 64
PYTHON = dict(tool="python", version="3.13.2", tag="3.13.2-slim", image="docker.io/library/python@" + NEW)
NODE = dict(tool="node", version="24.1.2", tag="24.1.2", image="docker.io/library/node@" + NEW)


@patch.dict(os.environ, SPK_WORKER_TARGET_PLATFORM="linux/amd64", SPK_BUILD_IMAGE_REGISTRIES="docker.io",
            SPK_TOOLCHAIN_PUBLIC_ENABLED="true", SPK_TOOLCHAIN_MIRROR_FALLBACKS="")
class DockerfileAdaptationTest(unittest.TestCase):
    def setUp(self):
        folder = tempfile.TemporaryDirectory()
        self.addCleanup(folder.cleanup)
        self.root = Path(folder.name).resolve()
        self.env = dict(PATH=os.environ["PATH"], HOME=str(self.root), GIT_CONFIG_GLOBAL="/dev/null",
                        GIT_CONFIG_NOSYSTEM="1")
        self.git("init", "-q", "--template=")
        self.catalog = dict(adaptDockerfile=True, allowUpgrade=True, autoResolve=True, trialBuild=True,
                            resolved=[PYTHON, NODE])
        self.task = dict(projectId="service-a", environmentPlan=dict(enabled=True, baseImage=BASE, catalog=self.catalog))
        self.stage = dict(executor="buildkit-shell", autoToolchain="buildkit", workDirectory=".",
                          command="docker buildx build --platform=linux/amd64 -f build/api.Dockerfile .",
                          image=BASE, toolchainLock="linux/amd64;bash=5;docker=28;buildx=0.21")
        self.source = f"FROM python:3.12-slim@{OLD} AS base\nFROM base AS run\n"
        self.pin({"pyproject.toml": '[project]\nrequires-python=">=3.13,<3.14"\n',
                  "build/api.Dockerfile": self.source})

    def git(self, *args):
        return subprocess.check_output(["git", *args], cwd=self.root, env=self.env, text=True).strip()

    def pin(self, files):
        for name, value in files.items():
            path = self.root / name
            path.parent.mkdir(parents=True, exist_ok=True)
            path.write_text(value)
        self.git("add", *files)
        self.git("-c", "user.name=Fixture", "-c", "user.email=fixture@example.org", "commit", "-qm", "input")
        self.commit = self.git("rev-parse", "HEAD")

    def prepare(self):
        stages = prepare_script_tools({"stages": [self.stage]}, self.root, self.commit, self.env,
                                      time.monotonic()+20, lambda phase: None, task=self.task)
        return stages[0]

    def test_exact_checkout_gets_only_its_approved_copy(self):
        original = self.root / "build/api.Dockerfile"
        original.write_text("local edits must survive")
        chosen = self.prepare()
        self.assertNotIn("_dockerfilePlan", self.stage)
        self.assertEqual(self.stage["command"], chosen["command"])
        self.assertIn("Dockerfile upgrade: 1 python 3.12 3.13.2 " + OLD + " " + NEW,
                      (self.root / "prepare-toolchain.log").read_text())
        trial = self.root / "trial"
        trial.mkdir()
        (trial / ".git").write_text("gitdir: ../.git\n")
        _, options = STEP_EXECUTORS["buildkit-shell"].prepare(chosen, trial, 1)
        # Exercise the same shell checkout and overlay as the real worker. BuildKit does not run here.
        job = self.root / "job"
        job.mkdir()
        script = '''
set -eu
source "$script_dir/sspks/build/sspks_inputs.sh"
check_buildkit() { :; }
empty_source=0
recipe_digest_file=
prepare_step_inputs "$checkout" "$commit" _ _ "" custom . dist "$job"
'''
        subprocess.run(["bash", "-c", script], cwd=self.root, check=True, capture_output=True,
                       env=dict(self.env, **options, job=str(job), checkout=str(trial),
                                commit=self.commit, script_dir=str(INSTALL_DIR)))
        expected = f"FROM docker.io/library/python:3.13.2-slim@{NEW} AS base\nFROM base AS run\n"
        self.assertEqual(expected, (job / "source/build/api.Dockerfile").read_text())
        self.assertEqual("local edits must survive", original.read_text())
        self.assertEqual(self.source.strip(), self.git("show", "HEAD:build/api.Dockerfile"))

    def test_promote_only_after_verifying_checkout_and_plan_hashes(self):
        stage = self.prepare()
        _, options = STEP_EXECUTORS["buildkit-shell"].prepare(stage, self.root, 1)
        path = Path(options["SPK_WORKER_DOCKERFILE_PLAN"])
        digest = options["SPK_WORKER_DOCKERFILE_HASH"]
        target = self.root / "build/api.Dockerfile"
        target.write_text("different content")
        with self.assertRaises(DependencyArchiveError):
            apply_checkout(self.root, path, digest)
        self.assertEqual("different content", target.read_text())
        target.unlink()
        other = self.root / "unrelated"
        other.write_text(self.source)
        target.symlink_to(other)
        with self.assertRaises(DependencyArchiveError):
            apply_checkout(self.root, path, digest)
        self.assertEqual(self.source, other.read_text())
        path.write_text("{}")
        with self.assertRaises(DependencyArchiveError):
            apply_checkout(self.root, path, digest)

    @patch.dict(os.environ, SPK_TOOLCHAIN_MIRRORS="edge=https://mirror.example")
    def test_approved_mirror_changes_only_upgraded_from_and_preserves_validation(self):
        self.addCleanup(POLICY.reset, POLICY.set({"network": {"imageMirror": "edge"}}))
        pinned = f"FROM docker.io/library/debian:12@{OLD} AS other\n"
        original = f"FROM --platform=linux/amd64 python:3.12-slim@{OLD} AS app\n"
        self.stage["command"] = "docker build ."
        self.pin({"Dockerfile": pinned + original})
        chosen = self.prepare()
        _, replacement = chosen["_dockerfilePlan"].files["Dockerfile"]
        wanted = f"FROM --platform=linux/amd64 mirror.example/library/python:3.13.2-slim@{NEW} AS app\n"
        self.assertEqual(pinned + wanted, replacement)
        self.assertEqual(pinned + original, (self.root / "Dockerfile").read_text())
        log = (self.root / "prepare-toolchain.log").read_text()
        self.assertIn("python 3.13.2: range overlaps", log)
        self.assertNotIn("mirror.example", log)
        inline = "docker build -f - . <<'DONE'\n" + original + "DONE\n"
        self.stage["command"] = inline
        self.assertEqual(inline.replace(original, wanted), self.prepare()["command"])
        with patch.dict(os.environ, SPK_TOOLCHAIN_MIRRORS=""):
            with self.assertRaisesRegex(DependencyArchiveError, "SPK_TOOLCHAIN_MIRRORS"):
                self.prepare()
            # An unchanged stage does not make use of a mirror.
            self.pin({"pyproject.toml": '[project]\nrequires-python=">=3.12,<3.14"\n'})
            self.assertEqual(self.stage, self.prepare())

    def test_inline_heredoc_uses_subdirectory_manifest(self):
        self.task["projectId"] = "frontend-b"
        self.pin({"client/package.json": '{"engines":{"node":">=24 <25"}}'})
        command = "cat > Dockerfile <<'EOF'\nFROM node:22 AS ui\nRUN npm ci\nEOF\ndocker buildx build ."
        self.stage.update(command=command, workDirectory="client")
        chosen = self.prepare()
        self.assertEqual(command.replace("node:22", "docker.io/library/node:24.1.2@" + NEW), chosen["command"])
        self.assertEqual(command, self.stage["command"])
        self.assertTrue(chosen["_dockerfilePlan"].fingerprint)
        self.stage["command"] = "docker build -f - . <<'END'\nFROM node:22\nEND\n"
        self.assertIn("node:24.1.2@" + NEW, self.prepare()["command"])

    @patch.dict(os.environ, SPK_TOOLCHAIN_MIRRORS="edge=https://mirror.example,backup=https://backup.example",
                SPK_TOOLCHAIN_MIRROR_FALLBACKS="edge=backup")
    def test_preflight_selects_matching_spare_for_adapted_bases_only(self):
        self.addCleanup(POLICY.reset, POLICY.set({"network": {"imageMirror": "edge"}}))
        body = b'{"schemaVersion":2}'
        pin = "sha256:" + hashlib.sha256(body).hexdigest()
        self.catalog["resolved"] = [dict(PYTHON, image="docker.io/library/python@" + pin)]
        unchanged = f"FROM docker.io/library/debian:12@{OLD} AS other\n"
        self.pin({"build/api.Dockerfile": unchanged + self.source})
        commands = []
        original_run = subprocess.run

        def inspect(command, **opts):
            if command[0] != "docker":
                return original_run(command, **opts)
            self.assertEqual(["docker", "buildx", "imagetools", "inspect", "--raw"], command[:-1])
            commands.append(command[-1])
            if len(commands) == 1:
                return subprocess.CompletedProcess(command, 1, stderr=b"502 Bad Gateway")
            return subprocess.CompletedProcess(command, 0, stdout=body)

        with patch.object(subprocess, "run", side_effect=inspect):
            chosen = self.prepare()
        self.assertEqual(["mirror.example/library/python@" + pin, "backup.example/library/python@" + pin], commands)
        _, text = chosen["_dockerfilePlan"].files["build/api.Dockerfile"]
        self.assertEqual(unchanged + f"FROM backup.example/library/python:3.13.2-slim@{pin} AS base\nFROM base AS run\n",
                         text)
        self.assertEqual({"backup.example/library/python:3.13.2-slim@" + pin:
                          "docker.io/library/python:3.13.2-slim@" + pin}, chosen["_dockerfilePlan"].origins)

    @patch.dict(os.environ, SPK_TOOLCHAIN_MIRRORS="edge=https://mirror.example,backup=https://backup.example",
                SPK_TOOLCHAIN_MIRROR_FALLBACKS="edge=backup")
    def test_buildkit_probe_rejects_mismatch_or_authorization_and_supports_container_only_buildx(self):
        self.addCleanup(POLICY.reset, POLICY.set({"network": {"imageMirror": "edge"}}))
        for reply in (subprocess.CompletedProcess([], 0, stdout=b"wrong digest"),
                      subprocess.CompletedProcess([], 1, stderr=b"401 unauthorized"),
                      subprocess.CompletedProcess([], 1, stderr=b"x509: invalid certificate")):
            with patch.object(subprocess, "run", return_value=reply) as probe:
                with self.assertRaises(DependencyArchiveError):
                    buildkit_reference(NODE["image"], time.monotonic() + 20)
                probe.assert_called_once()
        missing = subprocess.CompletedProcess([], 1, stderr=b"docker: 'buildx' is not a docker command.")
        with patch.object(subprocess, "run", return_value=missing) as probe:
            self.assertEqual("mirror.example/library/node@" + NEW,
                             buildkit_reference(NODE["image"], time.monotonic() + 20))
            probe.assert_called_once()

    def test_generated_context_is_a_symbol_never_used_to_access_host_paths(self):
        command = ('cat > "$directory/other" <<EOF\ncd /ignored\nEOF\n'
                   'cat > "$directory/Dockerfile" <<\'FILE\'\nFROM python:3.12-slim AS app\n'
                   'RUN echo no-script-changes\nFILE\n'
                   'docker buildx build --builder "$builder" --platform linux/amd64 \\\n'
                   ' --progress plain --target app --output type=local,dest=out "$directory"')
        self.stage["command"] = command
        chosen = self.prepare()
        self.assertEqual({}, chosen["_dockerfilePlan"].files)
        self.assertEqual(command.replace("python:3.12-slim", "docker.io/library/python:3.13.2-slim@" + NEW),
                         chosen["command"])
        self.stage["command"] = command.replace('dest=out "$directory"', 'dest=out "$other"')
        self.assertEqual(self.stage, self.prepare())

    def test_alternate_compilers_and_context_paths(self):
        markers = {
            "service/go.mod": "module example.org/tree\ngo 1.25\n",
            "service/Cargo.toml": '[package]\nrust-version = "1.85"\n',
            "service/pom.xml": '<project><properties><java.version>21</java.version></properties></project>',
            "service/Dockerfile": ("FROM golang:1.24 AS go\nFROM rust:1.80 AS rust\n"
                                   "FROM maven:3.9.9-eclipse-temurin-17 AS java\nFROM scratch\n"),
        }
        self.pin(markers)
        self.stage["command"] = "docker build ./service"
        self.catalog["resolved"] = [
            dict(tool="go", tag="1.25.1", version="1.25.1", image="docker.io/library/golang@" + NEW),
            dict(tool="rust", tag="1.86.0", version="1.86.0", image="docker.io/library/rust@" + NEW),
            dict(tool="jdk", tag="3.9.9-eclipse-temurin-21", version="21", image="docker.io/library/maven@" + NEW),
        ]
        chosen = self.prepare()
        _, replacement = chosen["_dockerfilePlan"].files["service/Dockerfile"]
        for base in ("golang:1.25.1", "rust:1.86.0", "maven:3.9.9-eclipse-temurin-21"):
            self.assertIn(base + "@" + NEW, replacement)

    def test_conflicting_variants_platform_and_restricted_paths_are_rejected(self):
        for destination in ("../build/api.Dockerfile", ".git/Dockerfile"):
            with patch.dict(self.stage, command=f"docker build -f {destination} ."), self.assertRaises(DependencyArchiveError):
                self.prepare()
        with patch.dict(self.stage, command=self.stage["command"].replace("amd64", "arm64")):
            with self.assertRaises(DependencyArchiveError):
                self.prepare()
        self.catalog["resolved"].append(dict(PYTHON, image="docker.io/library/python@" + BASE))
        with self.assertRaises(DependencyArchiveError):
            self.prepare()

    def test_version_registry_authorization_and_variant_are_all_required(self):
        for overrides in (dict(autoResolve=False), dict(trialBuild=False), dict(allowUpgrade=False),
                          dict(resolved=[]), dict(resolved=[NODE]),
                          dict(resolved=[dict(PYTHON, tag="3.13.2")]),
                          dict(resolved=[dict(PYTHON, version="3.14.0", tag="3.14.0-slim")]),
                          dict(resolved=[dict(PYTHON, image="docker.io/team/python@" + NEW)]),
                          dict(resolved=[dict(PYTHON, image="docker.io/library/python:latest")])):
            with self.subTest(overrides=overrides), patch.dict(self.catalog, overrides):
                with self.assertRaises(DependencyArchiveError):
                    self.prepare()
        for key, value in (("SPK_BUILD_IMAGE_REGISTRIES", "registry.example"), ("SPK_TOOLCHAIN_PUBLIC_ENABLED", "false")):
            with patch.dict(os.environ, {key: value}), self.assertRaises(DependencyArchiveError):
                self.prepare()

    def test_duplicate_unauthorized_or_replayed_input_cannot_replace_pins(self):
        self.stage.update(command="docker buildx build .")
        self.pin({"Dockerfile": self.source})
        for change in (dict(replay=True), dict(environmentPlan=None)):
            with patch.dict(self.task, change), self.assertRaises(DependencyArchiveError):
                self.prepare()
        with patch.dict(self.task["environmentPlan"], baseImage=OLD), self.assertRaises(DependencyArchiveError):
            self.prepare()
        with patch.dict(self.catalog, adaptDockerfile=False), self.assertRaises(DependencyArchiveError):
            self.prepare()
        self.pin({"pyproject.toml": '[project]\nrequires-python=">=3.12,<3.14"\n'})
        self.assertEqual(self.stage, self.prepare())
