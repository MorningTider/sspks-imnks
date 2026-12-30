"""Opt-in smoke check against cached Docker images. Never pull, prune, retag or run a project."""
import json
import os
from pathlib import Path
import subprocess
import tempfile
import time
import unittest
from unittest.mock import patch
import uuid

from sspks.build import sspks_environment as env
from sspks.build.sspks_trial import docker, stopped
from sspks.runtime import sspks_inventory, sspks_workspace
from sspks.runtime.sspks_reclamation import Reclaimer
from sspks.sources import sspks_image_recovery as recovery


def inspect(reference):
    return json.loads(subprocess.check_output(["docker", "image", "inspect", "--format",
                          '{{json .}}', reference], timeout=10))


@unittest.skipUnless(os.getenv("SPK_TEST_ENVIRONMENT_DOCKER") == "1", "Opt-in local Docker trial")
class DockerTrialTest(unittest.TestCase):
    def test_portable_kit_compiler_and_shared_library(self):
        reference = "public.ecr.aws/docker/library/python:3.12-slim-bookworm"
        original = inspect(reference)
        base = original["Id"]
        task = str(uuid.uuid4())
        label = "com.morningtider.sspks.trial"
        deadline = time.monotonic() + 180

        def discard_trials():
            # Also clean up a generated image if its own preflight fails before returning its ID.
            images = subprocess.check_output(["docker", "image", "ls", "--quiet", "--no-trunc",
                                              "--filter", f"label={label}={task}"], text=True, timeout=10)
            for image in images.splitlines():
                record = inspect(image)
                self.assertEqual(record["Id"], image)
                self.assertNotEqual(base, image)
                self.assertEqual(record["Config"]["Labels"][label], task)
                self.assertFalse(record.get("RepoTags") or record.get("RepoDigests"))
                subprocess.run(["docker", "image", "rm", "--no-prune", image], check=True, timeout=15,
                               stdout=subprocess.DEVNULL)

        self.addCleanup(discard_trials)
        with tempfile.TemporaryDirectory() as temp, patch.dict(os.environ,
                SPK_WORKER_RESOURCE_ROOT=str(Path(temp) / "resources"), SPK_CACHE_POOL="",
                SPK_WORKER_TARGET_PLATFORM="linux/" + original["Architecture"], SPK_BUILD_IMAGE_REGISTRIES=""):
            environment = {key: os.environ[key] for key in ("PATH", "HOME", "DOCKER_HOST") if key in os.environ}
            environment.update(SPK_WORKER_TASK_ID=task, SPK_WORKER_PROJECT_ID=str(uuid.uuid4()),
                               SPK_WORKER_EMPTY_SOURCE="1")

            def run(image, command):
                return env.sandbox(image, command, environment, deadline).strip()

            # Use the cached image's actual interpreter and zlib. The unique soname requires the kit's lib path.
            library = run(base, "readlink -f /lib/*/libz.so.1")
            self.assertRegex(library, r"^/(usr/)?lib/[\w-]+/libz\.so\.[\d.]+$")
            version = run(base, "python3 -c 'import zlib; print(zlib.ZLIB_RUNTIME_VERSION)'")
            kit = Path(temp) / "sspks-kit"
            (kit / "bin").mkdir(parents=True)
            (kit / "lib").mkdir()
            compiler = kit / "bin" / "sspks-kitcc"
            compiler.write_text("""#!/usr/local/bin/python3
import ctypes, sys
lib = ctypes.CDLL("libsspks-test.so")
lib.zlibVersion.restype = ctypes.c_char_p
version = lib.zlibVersion().decode("ascii")
if sys.argv[1:] == ["--version"]:
    print(version)
else:
    compile("x = 42", "trial", "exec")
    print("compiled", version)
""")
            compiler.chmod(0o755)
            with stopped(base, environment, deadline) as container:
                docker(environment, deadline, "cp", container + ":" + library, str(kit / "lib/libsspks-test.so"))
                docker(environment, deadline, "cp", str(kit), container + ":/opt/sspks-kit")
                # The donor can provide the kit, but cannot satisfy the approved Bash requirement by itself.
                donor = docker(environment, deadline, "commit", "--change", "ENV PATH=/opt/sspks-kit/bin",
                               "--change", "ENV LD_LIBRARY_PATH=/opt/sspks-kit/lib",
                               "--change", f"LABEL {label}={task}", container)
            stage = dict(autoToolchain="script", executor="shell", command="sspks-kitcc", image=base,
                         toolchainLock=env.worker_target_platform() + ";bash=5")
            plan = dict(baseImage=base, enabled=True, generate=False, candidates=[donor], revision=1,
                        catalog={"requirements": {"tool:sspks-kitcc": version}})
            with self.assertRaisesRegex(env.DependencyArchiveError, "No compatible approved environment"):
                env.preflight({"environmentPlan": plan}, [stage], Path(temp), "", environment, deadline)
            plan["generate"] = True
            selected, = env.preflight({"environmentPlan": plan}, [stage], Path(temp), "", environment, deadline)
            image = selected["image"]
            self.assertNotIn(image, (base, donor))
            self.assertIn(f"COMPOSED {image} {donor}", (Path(temp) / "prepare-toolchain.log").read_text())
            self.assertEqual("compiled " + version, run(image, "sspks-kitcc"))
            self.assertEqual(version, run(donor, "sspks-kitcc --version"))
            self.assertEqual(base, stage["image"])
            self.assertEqual(base, inspect(reference)["Id"])
            run(base, "test ! -e /opt/sspks-tools && test ! -e /opt/sspks-kit && ! command -v sspks-kitcc")

    def test_trial_backup_and_recovery(self):
        donor = inspect("public.ecr.aws/docker/library/python:3.12-slim-bookworm")
        task = str(uuid.uuid4())
        deadline = time.monotonic() + 180

        def discard(image):
            record = inspect(image)
            self.assertEqual(task, record["Config"]["Labels"]["com.morningtider.sspks.trial"])
            self.assertFalse(record.get("RepoTags"))
            self.assertNotEqual(image, donor["Id"])
            subprocess.run(["docker", "image", "rm", "--no-prune", image], check=True, timeout=15,
                           stdout=subprocess.DEVNULL)

        with tempfile.TemporaryDirectory() as temp, patch.dict(os.environ,
                SPK_WORKER_RESOURCE_ROOT=str(Path(temp) / "resources"), SPK_CACHE_POOL="",
                SPK_WORKER_TARGET_PLATFORM="linux/" + donor["Architecture"], SPK_WORKER_TASK_ID=task,
                SPK_WORKER_PROJECT_ID=str(uuid.uuid4()), SPK_BUILD_IMAGE_REGISTRIES=""):
            environment = {key: os.environ[key] for key in ("PATH", "HOME", "DOCKER_HOST", "SPK_WORKER_TASK_ID",
                           "SPK_WORKER_PROJECT_ID") if key in os.environ}
            commands = {"python": "python3 --version", "bash": "bash --version"}
            with stopped(donor["Id"], environment, deadline) as container:
                base = docker(environment, deadline, "commit", "--change", "ENV PATH=/usr/bin:/bin",
                              "--change", "LABEL com.morningtider.sspks.trial=" + task, container)
            self.addCleanup(discard, base)
            self.assertNotIn("python", env.probe(base, commands, environment, deadline))
            self.assertIn("python", env.probe(donor["Id"], commands, environment, deadline))
            # Hide Bash in this donor, so the base and donor can each satisfy only one tool.
            with stopped(donor["Id"], environment, deadline) as container:
                partial = docker(environment, deadline, "commit", "--change", "ENV PATH=/usr/local/bin",
                                 "--change", "LABEL com.morningtider.sspks.trial=" + task, container)
            self.addCleanup(discard, partial)
            environment["SPK_WORKER_EMPTY_SOURCE"] = "1"
            stage = dict(autoToolchain="script", executor="shell", command="python3 app.py", image=base,
                         toolchainLock=env.worker_target_platform() + ";bash=5;python=3.12")
            plan = dict(baseImage=base, enabled=True, generate=True, candidates=[partial], revision=1)
            with self.assertRaises(env.DependencyArchiveError):
                env.preflight({}, [stage], Path(temp), "", environment, deadline)
            selected = env.preflight({"environmentPlan":plan}, [stage], Path(temp), "", environment, deadline)
            image = selected[0]["image"]
            self.assertNotIn(image, (base, partial, donor["Id"]))
            self.assertIn("COMPOSED", (Path(temp)/"prepare-toolchain.log").read_text())
            try:
                self.assertTrue(env.probe(image, commands, environment, deadline)["python"].startswith("3.12."))
                env.trial(image, commands, environment, deadline)
                events = []
                observed = sspks_inventory._inspect([image, donor["Id"]])
                self.assertEqual(task, observed[image][1])
                self.assertGreater(observed[image][0], 0)
                self.assertIsNone(observed[donor["Id"]][1])
                recovery.backup(image, environment, deadline, events.append)
                self.assertTrue((recovery.backup_root() / (image[7:] + ".tar")).is_file(), events)
            finally:
                discard(image)
            self.assertTrue(recovery.recover(image, environment, Path(temp), deadline, events.append), events)
            try:
                self.assertEqual(image, inspect(image)["Id"])
                env.trial(image, commands, environment, deadline)
                self.check_reclaim(Path(temp), image, environment)
            finally:
                if subprocess.run(["docker", "image", "inspect", image], stdout=subprocess.DEVNULL,
                                  stderr=subprocess.DEVNULL, timeout=10).returncode == 0:
                    discard(image)

    def check_reclaim(self, root, image, environment):
        # Use an isolated pool and a simulated expired trial receipt for the test-owned image only.
        member = "wi-" + uuid.uuid4().hex[:20]
        directory = root / "trial-pool" / member
        directory.mkdir(mode=0o700, parents=True)
        scope = sspks_workspace.managed_scope(directory, member)
        (directory / ("sspks-worker-" + scope)).mkdir(mode=0o700)
        owner = Reclaimer(directory.parent)
        command = dict(id=str(uuid.uuid4()), imageId=image, reference=image,
                       expiresAt=int(time.time()*1000) + 20000)
        with patch.dict(os.environ, SPK_CACHE_POOL=member, SPK_WORKER_NAME=member,
                        SPK_WORKER_INSTANCE_ROOT=str(directory)), patch("sspks.runtime.sspks_monitor.host_id",
                                                                     return_value="a"*64):
            measured = dict(environment, SPK_WORKER_CONTAINER_SCOPE=scope)
            sspks_inventory.register_trial(image, measured)
            self.assertEqual("BLOCKED", sspks_inventory.reclaim(owner, command)["state"])
            future = int((time.time() + 8*86400)*1000)
            with patch.object(sspks_inventory, "now", return_value=future):
                command.update(id=str(uuid.uuid4()), expiresAt=future+20000)
                self.assertEqual("SUCCEEDED", sspks_inventory.reclaim(owner, command)["state"])
                self.assertEqual("BLOCKED", sspks_inventory.reclaim(owner, command)["state"])
