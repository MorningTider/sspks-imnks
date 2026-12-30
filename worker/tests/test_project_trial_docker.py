"""Opt-in offline integration covering a real checkout, compilation and single-pass fallback."""
from pathlib import Path
import os
import subprocess
import tarfile
import tempfile
import time
import unittest
from unittest.mock import patch
import uuid

from sspks.build.sspks_trial import docker, stopped
from sspks.runtime import worker
from sspks.runtime.sspks_core import read_image_evidence


@unittest.skipUnless(os.getenv("SPK_TEST_ENVIRONMENT_DOCKER") == "1", "Opt-in local Docker trial")
class ProjectTrialDockerTest(unittest.TestCase):
    def test_application_trial_and_rollback(self):
        deadline = time.monotonic() + 180
        reference = "public.ecr.aws/docker/library/python:3.12-slim-bookworm"
        env = {name: os.environ[name] for name in ("HOME", "PATH", "DOCKER_HOST") if name in os.environ}
        owner = str(uuid.uuid4())
        label = "com.morningtider.sspks.trial"
        source, arch = docker(env, deadline, "image", "inspect", "--format",
                              "{{.Id}} linux/{{.Architecture}}", reference).split()
        original = source

        def discard(image):
            self.assertNotEqual(original, image)
            spec = '{{.Id}} {{index .Config.Labels "' + label + '"}} {{len .RepoTags}} {{len .RepoDigests}}'
            self.assertEqual(f"{image} {owner} 0 0", docker(env, deadline, "image", "inspect", "--format", spec, image))
            docker(env, deadline, "image", "rm", "--no-prune", image)

        def derive(change):
            with stopped(original, env, deadline) as container:
                image = docker(env, deadline, "commit", "--change", change, "--change",
                               f"LABEL {label}={owner}", container)
                self.addCleanup(discard, image)
                return image

        with tempfile.TemporaryDirectory(dir="/tmp") as tmp, patch.dict(
                os.environ, SPK_WORKER_RESOURCE_ROOT=str(Path(tmp) / "resources"), SPK_CACHE_POOL="",
                SPK_TOOLCHAIN_PUBLIC_ENABLED="false", SPK_WORKER_TARGET_PLATFORM=arch):
            root = Path(tmp).resolve() / ("sspks-worker-" + uuid.uuid4().hex[:24])
            root.mkdir()
            # Lock from an earlier Python revision; simulate a runner missing its tool via PATH.
            base = derive("ENV PATH=/usr/bin:/bin")
            broken = derive("ENV TRIAL_TEST_BROKEN=1")
            project = str(uuid.uuid4())
            stage = dict(image=base, executor="shell", stepKey="app", inputSteps=[], workDirectory="src",
                         artifactPath="dist", command="python3 build.py", autoToolchain="script",
                         toolchainLock=arch + ";bash=5;python=3.11.9")
            pipeline = dict(id="rev1", schemaVersion=19, template="shell", image=base, stages=[stage], packageStep="app")

            def application(name, candidates):
                workspace = root / name
                workspace.mkdir()
                git = ["git", "-C", str(workspace)]
                subprocess.run([*git, "init", "--template=", "-q"], check=True)
                src = workspace / "src"
                src.mkdir()
                (src / "pyproject.toml").write_text('[project]\nrequires-python = ">=3.12,<3.13"\n')
                (src / "library.py").write_text("def add(a, b): return a + b\n")
                (src / "build.py").write_text(
                    "import os, py_compile, sys, pathlib, library\n"
                    "assert sys.version_info[:2] == (3, 12) and library.add(5, 7) == 12\n"
                    "assert not os.getenv('TRIAL_TEST_BROKEN'), 'reject this runner'\n"
                    "pathlib.Path('dist').mkdir()\n"
                    "py_compile.compile('library.py', 'dist/library.pyc', doraise=True)\n")
                subprocess.run([*git, "add", "src"], check=True)
                subprocess.run([*git, "-c", "user.name=Test", "-c", "user.email=test@example.org",
                                "commit", "-q", "-m", name], check=True)
                commit = subprocess.check_output([*git, "rev-parse", "HEAD"], text=True).strip()
                plan = dict(enabled=True, baseImage=base, generate=False, candidates=candidates,
                            catalog=dict(trialBuild=True, allowUpgrade=True))
                task = dict(id=owner, projectId=project, pipelineRevisionId="rev1", image=base,
                            repository="https://example.org/tests/app", commitSha=commit,
                            targetPlatform=arch, environmentPlan=plan)
                events = []
                # A fresh local fixture has already supplied the source. All application steps use real Docker.
                with (root / "worker.lock").open("a+") as lock, patch.object(worker, "fetch_pinned_source"):
                    archive, _ = worker.build(task, workspace, events.append, lock.fileno(), pipeline,
                                              application_only=True)
                self.assertEqual(["prepare-toolchain", "custom-stage-1", "archive-application"], events)
                self.assertEqual(source, read_image_evidence(workspace / "image-evidence")["actualImageId"])
                with tarfile.open(archive, "r:gz") as output:
                    self.assertEqual(["dist", "dist/library.pyc"], output.getnames())
                    self.assertGreater(output.getmember("dist/library.pyc").size, 64)
                self.assertFalse(any(workspace.glob("project-trial-*")))
                return (workspace / "prepare-toolchain.log").read_text()

            good = application("first", [source])
            self.assertIn("python 3.11.9 3.12.", good)
            self.assertIn("Environment trial: PASSED", good)
            other = application("next", [broken, source])
            self.assertIn("Environment trial: ROLLBACK", other)
            self.assertIn("Environment trial: RECOVERED", other)
            self.assertEqual(1, other.count("Environment selection:"))
            self.assertTrue(other.endswith("Environment trial: CHECKED\n"))
            self.assertEqual(base, stage["image"])
