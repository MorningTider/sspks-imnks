"""Offline runner selection and the fixed-script boundary."""
import json
import subprocess
import tempfile
import time
import unittest
from pathlib import Path
from unittest.mock import patch

from sspks.build import sspks_environment as env
from sspks.runtime.sspks_core import DependencyArchiveError

BASE = "sha256:" + "a"*64
OTHER = "sha256:" + "b"*64
GENERATED = "sha256:" + "c"*64


class EnvironmentTest(unittest.TestCase):
    def setUp(self):
        self.work = tempfile.TemporaryDirectory()
        self.addCleanup(self.work.cleanup)
        self.workspace = Path(self.work.name)
        self.task = {"id": "test", "projectId": "app", "environmentPlan": {
            "enabled": True, "revision": 1, "baseImage": BASE, "candidates": [OTHER], "generate": True}}
        self.step = dict(image=BASE, workDirectory="web", command="node build.js", executor="shell",
                         autoToolchain="script", toolchainLock="linux/amd64;bash=5.2.3")
        self.manifest = {"package.json": json.dumps({"engines":{"node":">=28 <29"}})}
        for key, fn in {
            "read_lock":lambda w,t,d,n,e,l: self.manifest.get(n),
            "worker_target_platform":lambda: "linux/amd64",
            "inspect_cached_image":lambda image,**kw: (image,image,"linux/amd64"),
        }.items():
            context = patch.object(env, key, fn)
            context.start()
            self.addCleanup(context.stop)

    def run_plan(self):
        return env.preflight(self.task, [self.step], self.workspace, "1"*40,
                             {}, time.monotonic()+60)[0]

    def test_compatible_environment_trial_and_immutable_input(self):
        with patch.object(env, "probe", side_effect=[
                {"bash":"5.2.3","node":"22.14.0"}, {"bash":"5.2.3","node":"28.1.0"}]), \
                patch.object(env, "trial") as trial:
            result = self.run_plan()
            self.assertEqual(OTHER, result["image"])
            self.assertEqual(BASE, self.step["image"])
            trial.assert_called_once()
            self.assertIn("DIRECT", (self.workspace/"prepare-toolchain.log").read_text())

    def test_buildkit_replacement_retains_reviewed_base_for_dependency_authorization(self):
        self.step.update(executor="buildkit-shell", autoToolchain="buildkit")
        with patch.object(env, "probe", side_effect=[
                {}, {"bash":"5.2.3"}]), patch.object(env, "trial"):
            result = self.run_plan()
            self.assertEqual(OTHER, result["image"])
            self.assertEqual(BASE, result["_preflightBaseImage"])
            self.assertNotIn("_preflightBaseImage", self.step)

    def test_local_go_tool_donor_only_after_proof(self):
        self.step.update(workDirectory=".",command="go build .")
        self.manifest = {"go.mod":"module example.org/f\ngo 1.24\n"}
        with patch.object(env, "probe", side_effect=[
                {"bash":"5.2.3"}, {"go":"1.25.2"}, {"bash":"5.2.3","go":"1.25.2"}]), \
                patch.object(env,"generate",return_value=GENERATED) as generator, patch.object(env,"trial"):
            self.assertEqual(GENERATED, self.run_plan()["image"])
            generator.assert_called_once()
            self.assertIn("COMPOSED", (self.workspace/"prepare-toolchain.log").read_text())

    def test_no_approval_replay_and_wrong_base_never_substitute(self):
        for change in ({"environmentPlan":None},{"replay":True},
                       {"environmentPlan":dict(self.task["environmentPlan"],baseImage=GENERATED)}):
            with self.subTest(change=change), patch.dict(self.task, change), \
                    patch.object(env,"probe",return_value={"bash":"5.2.3","node":"22.1.2"}), \
                    patch.object(env,"generate") as generate:
                with self.assertRaises(DependencyArchiveError):
                    self.run_plan()
                generate.assert_not_called()

    def test_never_accept_hostile_input_wrong_architecture_or_failed_trial(self):
        with patch.object(env,"probe",return_value={"bash":"5.2.3","node":"22.1.2"}), \
                patch.object(env,"generate") as generate:
            self.task["environmentPlan"]["candidates"]=["node:latest"]
            with self.assertRaises(DependencyArchiveError):
                self.run_plan()
            generate.assert_not_called()
        self.task["environmentPlan"]["candidates"]=[OTHER]
        with patch.object(env,"probe",side_effect=[{"bash":"5.2.3","node":"22.1.2"},
                         {"bash":"5.2.3","node":"28.1.0"}]), \
                patch.object(env,"trial",side_effect=DependencyArchiveError("failed")):
            with self.assertRaises(DependencyArchiveError):
                self.run_plan()
            self.assertNotIn("Environment selection:", (self.workspace/"prepare-toolchain.log").read_text())

    def test_missing_locked_version_before_script_and_no_trial_on_correct_pin(self):
        with patch.object(env, "probe",return_value={"bash":"5.1.0","node":"28.0.1"}), \
                patch.object(env, "trial") as trial:
            with self.assertRaises(DependencyArchiveError):
                self.run_plan()
            trial.assert_not_called()
        with patch.object(env,"probe",return_value={"bash":"5.2.3","node":"28.2.1"}), \
                patch.object(env, "generate") as generate:
            self.assertEqual(self.step, self.run_plan())
            generate.assert_not_called()

    def test_transient_control_retry_without_retrying_a_failed_compilation(self):
        with patch.object(env, "probe", side_effect=[
                subprocess.TimeoutExpired(["docker"], 1), {"bash":"5.2.3", "node":"28.3.0"}]) as probe, \
                patch("time.sleep"):
            self.assertEqual(self.step, self.run_plan())
            self.assertEqual(probe.call_count, 2)
            self.assertIn("RETRY", (self.workspace/"prepare-toolchain.log").read_text())
        with patch.object(env, "probe", side_effect=TimeoutError()) as probe, patch("time.sleep"):
            with self.assertRaises(DependencyArchiveError):
                self.run_plan()
            self.assertEqual(probe.call_count, 3)

    def test_different_platform_skipped_and_public_manager_checked_only_after_staging(self):
        def inspect(image, **options):
            return None, image, "linux/arm64" if image == OTHER else "linux/amd64"
        with patch.object(env, "inspect_cached_image", side_effect=inspect), \
                patch.object(env, "probe", return_value={"bash":"5.2.3","node":"22.1.0"}) as probe, \
                patch.object(env, "recover", return_value=False), patch.object(env, "trial") as trial:
            with self.assertRaises(DependencyArchiveError):
                self.run_plan()
            self.assertEqual(probe.call_count, 1)
            trial.assert_not_called()
        self.step.update(autoToolchain="pnpm", toolchainLock="linux/amd64;node=22;pnpm=10;sha512="+"1"*128)
        with patch.object(env, "probe", return_value={"node":"22.5.0"}) as probe:
            self.assertEqual(self.step, self.run_plan())
            self.assertEqual(set(probe.call_args.args[1]), {"node"})

    def test_ranges_including_four_part_immutable_locks(self):
        self.assertTrue(env.matches("22.3.1.4", ["22.3.1.4"]))
        self.assertFalse(env.matches("22.3.1", ["22.3.1.4"]))
        self.assertTrue(env.matches("28.0.1", ["^26.0 || ^28.0", ">=28 <29"]))
        self.assertFalse(env.matches("29.0.0", ["^28.2"]))
        self.assertTrue(env.matches("28.5.2", ["28.x"]))
        self.assertFalse(env.matches("28.5.2", ["~28.4"]))

    def test_probes_and_trials_run_offline_without_host_or_project_input(self):
        responses = [subprocess.CompletedProcess([],0,b"bash GNU bash, version 5.2.3(1)-release\nnode v28.3.2\n"),
                     subprocess.CompletedProcess([],0,b"")]
        self.step.update(command="node build.js --private-data")
        with patch.object(subprocess,"run",side_effect=responses) as run:
            self.assertEqual(self.run_plan(), self.step)
            env.trial(BASE, {"bash", "node"}, {}, time.monotonic()+10)
            for call in run.call_args_list:
                args = call.args[0]
                self.assertTrue({"--network=none","--pull=never","--read-only","--cap-drop=ALL"} <= set(args))
                self.assertNotIn("private-data", str(args))
                self.assertNotIn("--mount", args)
                self.assertNotIn("-v", args)
