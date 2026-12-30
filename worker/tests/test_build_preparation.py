"""Only host preflight evidence can make a failed attempt eligible for recovery."""

import io
import json
from pathlib import Path
import subprocess
import tempfile
import unittest
from unittest.mock import patch

from sspks.build import sspks_steps, sspks_auto_dependencies as dependencies
from sspks.runtime import worker, sspks_core


class BuildPreparationTest(unittest.TestCase):
    def test_http_and_local_workers_declare_input_support_before_claiming_a_job(self):
        with tempfile.TemporaryDirectory() as tmp, patch.object(worker, "worker_schema_version", return_value=worker.BUILDKIT_TOOLS_SCHEMA), \
                patch.object(worker, "worker_capacity", return_value={}), patch.object(worker, "run_image_preparation", return_value=False), \
                patch.object(worker, "request", return_value=None) as request, patch.object(worker.sys, "stdin") as stdin:
            root = Path(tmp)
            stdin.buffer = io.BytesIO()
            worker.run_task("", root, 0)
            self.assertIn("pythonWheels=true", request.call_args.args[2])
            worker.exchange_task(root, root, 0)
            self.assertEqual((root / "python-wheels").read_text(), "1")

    def test_approved_buildkit_header_uses_the_staged_wheel_directory_only(self):
        for index, name in enumerate(("one-tool", "two_tools"), 1):
            command = f"# spk:python-wheels 3.12 {name}==1.0 helper==2.0\nexit 0"
            if index == 2:
                command = "# sspks-cache=project\n" + command
            stage = {"executor": "buildkit-shell", "command": command}
            with tempfile.TemporaryDirectory() as directory:
                root = Path(directory)
                wheels = root / f"stage-{index}-dependencies"
                env = {"SPK_WORKER_CACHE_SCOPE": "project"}
                with patch.object(dependencies, "stage_python_wheels", return_value=wheels) as fetch:
                    sspks_steps.prepare_wheels(stage, root, index, "b"*40, env, 60, root / "test.log")
                    fetch.assert_called_once_with(root, index, stage, "b"*40, env, 60, root / "test.log",
                                                  requirements=[name + "==1.0", "helper==2.0"], python_version="3.12")
                self.assertEqual(env["SPK_WORKER_STAGE_DEPENDENCIES"], str(wheels))
                self.assertEqual(stage["command"], command)

    def test_never_infer_a_wheel_request_from_dockerfile_text_or_override_pins(self):
        declaration = "# spk:python-wheels 3.11 package==2.1"
        with tempfile.TemporaryDirectory() as directory, patch.object(dependencies, "stage_python_wheels") as fetch:
            def prepare(script, env, executor="buildkit-shell"):
                root = Path(directory)
                sspks_steps.prepare_wheels({"executor": executor, "command": script}, root, 1, "a"*40,
                                           env, 60, root / "test.log")
            prepare("RUN pip install package==2.1\n" + declaration, {})
            prepare(declaration, {}, "shell")
            for script, env in ((declaration, {}), (declaration, {"SPK_WORKER_STAGE_DEPENDENCIES":"locked"}),
                                ("# spk:python-wheels 3.12", {}), (declaration + "\n" + declaration, {})):
                with self.assertRaises(sspks_core.DependencyArchiveError):
                    prepare(script, {"SPK_WORKER_CACHE_SCOPE":"x", **env} if script != declaration or env else {})
            fetch.assert_not_called()

    def attempt(self, failure, *, marker=None, second=False):
        def run(task, root, phase, *args, **kwargs):
            if second:
                phase("custom-stage-1")
            step = 2 if second else 1
            phase(f"custom-stage-{step}")
            (root / f"custom-stage-{step}.log").write_text("Cannot connect to the Docker daemon\n")
            if marker:
                (root / f"stage-{step}-image-evidence.preflight").write_text(marker)
            raise failure
        with tempfile.TemporaryDirectory() as folder, patch.object(worker, "build", run):
            root = Path(folder)
            _, result = worker.execute_attempt(root, {"id":"demo","executionBudget":{"buildSeconds":60}},
                                               None, None, lambda:None, 0)
            phase = result["failureStage"]
            trace = result["phaseTrace"]
            self.assertTrue(trace[-2].startswith(phase + ":"))
            outputs = json.loads(sspks_core.stage_log_report(root, trace).read_text())
            self.assertIn("Docker daemon", outputs[phase])
            return phase

    def test_preflight_marker_and_exit_are_both_required_and_never_replay_a_started_step(self):
        for code, category in ((44, "source-archive"), (45,"docker-mount"), (46,"docker-transient"), (47,"resource-exhausted")):
            error = subprocess.CalledProcessError(code, ["build-spk.sh"])
            self.assertEqual(self.attempt(error, marker=str(code)+"\n"), category)
            self.assertEqual(self.attempt(error), "custom-stage-1")
            self.assertEqual(self.attempt(error, marker="999\n"), "custom-stage-1")
        self.assertEqual(self.attempt(subprocess.CalledProcessError(46, ["build-spk.sh"]),
                                      marker="46\n", second=True), "custom-stage-2")
        self.assertEqual(self.attempt(dependencies.DependencyFetchUnavailable("interrupted")), "dependency-transient")
        self.assertEqual(self.attempt(dependencies.DependencyFetchUnavailable("interrupted"), second=True),
                         "custom-stage-2")
        self.assertEqual(self.attempt(dependencies.DependencyAccessError("denied")), "dependency-auth")
        self.assertEqual(self.attempt(dependencies.DependencyIntegrityError("digest")), "dependency-integrity")
        self.assertEqual(self.attempt(dependencies.DependencyNotFound("missing")), "dependency-missing")


class BuilderReadinessTest(unittest.TestCase):
    def test_only_bootstrap_is_retried_and_the_script_runs_at_most_once(self):
        shell = (Path(__file__).parents[1] / "build-application.sh").read_text()
        for mode, expected in (("ready", ["inspect", "inspect", "script"]), ("denied", ["inspect"]),
                               ("slow", ["inspect"] * 3)):
            with self.subTest(mode=mode), tempfile.TemporaryDirectory() as tmp:
                tmp = Path(tmp)
                docker = tmp / "docker"
                docker.write_text("""#!/bin/bash
if [[ "$2" != inspect ]]; then exit 0; fi
echo inspect >> "$TEST/events"
if [[ $MODE == denied ]]; then echo 'x509: certificate rejected' >&2; exit 1; fi
if [[ $MODE == slow || ! -f $TEST/started ]]; then
    touch "$TEST/started"
    echo 'dial tcp 127.0.0.1:1234: connect: connection refused' >&2
    exit 1
fi
""")
                docker.chmod(0o700)
                (tmp/"stage-command").write_text('echo script >> "$TEST/events"\nexit 2\n')
                runner = shell.replace("/stage-command",str(tmp/"stage-command")).replace("/tmp/spk-docker",str(tmp/"config"))
                runner = runner[:runner.index("build_custom() {")] + runner[runner.index("build_custom() {"):].split("\n}\n",1)[0] + "\n}\nbuild_custom\n"
                result = subprocess.run(["bash","-c",runner,"bash","custom","payload","/output"],
                                        env={"PATH":str(tmp)+":/bin:/usr/bin","TEST":str(tmp),"MODE":mode,
                                             "SPK_STAGE_EXECUTOR":"buildkit-shell"},
                                        text=True,capture_output=True,timeout=10)
                self.assertNotEqual(result.returncode, 0)
                self.assertEqual((tmp/"events").read_text().splitlines(), expected, result.stderr)
