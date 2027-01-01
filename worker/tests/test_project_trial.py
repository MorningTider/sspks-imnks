"""Real approved step orchestration, without pulling images or contacting an upstream."""
import json
from pathlib import Path
import os
import subprocess
import tarfile
import tempfile
import time
import unittest
import uuid
from unittest.mock import patch

from sspks.build import sspks_environment as env
from sspks.build import sspks_project_trial as trial
from sspks.build import sspks_steps as steps
from sspks.runtime.sspks_core import BUILD_LOG_LIMIT, BuildLeaseRevoked, DependencyArchiveError, stage_log_report

BASE, FIRST, NEW, GENERATED = ("sha256:" + c * 64 for c in "abcd")


class ProjectTrialTest(unittest.TestCase):
    def setUp(self):
        temp = tempfile.TemporaryDirectory()
        self.addCleanup(temp.cleanup)
        self.path = Path(temp.name)
        self.task = dict(id=str(uuid.uuid4()), projectId=str(uuid.uuid4()), pipelineRevisionId="revision",
                         environmentPlan=dict(enabled=True, baseImage=BASE, candidates=[FIRST], generate=True,
                                              catalog={"trialBuild": True, "allowUpgrade": True}))
        self.env = {"SPK_WORKER_CACHE_SCOPE": "approved", "SPK_WORKER_EMPTY_SOURCE": "1",
                    "SPK_WORKER_TASK_ID": self.task["id"], "SPK_WORKER_PROJECT_ID": self.task["projectId"]}
        self.steps = [dict(image=BASE, workDirectory=".", command="python3 app.py", executor="shell",
                           stepKey="compile", inputSteps=[], autoToolchain="script",
                           toolchainLock="linux/amd64;bash=5.2;python=3.12.16")]
        self.task["environmentPlan"]["catalog"]["requirements"] = {"python": ">=3.13,<3.14"}
        self.versions = {BASE: "3.12.16", FIRST: "3.13.1", NEW: "3.13.2", GENERATED: "3.13.1"}
        self.failing_images = set()
        self.runs = []
        self.phases = []
        self.attempt = 0
        for context in (
            patch.dict(os.environ, SPK_WORKER_RESOURCE_ROOT=str(self.path / "cache"), SPK_CACHE_POOL="",
                       SPK_WORKER_TARGET_PLATFORM="linux/amd64"),
            patch.object(env, "inspect_cached_image", side_effect=lambda image, **kw: (image, image, "linux/amd64")),
            patch.object(env, "probe", side_effect=lambda image, *args: {"bash": "5.2", "python": self.versions[image]}),
            patch.object(env, "trial"), patch.object(env, "backup"),
        ):
            context.start()
            self.addCleanup(context.stop)

    def run_build(self):
        self.attempt += 1
        self.workspace = self.path / str(self.attempt)
        self.workspace.mkdir()
        (self.workspace / "sspks-release-assets.json").write_text("[]")
        self.env["SPK_WORKER_RELEASE_ASSETS"] = str(self.workspace / "sspks-release-assets.json")
        self.phases.clear()
        return trial.run(self.task, self.steps, "compile", self.workspace, "a" * 40, self.workspace / "metadata",
                         self.env, 4, self.phases.append, time.monotonic() + 30, self.execute)

    def execute(self, stages, key, folder, commit, metadata, environ, fd, log, deadline):
        self.assertEqual("compile", key)
        self.assertEqual(self.workspace, folder.parent)
        self.assertFalse((folder / "payload").exists())
        self.assertEqual(folder, Path(environ["SPK_WORKER_RELEASE_ASSETS"]).parent)
        self.assertEqual(folder, Path(environ["TMPDIR"]))
        self.assertEqual(4, fd)
        log("custom-stage-1")
        image = stages[0]["image"]
        self.runs.append(image)
        payload = folder / "payload"
        payload.mkdir()
        (payload / "product").write_text(image)
        evidence = folder / "stage-1-image-evidence"
        evidence.write_text(image + "\nlinux/amd64\n")
        (folder / "custom-stage-1.log").write_text(image)
        if image in self.failing_images:
            raise subprocess.CalledProcessError(1, ["builder"])
        return payload, evidence

    def test_rollback_uses_only_last_proven_compatible_image_and_new_workspace(self):
        self.run_build()
        self.task["environmentPlan"]["candidates"] = [NEW, FIRST]
        self.failing_images = {NEW}
        payload, evidence = self.run_build()
        self.assertEqual([FIRST, NEW, FIRST], self.runs)
        self.assertEqual(FIRST, (payload / "product").read_text())
        self.assertEqual(FIRST, (self.workspace / "custom-stage-1.log").read_text())
        self.assertEqual(FIRST, evidence.read_text().splitlines()[0])
        self.assertEqual(["custom-stage-1"], self.phases)
        report = (self.workspace / "prepare-toolchain.log").read_text()
        self.assertIn("Environment trial: RECOVERED", report)
        self.assertTrue(report.endswith("Environment trial: CHECKED\n"))
        self.assertIn("Environment selection: 1 DIRECT " + FIRST, report)
        self.assertNotIn("Environment selection: 1 DIRECT " + NEW, report)
        self.assertEqual(1, report.count("Environment selection:"))
        self.assertEqual(BASE, self.steps[0]["image"])

    def test_unchanged_base_attests_without_rebuilding_or_selecting_anything(self):
        self.task["environmentPlan"]["catalog"]["requirements"] = {}
        def unchanged(steps, key, root, *args):
            self.assertEqual(self.workspace, root)
            self.assertEqual(BASE, steps[0]["image"])
            return "application", "evidence"
        self.execute = unchanged
        self.assertEqual(("application", "evidence"), self.run_build())
        report = (self.workspace / "prepare-toolchain.log").read_text()
        self.assertIn("Environment trial: CHECKED", report)
        self.assertNotIn("Environment trial: STARTED", report)
        self.assertNotIn("Environment selection:", report)

    def test_expired_or_malformed_history_never_authorizes_an_extra_attempt(self):
        self.run_build()
        self.task["environmentPlan"]["candidates"] = [NEW, FIRST]
        self.failing_images = {NEW}
        receipt, = (self.path / "cache/environment-trials").iterdir()
        os.utime(receipt, (1, 1))
        with self.assertRaises(subprocess.CalledProcessError):
            self.run_build()
        receipt.write_text("not a receipt")
        with self.assertRaises(subprocess.CalledProcessError):
            self.run_build()
        self.assertEqual([FIRST, NEW, NEW], self.runs)

    def test_managed_layers_require_a_stable_selection_and_every_trial_check(self):
        self.steps[0].update(executor="buildkit-shell", autoToolchain="buildkit", artifactPath="dist",
                             toolchainLock="linux/amd64;bash=5.2;docker=27.0;buildx=0.17;python=3.12.16")
        self.execute = steps.run_pipeline_steps
        imports = []

        def command(args, environment, *_):
            self.assertEqual("1", environment.get("SPK_WORKER_PROJECT_TRIAL"))
            image = args[3]
            source = environment.get("SPK_LAYER_IMPORT")
            output = environment.get("SPK_LAYER_EXPORT")
            previous = json.loads((Path(source) / "1/index.json").read_text())["generation"] if source else None
            imports.append((image, bool(output), previous))
            if output:
                cache = Path(output) / "1"
                cache.mkdir()
                (cache / "index.json").write_text(json.dumps(dict(schemaVersion=2, manifests=[{}],
                                                                  generation=self.attempt)))
            evidence = Path(environment["SPK_WORKER_IMAGE_EVIDENCE"])
            evidence.write_text((BASE if self.attempt == 3 else image) + "\nlinux/amd64\n")
            if image in self.failing_images:
                raise subprocess.CalledProcessError(1, args)
            with tarfile.open(args[4], "w") as archive:
                archive.addfile(tarfile.TarInfo("product"))

        def probe(image, *_):
            return dict(bash="5.2", docker="27.0", buildx="0.17", python=self.versions[image])

        with patch.dict(os.environ, SPK_CACHE_POOL="managed", SPK_BUILDKIT_PROJECT_CACHE="true"), \
                patch.object(env, "probe", side_effect=probe), patch.object(steps, "run_build_command", side_effect=command):
            self.run_build()  # An unproven selection cannot seed the shared cache.
            self.run_build()
            with self.assertRaisesRegex(DependencyArchiveError, "inconsistent image evidence"):
                self.run_build()
            self.run_build()  # Generation 3 failed after the step itself had succeeded.
            self.task["environmentPlan"]["candidates"] = [NEW, FIRST]
            self.failing_images.add(NEW)
            self.run_build()  # Both the new selection and its fallback are independent.
            self.task["pipelineRevisionId"] = "other"
            self.task["environmentPlan"]["candidates"] = [FIRST]
            self.run_build()
        self.assertEqual(imports, [(FIRST, False, None), (FIRST, True, None), (FIRST, True, 2),
                                   (FIRST, True, 2), (NEW, False, None), (FIRST, False, None), (FIRST, False, None)])

    def test_only_selected_catalog_evidence_is_promoted(self):
        plan = self.task["environmentPlan"]
        plan["catalog"]["autoResolve"] = True
        plan["candidates"] = []
        def rows(*args):
            log = args[-1]
            self.versions[NEW] = "3.14"
            log(f"Environment catalog: {GENERATED} {NEW}")
            yield NEW
            log(f"Environment catalog: {BASE} {FIRST}")
            yield FIRST
        with patch.object(env, "expanded_candidates", rows):
            self.run_build()
        report = (self.workspace / "prepare-toolchain.log").read_text()
        self.assertIn(f"Environment catalog: {BASE} {FIRST}", report)
        self.assertNotIn(f"Environment catalog: {GENERATED} {NEW}", report)
        self.assertEqual([FIRST], self.runs)

    def test_removal_or_new_constraints_prevent_fallback(self):
        self.run_build()
        self.failing_images = {NEW}
        plan = self.task["environmentPlan"]
        plan["candidates"] = [NEW]
        with self.assertRaises(subprocess.CalledProcessError):
            self.run_build()
        plan["candidates"] = [NEW, FIRST]
        plan["catalog"]["requirements"] = {"python": ">=3.13.2"}
        with self.assertRaises(subprocess.CalledProcessError):
            self.run_build()
        self.assertEqual([FIRST, NEW, NEW], self.runs)

    def test_never_borrow_success_from_other_project_or_path(self):
        self.run_build()
        self.failing_images = {NEW}
        self.task["environmentPlan"]["candidates"] = [NEW, FIRST]
        with patch.dict(self.task, projectId=str(uuid.uuid4())), self.assertRaises(subprocess.CalledProcessError):
            self.run_build()
        self.steps[0]["workDirectory"] = "backend"
        with self.assertRaises(subprocess.CalledProcessError):
            self.run_build()
        self.assertEqual([FIRST, NEW, NEW], self.runs)

    def test_failed_trial_does_not_replace_receipt_or_loop(self):
        self.run_build()
        self.failing_images = {NEW, FIRST}
        self.task["environmentPlan"]["candidates"] = [NEW, FIRST]
        with self.assertRaises(subprocess.CalledProcessError):
            self.run_build()
        self.assertEqual([FIRST, NEW, FIRST], self.runs)
        self.assertNotIn("Environment trial: CHECKED", (self.workspace / "prepare-toolchain.log").read_text())
        self.failing_images = {NEW}
        self.run_build()
        self.assertEqual([NEW, FIRST], self.runs[-2:])

    def test_retry_applies_to_affected_branches_only(self):
        session = trial._Session(self.task, self.steps, self.env, self.phases.append)
        session.current = {"1": [NEW, {}]}
        session.previous = {"1": [FIRST, {}]}
        dag = [*self.steps, dict(stepKey="docs", inputSteps=[]),
               dict(stepKey="test", inputSteps=["compile"]), dict(stepKey="ship", inputSteps=["test", "docs"])]
        self.assertFalse(session.can_retry(dag, 0))
        self.assertFalse(session.can_retry(dag, 2))
        self.assertTrue(session.can_retry(dag, 3))
        self.assertTrue(session.can_retry(dag, 4))
        session.previous.clear()
        self.assertFalse(session.can_retry(dag, 4))

    def test_large_stage_logs_preserve_complete_environment_proof(self):
        report = self.path / "prepare-toolchain.log"
        early = f"Dockerfile upgrade: 1 python 3.12 3.13.1 {BASE} {FIRST}\n"
        late = f"Environment selection: 1 DIRECT {FIRST} {FIRST}\nEnvironment trial: CHECKED\n"
        report.write_text(early + "x" * BUILD_LOG_LIMIT + "\n" + late)
        (self.path / "stage-1-image-evidence").write_text(FIRST + "\nlinux/amd64\n")
        (self.path / "custom-stage-1.log").write_text("y" * BUILD_LOG_LIMIT + "tail")
        phases = ["prepare-toolchain:0", "custom-stage-1:42"]
        path = stage_log_report(self.path, phases)
        self.assertLessEqual(path.stat().st_size, BUILD_LOG_LIMIT)
        logs = json.loads(path.read_bytes())["phaseOutputs"]
        self.assertIn(early + late, logs["prepare-toolchain"])
        self.assertTrue(logs["custom-stage-1"].endswith("tail"))
        report.write_text(early * 2000 + late)
        logs = json.loads(stage_log_report(self.path, phases).read_bytes())["phaseOutputs"]
        self.assertIn("Environment trial: FAILED", logs["prepare-toolchain"])
        self.assertNotIn("Environment trial: CHECKED", logs["prepare-toolchain"])

    def test_composed_image_is_rechecked_and_reused_only_with_live_receipt(self):
        with patch.object(env, "probe", side_effect=lambda image, *args:
                          {"python": self.versions[image]} if image == FIRST else
                          {"bash": "5.2", "python": self.versions[image]}) as probe, \
                patch.object(env, "generate", return_value=GENERATED) as generate, \
                patch.object(env, "reuse_trial", return_value=True) as reuse:
            self.run_build()
            self.run_build()
            self.assertEqual(1, generate.call_count)
            self.assertEqual(2, sum(call.args[0] == GENERATED for call in probe.call_args_list))
            reuse.return_value = False
            self.run_build()
            self.assertEqual(2, generate.call_count)

    def test_dockerfile_switch_runs_approved_application_and_never_retries_cancellation(self):
        from types import SimpleNamespace
        self.steps[0]["_dockerfilePlan"] = SimpleNamespace(fingerprint="approved")
        self.versions[BASE] = "3.12.16"
        self.task["environmentPlan"]["catalog"]["requirements"] = {}
        self.run_build()
        self.assertEqual([BASE], self.runs)
        self.execute = lambda *args: (_ for _ in ()).throw(BuildLeaseRevoked())
        with self.assertRaises(BuildLeaseRevoked):
            self.run_build()

    def test_gitfile_supports_buildkit_checkout_of_exact_source(self):
        self.env.pop("SPK_WORKER_EMPTY_SOURCE")
        original = self.execute
        def source_check(*args):
            folder = args[2]
            dest = self.path / "cloned"
            subprocess.run(["git", "init", "-q", "--template=", str(dest)], check=True)
            commit = subprocess.check_output(["git", "-C", str(folder), "rev-parse", "HEAD"], text=True).strip()
            subprocess.run(["git", "-C", str(dest), "-c", "protocol.file.allow=always", "fetch", "-q",
                            "--depth=1", "--no-tags", folder.as_uri(), commit], check=True)
            return original(*args)
        self.execute = source_check
        self.workspace = self.path / "repository"
        subprocess.run(["git", "init", "-q", "--template=", str(self.workspace)], check=True)
        subprocess.run(["git", "-C", str(self.workspace), "-c", "user.name=Test", "-c", "user.email=test@example.org",
                        "commit", "-qm", "trial", "--allow-empty"], check=True)
        manifest = self.workspace / "sspks-release-assets.json"
        manifest.write_text("[]")
        self.env["SPK_WORKER_RELEASE_ASSETS"] = str(manifest)
        with patch.object(env, "read_lock", return_value=None):
            trial.run(self.task, self.steps, "compile", self.workspace, "a" * 40, self.workspace / "metadata",
                      self.env, 4, self.phases.append, time.monotonic() + 30, self.execute)
