"""Only host preflight evidence can make a failed attempt eligible for recovery."""

import errno
import io
import json
import os
from pathlib import Path
import shutil
import subprocess
import tempfile
import unittest
from unittest.mock import patch

from sspks.build import sspks_steps, sspks_auto_dependencies as dependencies
from sspks.runtime import worker, sspks_core, sspks_workspace


class BuildPreparationTest(unittest.TestCase):
    @unittest.skipUnless(shutil.which("node"), "Node.js required to run the bundled header check")
    def test_offline_native_build_only_reuses_exact_node_headers(self):
        script = (Path(__file__).resolve().parents[1] / "build-application.sh").read_text()
        probe = script.split("use_node_headers() {", 1)[1].split("<<'NODE'\n", 1)[1].split("\nNODE", 1)[0]
        probe = "Object.defineProperty(process, 'execPath', {value:process.cwd()+'/bin/node'});\n" + probe
        version = subprocess.check_output(["node", "-p", "process.versions.node"], text=True).strip().split(".")
        with tempfile.TemporaryDirectory() as folder:
            header = Path(folder) / "include/node/node_version.h"
            header.parent.mkdir(parents=True)
            for test, expected in [(version, True), (version[:2] + ["99999"], False), (version[:2], False)]:
                header.write_text("".join(f"#define NODE_{key}_VERSION {v}\n"
                                          for key, v in zip(("MAJOR", "MINOR", "PATCH"), test)))
                result = subprocess.run(["node", "-"], cwd=folder, input=probe, text=True, capture_output=True)
                self.assertEqual(result.returncode == 0, expected, result.stderr)
                self.assertEqual(result.stdout, str(Path(folder).resolve()) if expected else "")

    def test_http_and_local_workers_declare_input_support_before_claiming_a_job(self):
        with tempfile.TemporaryDirectory() as tmp, patch.object(worker, "worker_schema_version", return_value=worker.BUILDKIT_TOOLS_SCHEMA), \
                patch.object(worker, "worker_capacity", return_value={}), patch.object(worker, "run_image_preparation", return_value=False), \
                patch.object(worker, "request", return_value=None) as request, patch.object(worker.sys, "stdin") as stdin:
            root = Path(tmp)
            stdin.buffer = io.BytesIO()
            worker.run_task("", root, 0)
            fields = next(call.args[2] for call in request.call_args_list if call.args[1] == "/claim")
            self.assertIn("pythonWheels=true", fields)
            self.assertIn("executionPermit=true", fields)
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

    def test_negotiated_execution_permit_is_consumed_once_and_lost_response_never_runs_a_command(self):
        identifier = "a"*36
        for negotiated, response, expected in ((True,True,2), (True,False,0), (True,"true",0), (True,OSError(),0),
                                               (False,None,2)):
            job = {"task":{"id":identifier}, "leaseId":"b"*36}
            if negotiated:
                job["executionPermit"] = True
            started = []
            def execute(*args):
                for i in range(2):
                    sspks_core.require_execution_permit()
                    started.append(i)
            with self.subTest(result=response), tempfile.TemporaryDirectory() as tmp, \
                    patch.object(worker, "worker_schema_version", return_value=0), \
                    patch.object(worker, "worker_capacity", return_value={}), \
                    patch.object(worker, "run_image_preparation", return_value=False), \
                    patch.object(worker, "request", side_effect=[job,response]) as request, \
                    patch.object(worker, "run_claimed_task", side_effect=execute):
                worker.run_task("", Path(tmp), 0)
                self.assertEqual(len(started), expected)
                self.assertIsNone(sspks_core.EXECUTION_PERMIT.get())
                self.assertEqual(request.call_count, 2 if negotiated else 1)
                if negotiated:
                    self.assertEqual(request.call_args.args[1], f"/{identifier}/execution-permit")

    def test_execution_reserve_never_weakens_the_worker_or_platform_memory_floor(self):
        for local, policy in ((1024, 2048), (2048, 1024), (0, 2048)):
            with patch.dict(os.environ, SPK_WORKER_MIN_AVAILABLE_MEMORY_BYTES=str(local)), \
                    patch.object(sspks_workspace, "available_memory_bytes", return_value=2047) as measured:
                with self.assertRaises(worker.PreflightFailure) as stopped:
                    sspks_workspace.check_memory_capacity(policy)
                self.assertEqual(stopped.exception.check["minimumAvailableMemoryBytes"], 2048)
                measured.return_value = 2048
                self.assertEqual(sspks_workspace.check_memory_capacity(policy)["availableMemoryBytes"],2048)

    def test_final_capacity_check_never_grants_or_runs_a_low_resource_attempt(self):
        for status, cause in (("DISK_LOW", "disk-full"), ("MEMORY_LOW", "memory-full")):
            failure = worker.PreflightFailure(status, "low")
            with tempfile.TemporaryDirectory() as tmp, patch.object(worker, "request") as request, \
                    patch.object(worker, "check_workspace_capacity", side_effect=failure if status=="DISK_LOW" else None), \
                    patch.object(worker, "check_memory_capacity", side_effect=failure if status=="MEMORY_LOW" else None) as check:
                with self.assertRaises(OSError) as stopped:
                    worker.obtain_execution_permit("", "job", "lease", Path(tmp), 512)
                if status == "MEMORY_LOW":
                    check.assert_called_once_with(512 * 1024**2)
                self.assertEqual(worker.resource_cause(stopped.exception), cause)
                self.assertEqual(self.attempt(stopped.exception), "resource-exhausted")
                request.assert_not_called()

    def test_wrapped_local_write_failure_is_never_a_transport_retry(self):
        error = dependencies.DependencyArchiveError("write failed")
        error.__cause__ = OSError(errno.ENOSPC, "full")
        self.assertEqual(self.attempt(error), "resource-exhausted")
        self.assertEqual(worker.resource_cause(error), "disk-full")
        error.__cause__ = OSError(errno.EIO, "I/O")
        self.assertEqual(self.attempt(error), "custom-stage-1")

    def test_container_termination_needs_host_evidence_not_exit_137_or_script_text(self):
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            error = subprocess.CalledProcessError(1,["build-spk.sh"])
            stage = "custom-stage-1"
            (root / "custom-stage-1.log").write_text("[worker-cause] container-oom")
            marker = root / "stage-1-image-evidence.termination"
            marker.write_text("container-oom\n")
            self.assertIsNone(worker.container_termination(error, root, stage))
            (root / "stage-1-image-evidence").touch()
            self.assertIsNone(worker.container_termination(subprocess.CalledProcessError(137,[]), root, stage))
            for cause in ("container-oom","builder-oom","process-timeout"):
                marker.write_text(cause + "\n")
                self.assertEqual(worker.container_termination(error, root, stage),cause)
            marker.write_text("OOMKilled=false\n")
            self.assertIsNone(worker.container_termination(error, root, stage))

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
