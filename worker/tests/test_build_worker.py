import gzip
import hashlib
import importlib.util
import io
import json
import lzma
import os
import shutil
import struct
import subprocess
import sys
import tarfile
import tempfile
import threading
import time
import unittest
import zlib
from contextlib import contextmanager
from pathlib import Path
from types import SimpleNamespace
from unittest.mock import Mock, patch


from sspks.runtime import sspks_core
from sspks.packaging import sspks_compose
from sspks.build import sspks_dependencies
from sspks.sources import sspks_images
from sspks.packaging import sspks_package
from sspks.build import sspks_script_tools
from sspks.sources import sspks_sources
from sspks.build import sspks_steps
from sspks.runtime import sspks_transport
from sspks.runtime import sspks_workspace

from sspks.runtime import worker


def write_entry(archive, name, content, mode=0o644):
    entry = tarfile.TarInfo(name)
    entry.size = len(content)
    entry.mode = mode
    archive.addfile(entry, io.BytesIO(content))


class DependencyReportsTest(unittest.TestCase):
    def test_attempt_keeps_final_route_summary_on_success_and_failure(self):
        sample = {"origin": "registry.npmjs.org", "source": "@official", "proxy": "@direct",
                  "requests": 2, "successes": 1, "transient": 1, "bytes": 500, "elapsedMillis": 213, "cooling": False}

        @contextmanager
        def bind(policy):
            stats = []
            try:
                yield stats
            finally:
                if policy:
                    stats.append(sample)

        with tempfile.TemporaryDirectory() as root, patch.object(worker.dependency_routes, "bind", bind):
            workspace = Path(root)
            for error, enabled in ((None, True), (ValueError("failed"), True), (None, False)):
                with patch.object(worker, "build", return_value=(None, "1" * 64), side_effect=error):
                    _, result = worker.build_attempt(workspace, {"id": "task", "source": "WORKSPACE"},
                                                     None, None, None, None, None, None, False,
                                                     dependency_sources=enabled)
                self.assertEqual("failureStage" in result, error is not None)
                path = worker.stage_log_report(workspace, result["phaseTrace"])
                outputs = json.loads(path.read_text()) if path else {}
                if enabled:
                    self.assertTrue(outputs["claimed"].startswith("[dependency-summary] "))
                    self.assertEqual([sample], json.loads(outputs["claimed"].split(" ", 1)[1]))
                else:
                    self.assertNotIn("claimed", outputs)


class DockerStorageTest(unittest.TestCase):
    engine = b"10406459-0afb-4275-93d8-f0985ad2b51b"
    summary = (b"Images\t1.45GB\t552MB (38%)\nContainers\t0B\t0B\n"
               b"Local Volumes\t4.7GB\t0B (0%)\nBuild Cache\t2.35MB\t450.5kB\n")

    def test_opt_in_sampling_throttles_and_reports_only_aggregate_fields(self):
        with tempfile.TemporaryDirectory() as directory, patch.dict(os.environ, clear=True), \
                patch.object(subprocess, "run") as cli:
            root = Path(directory)
            self.assertEqual(sspks_workspace.docker_storage(root), {})
            cli.assert_not_called()
            os.environ["SPK_WORKER_DOCKER_USAGE"] = "1"
            cli.side_effect = [SimpleNamespace(stdout=self.engine), SimpleNamespace(stdout=self.summary)] * 2
            check = {"state": "READY", **sspks_workspace.docker_storage(root)}
            expected = {"status": "READY", "engine": hashlib.sha256(self.engine).hexdigest(),
                        "imageBytes": 1450000000, "cacheBytes": 2350000, "reclaimableBytes": 450500}
            self.assertEqual(check["docker"], expected)
            self.assertEqual(cli.call_args_list[0].args[0], ["docker", "info", "--format", "{{.ID}}"])
            self.assertEqual(cli.call_args_list[1].args[0][:4], ["docker", "system", "df", "--format"])
            self.assertTrue(all(call.kwargs["timeout"] <= 4 for call in cli.call_args_list))
            self.assertEqual(sspks_workspace.docker_storage(root), {"docker": {"status": "DEFERRED"}})
            self.assertEqual(cli.call_count, 2)
            os.utime(root / ".docker-usage", (1, 1))
            self.assertEqual(sspks_workspace.docker_storage(root)["docker"], expected)
            self.assertEqual(cli.call_count, 4)
            worker.report_local_preflight(root, check)
            self.assertEqual(json.loads((root / "preflight.json").read_text()), check)
            with patch.object(worker, "request") as request:
                worker.report_http_preflight("test", check)
                self.assertEqual(set(request.call_args.args[2]), {
                    "state=READY", "dockerStatus=READY", "dockerEngine=" + expected["engine"],
                    "dockerImageBytes=1450000000", "dockerCacheBytes=2350000", "dockerReclaimableBytes=450500",
                })

    def test_zero_malformed_and_overlapping_measurements_are_distinct(self):
        self.assertEqual(sspks_workspace._docker_summary("Images\t0B\t0B\nBuild Cache\t0B\t0B\n"),
                         {"imageBytes": 0, "cacheBytes": 0, "reclaimableBytes": 0})
        summary = sspks_workspace._docker_summary("Images\t1TB\t0B\nBuild Cache\t2MB\t3MB (150%)")
        self.assertIsNone(summary["reclaimableBytes"])
        for output in (b"Images\t0B\t0B\n", self.summary + self.summary, self.summary.replace(b"2.35MB", b"-1B"),
                       self.summary.replace(b"2.35MB", b"1EB"), b"untrusted input"):
            with self.subTest(output=output), tempfile.TemporaryDirectory() as directory, \
                    patch.dict(os.environ, SPK_WORKER_DOCKER_USAGE="1"), \
                    patch.object(subprocess, "run", side_effect=[
                        SimpleNamespace(stdout=self.engine), SimpleNamespace(stdout=output)]):
                self.assertEqual(sspks_workspace.docker_storage(Path(directory)),
                                 {"docker": {"status": "UNSUPPORTED"}})

    def test_docker_timeout_does_not_block_a_build_or_leak_error_text(self):
        for failure, status in [(subprocess.TimeoutExpired("private", 4), "TIMEOUT"),
                                (subprocess.CalledProcessError(1, "private"), "UNAVAILABLE")]:
            with self.subTest(status=status), tempfile.TemporaryDirectory() as directory, \
                    patch.dict(os.environ, SPK_WORKER_DOCKER_USAGE="1"), \
                    patch.object(sspks_workspace, "worker_state", return_value=(Path(directory), "test")), \
                    patch.object(sspks_workspace, "check_build_environment"), \
                    patch.object(sspks_workspace, "remove_interrupted_work"), \
                    patch.object(sspks_workspace, "check_workspace_capacity", return_value=(100, 1)), \
                    patch.object(sspks_workspace, "check_memory_capacity", return_value={}), \
                    patch.object(subprocess, "run", side_effect=failure):
                run, report = Mock(), Mock()
                sspks_workspace.in_worker_workspace(run, report)
                run.assert_called_once()
                report.assert_called_once_with({"state": "READY", "freeBytes": 100, "minimumFreeBytes": 1,
                                                "docker": {"status": status}})


class ApplicationInputsTest(unittest.TestCase):
    def test_stages_only_the_fixed_manifest_and_package_version(self):
        with tempfile.TemporaryDirectory() as folder:
            workspace = Path(folder)
            asset = {"name": "release.spk", "size": 42, "digest": "sha256:" + "a" * 64}
            env = {}
            worker.prepare_application_inputs({"releaseAssets": [asset]}, workspace, env, "3.13.0-10101")
            self.assertEqual("3.13.0-10101", env["SPK_WORKER_PACKAGE_VERSION"])
            manifest = Path(env["SPK_WORKER_RELEASE_ASSETS"])
            self.assertEqual([asset], json.loads(manifest.read_text()))
            self.assertEqual(0o444, manifest.stat().st_mode & 0o777)
            self.assertEqual(2, len(env))

    def test_rejects_unexpected_asset_fields_and_malformed_versions(self):
        with tempfile.TemporaryDirectory() as folder:
            asset = {"name": "release.spk", "size": 42, "digest": "sha256:" + "a" * 64}
            for extra in ({"token": "secret"}, {"name": "../bad"}, {"digest": "unknown"}, {"size": -1}):
                with self.assertRaises(ValueError):
                    worker.prepare_application_inputs({"releaseAssets": [{**asset, **extra}]}, Path(folder), {}, None)
            with self.assertRaises(ValueError):
                worker.prepare_application_inputs({}, Path(folder), {}, "1.0-2\nextra")
            self.assertEqual([], list(Path(folder).iterdir()))


class ContainerRecipeTest(unittest.TestCase):
    def test_cache_is_opt_in_scoped_and_last_good_survives_invalid_export(self):
        with tempfile.TemporaryDirectory() as folder:
            work = Path(folder) / "attempt-1"
            work.mkdir()
            env = {"SPK_WORKER_CACHE_SCOPE": "project-a/revision-1"}
            step = {"executor": "buildkit-shell", "command": "docker buildx build ."}
            self.assertIsNone(sspks_steps.prepare_layer_cache(step, work, env, 1))
            step["command"] = "# sspks-cache=project\n" + step["command"]
            cache = sspks_steps.prepare_layer_cache(step, work, env, 1)
            self.assertNotIn("SPK_LAYER_IMPORT", env)
            slot = cache[0] / "1"
            slot.mkdir()
            (slot / "index.json").write_text('{"schemaVersion":2,"manifests":[{}]}')
            sspks_steps.promote_layer_cache(cache)
            for index, identity in enumerate(["project-b/revision-1", "project-a/revision-2", "project-a/revision-1"], 2):
                target = {"SPK_WORKER_CACHE_SCOPE": identity}
                export = sspks_steps.prepare_layer_cache(step, work, target, index)
                self.assertEqual("SPK_LAYER_IMPORT" in target, identity == env["SPK_WORKER_CACHE_SCOPE"])
                (export[0] / "1").symlink_to(cache[1])
                sspks_steps.promote_layer_cache(export)
                self.assertTrue((cache[1] / "1/index.json").is_file())
            with patch.dict(os.environ, {"SPK_WORKER_LAYER_CACHE_MIB":"0"}):
                self.assertIsNone(sspks_steps.prepare_layer_cache(step, work, env, 5))
            sspks_steps.prune_layer_cache(cache[1].parent, 0)
            self.assertFalse(cache[1].exists())

    def test_cache_ttl_and_budget_preserve_unrelated_data(self):
        with tempfile.TemporaryDirectory() as folder:
            root = Path(folder)
            for key, age in (("a"*64, 8*86400), ("b"*64, 10), ("c"*64, 1), ("unrelated", 8*86400)):
                item = root / key
                item.mkdir()
                (item / "data").write_bytes(b"123")
                os.utime(item, (time.time()-age, time.time()-age))
            sspks_steps.prune_layer_cache(root, 3)
            self.assertEqual({item.name for item in root.iterdir()}, {"c"*64, "unrelated"})

    def test_preload_rejects_tag_replacement_missing_image_and_other_projects(self):
        with tempfile.TemporaryDirectory() as folder:
            manifest = Path(folder) / "compose.yaml"
            archive = Path(folder) / "image.tar.gz"
            scope, commit = "a"*16, "b"*40
            tag = sspks_compose.image_tag(scope, "web", commit)
            manifest.write_text(json.dumps({"services": {"web": {"image":tag,"pull_policy":"never"}}}))
            with self.assertRaises(ValueError):
                sspks_compose.verify_bundle(manifest,archive,scope,commit)
            blob = "blobs/sha256/" + "c"*64
            for image in (tag,"unrelated:latest"):
                with tarfile.open(archive, "w:gz") as output:
                    write_entry(output,blob,b'{"os":"linux","architecture":"amd64"}')
                    write_entry(output,"manifest.json",json.dumps([{"Config":blob,"Layers":[],"RepoTags":[image]}]).encode())
                if image == tag:
                    sspks_compose.verify_bundle(manifest,archive,scope,commit)
                else:
                    with self.assertRaises(ValueError):
                        sspks_compose.verify_bundle(manifest,archive,scope,commit)
                with self.assertRaises(ValueError):
                    sspks_compose.verify_bundle(manifest,archive,"e"*16,commit)

    def test_compose_preserves_image_only_and_rejects_unprepared_build(self):
        for raw in ('services:\n  app:\n    build: .\n','{"services":{"app":{"build":"."}}}', 'services:\n  app:\n    image: example:1\n'):
            with tempfile.TemporaryDirectory() as folder:
                payload = Path(folder) / "payload"
                payload.mkdir()
                (payload / "compose.yml").write_text(raw)
                (Path(folder)/"INFO").write_text('package="sample"\n')
                if "build" in raw:
                    with self.assertRaises(ValueError):
                        sspks_package.configure_compose_project(payload, Path(folder), "compose.yml", {})
                else:
                    sspks_package.configure_compose_project(payload, Path(folder), "compose.yml", {})
                    resource=json.loads((Path(folder)/"conf/resource").read_text())["docker-project"]
                    self.assertNotIn("preload-image",resource)
                    self.assertEqual((payload/"compose/compose.yaml").read_text(),raw)

    def test_changed_manifest_does_not_start_a_build(self):
        with tempfile.TemporaryDirectory() as folder, patch("sspks.packaging.sspks_compose.subprocess.run") as invoked:
            manifest = Path(folder)/"compose.yaml"
            manifest.write_text("services: {}")
            with patch("sspks.packaging.sspks_compose.local_path", return_value=manifest):
                with self.assertRaisesRegex(ValueError, "changed"):
                    sspks_compose.build_bundle("compose.yaml","0"*64)
            invoked.assert_not_called()


class ExecutionContractTest(unittest.TestCase):
    def test_capacity_is_anonymous_and_distinguishes_verified_buildkit(self):
        with patch.dict(os.environ, {"SPK_BUILD_TIMEOUT_SECONDS": "1800", "SPK_BUILDKIT_SNAPSHOTTER": "overlayfs",
                                     "SPK_BUILDKIT_CLIENT_MEMORY_GIB": "2", "SPK_BUILDKIT_NETWORK": "isolated-name"}):
            details = worker.worker_capacity(20)
            self.assertEqual(details["snapshotter"], "overlayfs")
            self.assertTrue(details["controlledNetwork"])
            self.assertEqual(details["clientLimit"], 2)
            self.assertEqual(details["buildLimit"], 1800)
            self.assertNotIn("isolated-name", str(details))
            self.assertEqual(details, worker.worker_capacity(18))
            self.assertEqual(details, worker.worker_capacity(16))
            self.assertNotIn("snapshotter", worker.worker_capacity(19))
            self.assertNotIn("snapshotter", worker.worker_capacity(15))

    def test_resource_and_time_limits_are_never_increased(self):
        with patch.dict(os.environ, {"SPK_BUILD_TIMEOUT_SECONDS": "1800", "SPK_BUILDKIT_CLIENT_MEMORY_GIB": "2",
                                     "SPK_BUILDKIT_MEMORY_GIB": "6"}):
            self.assertEqual(sspks_core.execution_budget({})["buildSeconds"], 1800)
            self.assertEqual(sspks_core.execution_budget({"executionBudget": {"clientGiB": 2}})["clientGiB"], 2)
            for values in [{"buildSeconds":1801}, {"builderGiB":7}, {"clientGiB":3}, {"builderPids":513},
                           {"builderCpus":True}, {"containerPids":0}]:
                with self.assertRaises(ValueError):
                    sspks_core.execution_budget({"executionBudget":values})

    def test_only_identified_connection_failures_are_retried(self):
        for message, stage in [(b"curl 56", "source-transient"), (b"authentication failed", "source-auth"),
                               (b"unknown ref", "fetch-source"), (None, "fetch-source")]:
            failure = subprocess.CalledProcessError(128, ["git"], output=message)
            self.assertEqual(sspks_sources.source_failure(failure), stage)

    def test_disconnect_revocation_and_successful_recovery(self):
        for errors, expected in [
            ([OSError()] * 8, True),
            ([OSError()]*3 + [None] + [OSError()]*4, False),
            ([sspks_transport.WorkerApiError(409, "0040003")], True),
        ]:
            shutdown, cancelled = Mock(), threading.Event()
            shutdown.wait.side_effect = [False]*len(errors) + [True]
            with patch.object(sspks_transport, "request", side_effect=errors), patch.object(
                    time, "monotonic", side_effect=range(0, 150, 10)):
                sspks_transport.send_heartbeats("", "fixture", "lease", shutdown, cancelled, ["claimed", b""])
            self.assertEqual(cancelled.is_set(), expected)

    def test_only_changed_logs_send_fast_heartbeats(self):
        shutdown = Mock()
        shutdown.wait.side_effect = [False] * 6 + [True]
        progress = ["claimed", b"initial"]
        with patch.object(time, "monotonic", side_effect=[0, 2, 4, 6, 8, 10, 12]), \
                patch.object(sspks_transport, "request") as post:
            sspks_transport.send_heartbeats("", "fixture", "lease", shutdown, threading.Event(), progress)
            self.assertEqual(post.call_count, 2)

    def test_attempt_budget_cancels_only_the_current_attempt(self):
        token = sspks_core.ATTEMPT_DEADLINE.set(time.monotonic()-1)
        try:
            with self.assertRaises(TimeoutError):
                sspks_core.require_active_attempt()
        finally:
            sspks_core.ATTEMPT_DEADLINE.reset(token)
        sspks_core.require_active_attempt()


class BuildKitCapabilityTest(unittest.TestCase):
    def test_schema_requires_enabled_and_verified_builder(self):
        with patch.object(worker, "supports_pipeline", return_value=True), patch.object(
                importlib.util, "find_spec", return_value=object()), patch.dict(os.environ, {}, clear=True), patch.object(
                subprocess, "run") as probe:
            self.assertEqual(worker.worker_schema_version(), 19)
            probe.assert_not_called()
            os.environ["SPK_BUILDKIT_IMAGE"] = "sha256:" + "a" * 64
            probe.return_value.returncode = 1
            self.assertEqual(worker.worker_schema_version(), 19)
            probe.return_value.returncode = 0
            self.assertEqual(worker.worker_schema_version(), 20)
            probe.side_effect = subprocess.TimeoutExpired("docker", 8)
            self.assertEqual(worker.worker_schema_version(), 19)


class ScriptClientTest(unittest.TestCase):
    image = "sha256:" + "d" * 64

    def setUp(self):
        env = patch.dict(os.environ, SPK_WORKER_TARGET_PLATFORM="linux/amd64", SPK_TOOLCHAIN_PUBLIC_ENABLED="false")
        env.start()
        self.addCleanup(env.stop)

    def test_locked_application_steps_keep_their_command_and_verified_inputs(self):
        versions = {"bash": "5.2.1", "git": "2.49.0", "python": "3.12.10",
                    "docker": "28.0.1", "buildx": "0.21.1"}
        task = dict(image=self.image, commitSha="b"*40, projectId="project",
                    repository="https://example.org/group/app", pipelineRevisionId="revision")
        for schema, executor in ((19, "shell"), (20, "buildkit-shell")):
            with self.subTest(executor=executor), tempfile.TemporaryDirectory() as folder:
                root = Path(folder) / "work"
                root.mkdir()
                stage = dict(image=self.image, stepKey="app", executor=executor, inputSteps=[],
                             workDirectory=".", artifactPath="dist", command="# sspks-cache=project\npython3 app.py")
                if schema == 19:
                    stage.update(dependencyArchiveSha256="e"*64)
                tools = {k: versions[k] for k in sspks_script_tools.required_tools(stage)}
                with patch.object(sspks_script_tools, "measure", return_value=tools):
                    stage.update(sspks_script_tools.plan([stage])[0])
                pipeline = dict(id="revision", schemaVersion=schema, packageStep="app", image=self.image,
                                stages=[stage], template=executor)
                events = []

                def container(command, env, *args):
                    self.assertEqual(Path(env["SPK_WORKER_STAGE_COMMAND"]).read_text(), stage["command"])
                    self.assertEqual(env["SPK_WORKER_TOOLCHAIN"], stage["toolchainLock"])
                    self.assertEqual(env["SPK_WORKER_SCRIPT_TOOLS"], "1")
                    if schema == 19:
                        self.assertEqual(env["SPK_WORKER_STAGE_DEPENDENCIES"], str(root / "inputs"))
                    else:
                        self.assertIn("SPK_LAYER_EXPORT", env)
                    Path(env["SPK_WORKER_IMAGE_EVIDENCE"]).write_text(self.image)
                    with tarfile.open(command[4], "w") as archive:
                        archive.addfile(tarfile.TarInfo("dist"))

                # Pin the tree before the worker snapshots task fields.
                subprocess.run(["git", "init", "-q"], cwd=root, check=True)
                task["commitSha"] = subprocess.check_output(["git", "write-tree"], cwd=root, text=True).strip()
                with patch.object(worker, "fetch_pinned_source") as fetch, patch.object(
                        sspks_steps, "inspect_cached_image", return_value=(True, self.image, "linux/amd64")
                ) as inspect, patch("sspks.build.sspks_environment.inspect_cached_image", return_value=inspect.return_value
                ) as checked, patch("sspks.build.sspks_environment.probe", return_value=tools
                ) as probe, patch.object(sspks_steps, "stage_dependency_directory", return_value=root / "inputs"
                ) as mount, patch.object(sspks_steps, "run_build_command", side_effect=container), patch(
                        "sspks.build.sspks_toolchain.prepare_image") as pull, patch("sspks.build.sspks_toolchain.stage_auto_dependencies") as deps:
                    archive, _ = worker.build(task, root, events.append, 0, pipeline, application_only=True)
                self.assertEqual(fetch.call_args.kwargs["require_git_checkout"], schema == 20)
                inspect.assert_called_once()
                checked.assert_called_once()
                probe.assert_called_once()
                self.assertEqual(mount.call_count, int(schema == 19))
                pull.assert_not_called()
                deps.assert_not_called()
                self.assertTrue(archive.is_file())
                self.assertEqual(events, ["prepare-toolchain", "custom-stage-1", "archive-application"])

    def test_new_schema_rejects_public_tools_unlocked_steps_and_buildkit_mismatch(self):
        task = dict(image=self.image, commitSha="a"*40, pipelineRevisionId="revision")
        valid = dict(image=self.image, stepKey="app", executor="shell", command="true", autoToolchain="script",
                     toolchainLock="linux/amd64;bash=5")
        for schema, stage in ((19, dict(valid, autoToolchain="go")), (19, dict(valid, executor="buildkit-shell")),
                              (20, valid), (17, valid), (4, valid), (19, dict(valid, autoToolchain="", toolchainLock=""))):
            with self.subTest(schema=schema), tempfile.TemporaryDirectory() as folder, patch.object(
                    worker, "fetch_pinned_source"), patch.object(worker, "run_pipeline_steps") as run, patch(
                    "sspks.build.sspks_toolchain.prepare_image") as pull:
                pipeline = dict(id="revision", schemaVersion=schema, packageStep="app", image=self.image,
                                stages=[stage], template=stage["executor"])
                with self.assertRaises(ValueError):
                    worker.build(task, Path(folder), lambda _: None, 0, pipeline, application_only=True)
                run.assert_not_called()
                pull.assert_not_called()


class SourceTransportTest(unittest.TestCase):
    def test_public_fetch_retries_interrupted_transfers_under_the_same_deadline(self):
        command = ["git", "fetch", "https://example.test/org/repo", "a" * 40]
        log = Path("fetch-source.log")
        stalled = subprocess.CalledProcessError(128, command, output=b"Operation too slow.")
        disconnected = subprocess.CalledProcessError(128, command, output=b"Empty reply from server")
        with patch.object(sspks_sources, "run_build_command", side_effect=[stalled, disconnected, None]) as run, patch.object(
                time, "monotonic", side_effect=[100, 101, 114, 115, 130, 131]):
            sspks_sources.fetch_public_git(command, {}, 3, log)

        self.assertEqual([call.kwargs["timeout"] for call in run.call_args_list], [599, 585, 569])
        self.assertEqual([call.args[0] for call in run.call_args_list], [command, command, command])

    def test_private_transport_classifies_without_exposing_command_output(self):
        for message, stage, count in [
            ("curl 56", "source-transient", 2),
            ("Authentication failed curl 56", "source-auth", 1),
            ("The requested URL returned error: 407", "source-auth", 1),
            ("certificate verify failed", "fetch-source", 1),
            ("unknown", "fetch-source", 1),
        ]:
            with self.subTest(stage=stage), tempfile.TemporaryDirectory() as directory, \
                    tempfile.TemporaryFile() as lock, patch.object(
                        sys, "stdout", io.TextIOWrapper(io.BytesIO(), encoding="utf8")) as stdout, \
                    patch.object(sspks_core, "record_build_output") as stream:
                log = Path(directory) / "fetch-source.log"
                env = dict(os.environ, DETAIL="do-not-record " + message)
                cmd = [sys.executable, "-c", "import os, sys; print(os.environ['DETAIL']); sys.exit(128)"]
                with self.assertRaises(subprocess.CalledProcessError) as caught:
                    sspks_sources.fetch_public_git(cmd, env, lock.fileno(), log, 20, 2, private=True)
                self.assertEqual(caught.exception.output, stage.encode())
                self.assertEqual(log.read_text().count(stage), count)
                self.assertNotIn(b"do-not-record", log.read_bytes()+stdout.buffer.getvalue())
                stream.assert_not_called()

    def test_public_fetch_does_not_retry_a_missing_repository(self):
        command = ["git", "fetch"]
        missing = subprocess.CalledProcessError(128, command, output=b"repository not found")
        with patch.object(sspks_sources, "run_build_command", side_effect=missing) as run:
            with self.assertRaises(subprocess.CalledProcessError):
                sspks_sources.fetch_public_git(command, {}, 3, Path("fetch-source.log"))
        self.assertEqual(run.call_count, 1)

    def test_public_fetch_retries_interrupted_tls_and_tcp_connections(self):
        command = ["git", "fetch"]
        for message in (b"GnuTLS recv error (-110): The TLS connection was non-properly terminated.",
                        b"Failed to connect to github.com port 443 after 133937 ms: Could not connect to server"):
            with self.subTest(message=message), patch.object(sspks_sources, "run_build_command", side_effect=[
                    subprocess.CalledProcessError(128, command, output=message), None]) as run:
                sspks_sources.fetch_public_git(command, {}, 3, Path("fetch-source.log"))
                self.assertEqual(run.call_count, 2)

    def test_worker_stops_before_retrying_a_revoked_lease(self):
        command = ["git", "fetch"]
        cancelled = threading.Event()

        def revoke(*args, **kwargs):
            cancelled.set()
            raise subprocess.CalledProcessError(128, command, output=b"curl 56 Read failure")

        state = sspks_core.BUILD_CANCELLED.set(cancelled)
        try:
            with patch.object(sspks_sources, "run_build_command", side_effect=revoke) as run:
                with self.assertRaises(sspks_core.BuildLeaseRevoked):
                    sspks_sources.fetch_public_git(command, {}, 3, Path("fetch-source.log"))
                self.assertEqual(run.call_count, 1)
        finally:
            sspks_core.BUILD_CANCELLED.reset(state)

    def test_command_error_only_reports_output_from_the_current_attempt(self):
        command = [sys.executable, "-c", "import sys; print('repository not found'); sys.exit(128)"]
        with tempfile.TemporaryDirectory() as directory, tempfile.TemporaryFile() as lock:
            log = Path(directory) / "fetch-source.log"
            log.write_bytes(b"Operation too slow.\n")
            with patch.object(sys, "stdout", SimpleNamespace(buffer=io.BytesIO())):
                with self.assertRaises(subprocess.CalledProcessError) as caught:
                    sspks_core.run_build_command(command, os.environ, lock.fileno(), log, timeout=10)
            self.assertEqual(caught.exception.output, b"repository not found\n")
            self.assertEqual(log.read_bytes(), b"Operation too slow.\nrepository not found\n")

    def test_worker_uses_the_source_archive_after_public_github_transport_failure(self):
        commit = "a" * 40
        task = {"repository": "https://github.com/example/repo.git", "commitSha": commit}
        failure = subprocess.TimeoutExpired(["git", "fetch"], 90)
        with tempfile.TemporaryDirectory() as directory, patch.dict(os.environ, {}, clear=True), patch.object(
                subprocess, "run"), patch.object(sspks_sources, "fetch_public_git", side_effect=failure), patch.object(
                sspks_sources, "prepare_github_source") as prepare:
            workspace = Path(directory)
            environment = {}
            sspks_sources.fetch_pinned_source(task, workspace, environment, 5, None)
            prepare.assert_called_once_with("example", "repo", commit, workspace, environment, 5,
                                            sspks_core.SOURCE_ARCHIVE_TIMEOUT,
                                            max_attempts=sspks_core.SOURCE_FETCH_ATTEMPTS, backoff="exponential")

            prepare.reset_mock()
            with self.assertRaises(subprocess.TimeoutExpired):
                sspks_sources.fetch_pinned_source(task, workspace, environment, 5, None, require_git_checkout=True)
            prepare.assert_not_called()

            task["gitFetchSettings"] = {"timeoutSeconds": 320, "lowSpeedSeconds": 42,
                                        "maxAttempts": 2, "archiveFallback": False,
                                        "archiveTimeoutSeconds": 78}
            with patch.object(sspks_sources, "fetch_public_git", side_effect=failure) as direct:
                with self.assertRaises(subprocess.TimeoutExpired):
                    sspks_sources.fetch_pinned_source(task, workspace, environment, 5, None)
                self.assertIn("http.lowSpeedTime=42", direct.call_args.args[0])
                self.assertEqual(direct.call_args.args[-2:], (320, 2))
            prepare.assert_not_called()
            task["repository"] = "https://git.example.test/example/repo"
            prepare.reset_mock()
            with self.assertRaises(subprocess.TimeoutExpired):
                sspks_sources.fetch_pinned_source(task, workspace, environment, 5, None)
            prepare.assert_not_called()


class SourceArchiveTest(unittest.TestCase):
    def setUp(self):
        temporary = tempfile.TemporaryDirectory()
        self.addCleanup(temporary.cleanup)
        root = Path(temporary.name).resolve()
        self.workspace = root / "worker"
        fixture = root / "upstream"
        self.environment = {
            "PATH": os.environ["PATH"], "GIT_CONFIG_GLOBAL": "/dev/null", "GIT_CONFIG_NOSYSTEM": "1",
        }
        self.git(["init", "--quiet", "--template=", str(fixture)])
        self.git(["init", "--quiet", "--template=", str(self.workspace)])
        (fixture / "scripts").mkdir()
        (fixture / "scripts" / "test.sh").write_text("#!/bin/sh\nexit 0\n", encoding="utf-8")
        (fixture / "scripts" / "test.sh").chmod(0o755)
        (fixture / "test-link").symlink_to("scripts/test.sh")
        self.git(["-C", str(fixture), "add", "."])
        self.tree = self.git(["-C", str(fixture), "write-tree"]).decode().strip()
        self.archive = self.git(["-C", str(fixture), "archive", "--format=tar.gz",
                                 "--prefix=repo-fixture/", self.tree])
        self.commit = "a" * 40

    def git(self, arguments):
        return subprocess.check_output(["git", *arguments], env=self.environment, timeout=10)

    def prepare(self, archive):
        def read(host, path, target, limit, deadline):
            if host == "api.github.com":
                self.assertEqual(path, f"/repos/example/repo/git/commits/{self.commit}")
                data = json.dumps({"sha": self.commit, "tree": {"sha": self.tree},
                                   "committer": {"date": "2026-12-07T00:00:00Z"}}).encode()
            else:
                self.assertEqual(host, "codeload.github.com")
                self.assertEqual(path, f"/example/repo/tar.gz/{self.commit}")
                data = archive
            target.write(data)

        with tempfile.TemporaryFile() as lock, patch.object(sspks_sources, "read_github_source", side_effect=read):
            sspks_sources.prepare_github_source("example", "repo", self.commit, self.workspace,
                                         self.environment, lock.fileno())

    def response(self, payload, status=200, missing=0):
        response = Mock(status=status, length=missing)
        response.getheader.return_value = "identity"
        response.read1.side_effect = [payload, b""]
        response.__enter__ = Mock(return_value=response)
        response.__exit__ = Mock(return_value=False)
        return response

    def test_github_metadata_and_archive_retries_discard_truncated_transfers(self):
        data = json.dumps({"sha": self.commit, "tree": {"sha": self.tree},
                           "committer": {"date": "2026-12-07T00:00:00Z"}}).encode()
        with tempfile.TemporaryFile() as lock, patch.object(sspks_sources, "approved_proxy", return_value=None), \
                patch.object(sspks_sources.http.client, "HTTPSConnection") as client, \
                patch.object(sspks_sources, "wait_git_retry") as wait:
            client.return_value.getresponse.side_effect = [
                self.response(b"", 503), self.response(data),
                self.response(b"bad" * len(self.archive), missing=10), self.response(self.archive),
            ]
            sspks_sources.prepare_github_source("other", "repo", self.commit, self.workspace, self.environment,
                                                lock.fileno(), max_attempts=2)
        self.assertEqual(wait.call_count, 2)
        self.assertEqual([call.args[0] for call in client.call_args_list],
                         ["api.github.com"] * 2 + ["codeload.github.com"] * 2)
        self.assertEqual(self.environment["SPK_WORKER_VERIFIED_TREE"], self.tree)
        self.assertIn("HTTP 503", (self.workspace / "fetch-source.log").read_text())

    def test_retry_uses_the_same_approved_github_proxy_and_stops_on_tls_rejection(self):
        with patch.object(sspks_sources, "approved_proxy", return_value="http://approved.invalid:3128"), \
                patch.object(sspks_sources.http.client, "HTTPSConnection") as client, \
                patch.object(sspks_sources, "wait_git_retry"):
            client.return_value.getresponse.side_effect = [
                sspks_sources.http.client.IncompleteRead(b"x"), sspks_sources.ssl.SSLCertVerificationError(),
            ]
            with self.assertRaises(sspks_sources.ssl.SSLCertVerificationError):
                sspks_sources.prepare_github_source("other", "repo", self.commit, self.workspace, self.environment, 0)
            self.assertEqual([call.args for call in client.call_args_list], [("approved.invalid", 3128)] * 2)
            self.assertEqual([call.args for call in client.return_value.set_tunnel.call_args_list],
                             [("api.github.com", 443)] * 2)
        self.assertNotIn("approved.invalid", (self.workspace / "fetch-source.log").read_text())

    def test_archive_preserves_transient_failure_if_backoff_exceeds_time_left(self):
        with patch.object(sspks_sources, "read_github_source", side_effect=TimeoutError()) as read, \
                patch.object(sspks_sources, "wait_git_retry") as wait, patch.object(time, "monotonic", return_value=0):
            with self.assertRaises(TimeoutError):
                sspks_sources.prepare_github_source("other", "repo", self.commit, self.workspace,
                                                    self.environment, 0, timeout=2, max_attempts=4)
            self.assertEqual(read.call_count, 2)
            self.assertEqual(wait.call_count, 1)

    def test_archive_retries_are_bounded_and_fail_closed(self):
        for status, count, stage in ((403, 1, "source-auth"), (302, 1, "fetch-source"),
                                     (404, 1, "fetch-source"), (502, 2, "source-transient")):
            with self.subTest(status=status), patch.object(sspks_sources, "approved_proxy", return_value=None), \
                    patch.object(sspks_sources.http.client, "HTTPSConnection") as client, \
                    patch.object(sspks_sources, "wait_git_retry"):
                client.return_value.getresponse.side_effect = lambda: self.response(b"secret", status)
                with self.assertRaises((ValueError, ConnectionError)) as caught:
                    sspks_sources.prepare_github_source("other", "repo", self.commit, self.workspace,
                                                        self.environment, 0, max_attempts=2)
                self.assertEqual(sspks_sources.source_failure(caught.exception), stage)
                self.assertEqual(client.call_count, count)
                self.assertNotIn("SPK_WORKER_VERIFIED_TREE", self.environment)
                self.assertNotIn("secret", (self.workspace / "fetch-source.log").read_text())

    def test_archive_interruption_cannot_retry_after_lease_revocation(self):
        cancelled = threading.Event()
        state = sspks_core.BUILD_CANCELLED.set(cancelled)
        self.addCleanup(sspks_core.BUILD_CANCELLED.reset, state)

        def disconnect(*args):
            cancelled.set()
            raise ConnectionResetError("do-not-record")

        with patch.object(sspks_sources, "read_github_source", side_effect=disconnect) as read, \
                self.assertRaises(sspks_core.BuildLeaseRevoked):
            sspks_sources.prepare_github_source("other", "repo", self.commit, self.workspace, self.environment, 0)
        self.assertEqual(read.call_count, 1)
        self.assertNotIn("do-not-record", (self.workspace / "fetch-source.log").read_text())

    def test_runtime_preflight_does_not_downgrade_unavailable_archive(self):
        git = self.workspace / "git"
        git.write_text("#!/bin/sh\nexit 1\n")
        git.chmod(0o700)
        env = {**self.environment, "PATH": str(self.workspace) + os.pathsep + self.environment["PATH"]}
        env["SPK_WORKER_IMAGE_EVIDENCE"] = str(self.workspace / "stage-1-image-evidence")
        script = Path(__file__).resolve().parents[1] / "build-spk.sh"
        result = subprocess.run(["bash", str(script), "--check-runtime"], env=env, capture_output=True, text=True)
        self.assertEqual(result.returncode, 44)
        self.assertIn("Git archive", result.stderr)
        self.assertEqual((self.workspace / "stage-1-image-evidence.preflight").read_text(), "44\n")

    def test_rejects_invalid_commit_date_before_export(self):
        with self.assertRaisesRegex(sspks_sources.SourceIntegrityError, "invalid commit date"):
            sspks_sources.verify_source_tree(io.BytesIO(self.archive), self.commit, self.tree, "2026-13-01T00:00:00Z",
                                             self.workspace, self.environment, 0, time.monotonic() + 15)
        self.assertNotIn("SPK_WORKER_VERIFIED_TREE", self.environment)

    def test_imports_only_the_verified_git_tree_and_keeps_file_modes(self):
        self.prepare(self.archive)
        self.assertEqual(self.environment["SPK_WORKER_VERIFIED_TREE"], self.tree)
        self.assertEqual(self.environment["SPK_WORKER_VERIFIED_MTIME"], "2026-12-07T00:00:00Z")
        # Exercise the actual Worker path even when the host Git predates --mtime.
        for legacy in (False, True):
            with self.subTest(legacy=legacy), tempfile.TemporaryDirectory() as tmp:
                root = Path(tmp)
                env = {**self.environment, "SPK_HOST_PYTHON": sys.executable}
                if legacy:
                    git = root / "git"
                    git.write_text("""#!/bin/sh
case "$*" in
    "archive -h") echo 'git archive --format'; exit 129 ;;
    *--mtime*) exit 99 ;;
esac
exec "$REAL_GIT" "$@"
""")
                    git.chmod(0o700)
                    env.update(REAL_GIT=shutil.which("git"), PATH=str(root) + os.pathsep + env["PATH"])
                worker_dir = Path(__file__).resolve().parents[1]
                check = subprocess.run(["bash", str(worker_dir / "build-spk.sh"), "--check-runtime"],
                                       env=env, capture_output=True, check=True, text=True)
                self.assertIn("Git archive", check.stdout)
                destination = root / "source tree"
                destination.mkdir()
                outside = root / "not-in-tree"
                outside.touch()
                original_mtime = outside.stat().st_mtime_ns
                (destination / "outside-link").symlink_to(outside)
                result = subprocess.run(["bash", "-euo", "pipefail", "-c",
                                         'source "$1"; export_verified_tree "$2" "$3" "$4" "$5"', "test",
                                         str(worker_dir / "sspks/build/sspks_inputs.sh"), str(self.workspace),
                                         self.tree, env["SPK_WORKER_VERIFIED_MTIME"], str(destination)],
                                        env=env, capture_output=True, text=True)
                self.assertEqual(result.returncode, 0, result.stderr)
                script = destination / "scripts/test.sh"
                self.assertEqual(script.stat().st_mode & 0o111, 0o111)
                self.assertEqual(script.stat().st_mtime, 1796601600)
                self.assertEqual(script.parent.stat().st_mtime, 1796601600)
                self.assertEqual(os.readlink(destination / "test-link"), "scripts/test.sh")
                self.assertEqual(outside.stat().st_mtime_ns, original_mtime)
        self.assertEqual(sspks_package.read_source_icon(self.workspace, self.commit, "scripts/test.sh", self.environment),
                         b"#!/bin/sh\nexit 0\n")

    def test_rejects_two_archive_members_with_the_same_path(self):
        output = io.BytesIO()
        with tarfile.open(fileobj=output, mode="w:gz") as archive:
            write_entry(archive, "repo-fixture/scripts/test.sh", b"first")
            write_entry(archive, "repo-fixture/scripts/test.sh", b"second")
        with self.assertRaisesRegex(ValueError, "duplicate path"):
            self.prepare(output.getvalue())
        self.assertNotIn("SPK_WORKER_VERIFIED_TREE", self.environment)

    def test_rejects_a_different_tree_and_a_path_outside_the_checkout(self):
        for archive_name, reason in (("repo-fixture/test.sh", "does not match the fixed Git tree"),
                                     ("repo-fixture/../outside", "unsupported path")):
            with self.subTest(path=archive_name):
                output = io.BytesIO()
                with tarfile.open(fileobj=output, mode="w:gz") as archive:
                    write_entry(archive, archive_name, b"changed")
                with self.assertRaisesRegex(ValueError, reason) as rejected:
                    self.prepare(output.getvalue())
                self.assertEqual(sspks_sources.source_failure(rejected.exception), "source-integrity")
                self.assertNotIn("SPK_WORKER_VERIFIED_TREE", self.environment)
        self.assertFalse((self.workspace / "outside").exists())

    def test_rejects_an_oversized_extended_header_before_reading_it(self):
        header = tarfile.TarInfo("pax-header")
        header.type = tarfile.XHDTYPE
        header.size = 5 * 1024 * 1024
        packed = gzip.compress(header.tobuf())
        with self.assertRaisesRegex(tarfile.ReadError, "metadata exceeds the read limit"):
            self.prepare(packed)
        self.assertNotIn("SPK_WORKER_VERIFIED_TREE", self.environment)

    def test_imports_a_prepared_archive_without_network_and_checks_the_task_commit(self):
        directory = self.workspace.parent / "shared"
        directory.mkdir()
        packed = io.BytesIO()
        with tarfile.open(fileobj=packed, mode="w:gz") as archive:
            write_entry(archive, "source.tar.gz", self.archive)
            write_entry(archive, "source.json", json.dumps({
                "owner": "Example", "repository": "repo", "commit": self.commit,
                "tree": self.tree, "mtime": "2026-12-07T00:00:00Z",
            }).encode())
        digest = hashlib.sha256(packed.getvalue()).hexdigest()
        (directory / f"{digest}.tar.gz").write_bytes(packed.getvalue())
        self.environment["SPK_BUILD_DEPENDENCY_ARCHIVES"] = str(directory)
        task = {"repository": "https://github.com/example/repo.git", "commitSha": self.commit}
        with tempfile.TemporaryFile() as lock, patch.object(sspks_sources, "read_github_source") as network:
            sspks_sources.restore_source_archive(task, digest, self.workspace, self.environment, lock.fileno())
            self.assertEqual(self.environment["SPK_WORKER_VERIFIED_TREE"], self.tree)
            wrong_commit = self.workspace.parent / "wrong"
            wrong_commit.mkdir()
            with self.assertRaisesRegex(ValueError, "different repository or commit"):
                sspks_sources.restore_source_archive({**task, "commitSha": "b" * 40}, digest,
                                              wrong_commit, self.environment, lock.fileno())
            network.assert_not_called()


class NodeBuildScriptTest(unittest.TestCase):
    def test_node_executors_forward_a_script_name_only_when_configured(self):
        for template in ("npm", "pnpm"):
            with self.subTest(template=template):
                executor = sspks_steps.STEP_EXECUTORS[template]
                self.assertEqual(executor.prepare({}, None, 1), (template, {}))
                self.assertEqual(
                    executor.prepare({"command": "compile:release"}, None, 1),
                    (template, {"SPK_WORKER_NODE_SCRIPT": "compile:release"}),
                )
                for invalid in ("--compile", "compile --silent", "compile\nother"):
                    with self.assertRaisesRegex(ValueError, "Invalid package.json script name"):
                        executor.prepare({"command": invalid}, None, 1)


class WorkerApiEndpointTest(unittest.TestCase):
    def test_registered_worker_contacts_the_configured_https_origin(self):
        env = {"SPK_WORKER_NAME": "worker-east", "SPK_WORKER_API_URL": "https://workers.example:8443/"}
        password = "a" * 64
        response = subprocess.CompletedProcess([], 0, '{"code":"0","data":null}\n200', "")
        with patch.dict(os.environ, env, clear=True), patch.object(subprocess, "run", return_value=response) as run:
            self.assertIsNone(sspks_transport.request(password, "/claim"))
            command = run.call_args.args[0]
            self.assertIn("https://workers.example:8443/api/worker/builds/claim", command)
            self.assertNotIn(password, " ".join(command))
            self.assertEqual(run.call_args.kwargs["input"], f'user = "worker-east:{password}"\n')

    def test_worker_uses_loopback_by_default_and_restricts_remote_origins(self):
        with patch.dict(os.environ, {"SPK_WORKER_API_PORT": "8091"}, clear=True):
            self.assertEqual(sspks_transport.worker_api(), ("spk-worker", "http://127.0.0.1:8091"))
        for name, origin in (
            ("spk-worker", "https://workers.example"),
            ("worker-east", "http://workers.example"),
            ("worker-east", "https://example@workers.example"),
            ("worker-east", "https://workers.example/api"),
            ("worker-east", "https://workers.example?target=elsewhere"),
        ):
            with self.subTest(origin=origin), patch.dict(os.environ, {
                "SPK_WORKER_NAME": name, "SPK_WORKER_API_URL": origin,
            }, clear=True):
                with self.assertRaises(ValueError):
                    sspks_transport.worker_api()


class BuildImagePreparationTest(unittest.TestCase):
    image = "registry.example.test/image@sha256:" + "a" * 64
    image_id = "sha256:" + "b" * 64

    def test_pulls_pinned_image_and_verifies_local_amd64_manifest(self):
        with patch.object(subprocess, "run", side_effect=[
            subprocess.CompletedProcess([], 1, "", ""),
            subprocess.CompletedProcess([], 0, "", ""),
            subprocess.CompletedProcess([], 0, self.image_id + " linux/amd64\n", ""),
        ]) as run:
            self.assertEqual(sspks_images.prepare_image(self.image), {"actualImageId": self.image_id})
            self.assertEqual(
                run.call_args_list[1].args[0],
                ["docker", "pull", "--platform", "linux/amd64", self.image],
            )

    def test_rejects_other_architecture_before_using_cached_image(self):
        with patch.object(subprocess, "run", side_effect=[
            subprocess.CompletedProcess([], 0, self.image_id + " linux/arm64", ""),
            subprocess.CompletedProcess([], 1, "", "platform unavailable"),
        ]) as run:
            self.assertEqual(sspks_images.prepare_image(self.image), {"failure": "WRONG_PLATFORM"})
            self.assertEqual(run.call_count, 2)

    def test_cached_multi_platform_image_uses_the_amd64_configuration(self):
        index_id = "sha256:" + "c" * 64
        with patch.object(subprocess, "run", side_effect=[
            subprocess.CompletedProcess([], 0, index_id + " /", ""),
            subprocess.CompletedProcess([], 0, self.image_id + " linux/amd64", ""),
        ]) as run:
            self.assertEqual(sspks_images.prepare_image(self.image), {"actualImageId": self.image_id})
            self.assertEqual(run.call_args.args[0][0:5],
                             ["docker", "image", "inspect", "--platform", "linux/amd64"])

    def test_index_without_local_amd64_variant_is_pulled_and_verified(self):
        index = subprocess.CompletedProcess([], 0, "sha256:" + "c" * 64 + " /", "")
        with patch.object(subprocess, "run", side_effect=[
            index,
            subprocess.CompletedProcess([], 1, "", "platform unavailable"),
            subprocess.CompletedProcess([], 0, "", ""),
            index,
            subprocess.CompletedProcess([], 0, self.image_id + " linux/amd64", ""),
        ]) as run:
            self.assertEqual(sspks_images.prepare_image(self.image), {"actualImageId": self.image_id})
            self.assertEqual(run.call_args_list[2].args[0],
                             ["docker", "pull", "--platform", "linux/amd64", self.image])

    def test_registry_failure_does_not_expose_daemon_output(self):
        with patch.object(subprocess, "run", side_effect=[
            subprocess.CompletedProcess([], 1, "", ""),
            subprocess.CompletedProcess([], 1, "", "unauthorized: fixture-credential"),
        ]):
            self.assertEqual(sspks_images.prepare_image(self.image), {"failure": "REGISTRY_AUTH"})


class ShellRuntimeTest(unittest.TestCase):
    """Run the shipped shell entry point with isolated CLI doubles and no Docker or Git access."""

    def invoke(self, root, mode, builder=False, resources=None):
        digest = "sha256:" + "a" * 64
        alternate = "sha256:" + "b" * 64
        log = root / "events"
        command = root / "command"
        command.write_text("exit 0\n")
        for name, body in {
            "git": "echo git >> \"$EVENTS\"\nexit 0",
            "id": "echo 501",
            "docker": r"""
echo "$*" >> "$EVENTS"
case "$1" in
  image) if [[ $MODE == missing ]]; then exit 1; fi; case "$*" in
    *Config.User*) echo '1000:1000 linux/amd64';;
    *"$DIFFERENT"*) echo "$DIFFERENT linux/amd64";;
    *) echo "$PIN linux/amd64";;
  esac;;
  info) echo '[]';;
  create)
    if [[ $MODE == missing-bind || ( $MODE == delayed && ! -f $HOME/seen ) ]]; then
        touch "$HOME/seen"
        echo 'invalid mount config for type "bind": bind source path does not exist: /private/hidden' >&2
        exit 1
    fi
    if [[ $MODE == disk ]]; then echo 'no space left on device' >&2; exit 1; fi
    if [[ $MODE == daemon ]]; then echo 'Cannot connect to the Docker daemon' >&2; exit 1; fi
    if [[ $MODE == ambiguous ]]; then echo 'context deadline exceeded' >&2; exit 1; fi
    case "$*" in
    *--oci-worker*) echo backend;;
    *) echo client;;
  esac;;
  inspect) case "$*" in
    *".Image"*) if [[ $MODE == mismatch ]]; then echo "$DIFFERENT"; else echo "$PIN"; fi;;
    *".OOMKilled"*) echo "exited true";;
    *) echo 'false 0';;
  esac;;
  start)
    if [[ "$2" == backend && $MODE == builder-error ]]; then exit 8; fi
    if [[ "$2" == --attach && $MODE == fail ]]; then exit 9; fi
    if [[ "$2" == --attach && $MODE == slow ]]; then exec sleep 8; fi;;
  stop|rm) ;;
  *) exit 42;;
esac
""",
        }.items():
            shim = root / name
            shim.write_text("#!/bin/bash\n" + body)
            shim.chmod(0o700)
        env = dict(PATH=f"{root}:/usr/bin:/bin:/usr/local/bin:/opt/homebrew/bin", HOME=str(root),
                   TMPDIR=str(root), SPK_HOST_PYTHON=sys.executable, MODE=mode, EVENTS=str(log), PIN=digest, DIFFERENT=alternate,
                   SPK_WORKER_STAGE_COMMAND=str(command), SPK_WORKER_TEST_ONLY="1",
                   SPK_WORKER_IMAGE_EVIDENCE=str(root / "image"), SPK_WORKER_BUILD_SECONDS="2",
                   SPK_WORKER_STAGE_EXECUTOR="buildkit-shell" if builder else "shell",
                   SPK_BUILDKIT_IMAGE=digest, SPK_CONTAINER_PIDS="81",
                   SPK_WORKER_CONTAINER_SCOPE="c"*24, SPK_WORKER_PROJECT_ID="a"*36, SPK_WORKER_TASK_ID="b"*36,
                   SPK_WORKER_EMPTY_SOURCE="0" if builder else "1")
        if resources:
            env["SPK_WORKER_RESOURCES"] = str(resources)
        ran = subprocess.run(["bash", str((Path(__file__).resolve().parents[1] / "build-spk.sh")), str(root),
                              ("c" if builder else "0") * 40, digest, str(root / "out"), "",
                              "custom", ".", "", str(root)], text=True, capture_output=True, env=env, timeout=10)
        self.assertFalse((root / "out").exists())
        self.assertFalse(list(root.glob("sspks-job.*")))
        return ran, log.read_text()

    def test_preflight_retries_only_rejected_creates_before_starting_any_command(self):
        for mode, count, code in (("delayed", 2, 0), ("missing-bind", 3, 45), ("disk", 1, 47),
                                  ("daemon", 3, 46), ("ambiguous", 1, 1), ("fail", 1, 1)):
            with self.subTest(mode=mode), tempfile.TemporaryDirectory() as directory:
                root = Path(directory)
                result, events = self.invoke(root, mode)
                self.assertEqual(result.returncode, code, result.stderr)
                self.assertEqual(events.count("create "), count)
                self.assertEqual(events.count("start --attach"), int(mode in ("delayed", "fail")))
                self.assertNotIn("/private/hidden", result.stderr)
                self.assertEqual((root / "image.preflight").exists(), code in (45, 46, 47))

    def test_pinned_input_mount_is_readonly_and_cannot_point_outside_the_attempt(self):
        with tempfile.TemporaryDirectory() as folder, tempfile.TemporaryDirectory() as other:
            root = Path(folder).resolve()
            allowed = root / "stage-1-resources"
            allowed.mkdir()
            result, events = self.invoke(root, "ok", resources=allowed)
            self.assertEqual(result.returncode, 0, result.stderr)
            self.assertIn(f"src={allowed},dst=/sspks-resources,readonly", events)
            self.assertIn("SPK_RESOURCES=/sspks-resources", events)
            outside = Path(other) / "stage-1-resources"
            outside.mkdir()
            result, _ = self.invoke(root, "ok", resources=outside)
            self.assertIn("Invalid resource input path", result.stderr)
            self.assertNotEqual(result.returncode, 0)

    def test_resolves_host_paths_without_external_utilities(self):
        with tempfile.TemporaryDirectory() as folder:
            root = Path(folder)
            link = root / "real path"
            link.symlink_to(root)
            helpers = (Path(__file__).resolve().parents[1] / "sspks/build/sspks_inputs.sh")
            def resolve(path):
                return subprocess.run(
                    ["/bin/bash", "-c", 'source "$1"; resolve_worker_path "$2"', "bash", str(helpers), str(path)],
                    env={"PATH": folder, "SPK_HOST_PYTHON": sys.executable},
                    capture_output=True, text=True, timeout=5,
                )
            result = resolve(link)
            self.assertEqual(result.returncode, 0, result.stderr)
            self.assertEqual(result.stdout.strip(), str(root.resolve()))
            self.assertNotEqual(resolve(root / "missing").returncode, 0)

    def test_validates_actual_image_before_start_and_cleans_cancelled_containers(self):
        for mode in ("ok", "mismatch", "fail", "slow"):
            with self.subTest(mode=mode), tempfile.TemporaryDirectory() as folder:
                ran, events = self.invoke(Path(folder), mode)
                self.assertEqual(ran.returncode == 0, mode == "ok", ran.stderr)
                self.assertIn("rm -v client", events)
                self.assertIn("com.morningtider.sspks.project=" + "a"*36, events)
                self.assertIn("com.morningtider.sspks.task=" + "b"*36, events)
                self.assertIn("com.morningtider.sspks.role=step", events)
                self.assertNotIn("rm -f", events)
                self.assertIn("--pids-limit 81", events)
                self.assertNotIn("git", events)
                self.assertEqual("start --attach" in events, mode != "mismatch")
                if mode == "mismatch":
                    self.assertEqual(ran.returncode, 43)
                marker = Path(folder) / "image.termination"
                if mode == "slow":
                    self.assertIn("exceeded", ran.stderr)
                    self.assertEqual(marker.read_text(), "process-timeout\n")
                elif mode == "fail":
                    self.assertIn("excess memory use", ran.stderr)
                    self.assertEqual(marker.read_text(), "container-oom\n")
                else:
                    self.assertFalse(marker.exists())

    def test_builder_and_client_have_separate_cleanup(self):
        for mode in ("builder-error", "fail", "slow", "ok"):
            with self.subTest(mode=mode), tempfile.TemporaryDirectory() as folder:
                ran, events = self.invoke(Path(folder), mode, True)
                self.assertEqual(ran.returncode == 0, mode == "ok", ran.stderr)
                self.assertIn("rm -v backend", events)
                self.assertIn("com.morningtider.sspks.role=builder", events)
                self.assertEqual("rm -v client" in events, mode != "builder-error")
                self.assertNotIn("rm -f", events)

    def test_missing_local_image_does_not_start_user_command_or_pull(self):
        with tempfile.TemporaryDirectory() as directory:
            result, events = self.invoke(Path(directory), "missing")
            self.assertEqual(result.returncode, 43)
            for verb in ("pull ", "start ", "create "):
                self.assertNotIn(verb, events)

    def test_force_killed_owner_releases_lock_for_scoped_recovery(self):
        with tempfile.TemporaryDirectory() as directory:
            state = Path(directory)
            shared = state / "cache"
            shared.write_bytes(b"preserved")
            script = """
import fcntl, os, pathlib, sys, time
base = pathlib.Path(sys.argv[1])
with (base / 'worker.lock').open('w') as lock:
    fcntl.flock(lock, fcntl.LOCK_EX)
    (base / 'attempt-killed').mkdir()
    print('ready', flush=True)
    time.sleep(60)
"""
            with subprocess.Popen([sys.executable, "-c", script, directory], stdout=subprocess.PIPE) as owner, \
                    patch.object(sspks_workspace, "worker_state", return_value=(state,"test-node")), \
                    patch.object(sspks_workspace, "check_build_environment"), \
                    patch.object(sspks_workspace, "remove_scoped_containers") as clean, \
                    patch.object(sspks_workspace, "check_workspace_capacity", return_value=(1000, 10)), \
                    patch.object(sspks_workspace, "check_memory_capacity", return_value={}):
                run = Mock()
                try:
                    self.assertEqual(owner.stdout.readline(), b"ready\n")
                    sspks_workspace.in_worker_workspace(run, Mock())
                    run.assert_not_called()
                    clean.assert_not_called()
                finally:
                    owner.kill()
                    owner.wait(timeout=5)
                sspks_workspace.in_worker_workspace(run, Mock())
                run.assert_called_once()
                clean.assert_called_once_with("test-node")
                self.assertEqual(list(state.glob("attempt-*")), [])
                self.assertEqual(shared.read_bytes(), b"preserved")

    def test_two_worker_accounts_can_hold_distinct_workspaces(self):
        with tempfile.TemporaryDirectory() as base, \
                patch.object(tempfile, "gettempdir", return_value=base), \
                patch.object(sspks_workspace, "check_build_environment"), \
                patch.object(sspks_workspace, "remove_scoped_containers") as remove, \
                patch.object(sspks_workspace, "check_workspace_capacity", return_value=(1000, 10)), \
                patch.object(sspks_workspace, "check_memory_capacity", return_value={}):
            def first(path, lock):
                def second(other, other_lock):
                    self.assertNotEqual(path.parent, other.parent)
                    self.assertTrue(path.exists())
                    self.assertTrue(other.exists())
                with patch.dict(os.environ, SPK_WORKER_NAME="worker-two"):
                    sspks_workspace.in_worker_workspace(second, Mock())
            with patch.dict(os.environ, SPK_WORKER_NAME="spk-worker"):
                sspks_workspace.in_worker_workspace(first, Mock())
            self.assertEqual(len({call.args[0] for call in remove.call_args_list}), 2)

    def test_workspace_lock_and_scoped_recovery(self):
        with tempfile.TemporaryDirectory() as directory, \
                patch.object(sspks_workspace, "check_build_environment"), \
                patch.object(sspks_workspace, "remove_scoped_containers") as remove, \
                patch.object(sspks_workspace, "check_workspace_capacity", return_value=(1000, 10)), \
                patch.object(sspks_workspace, "check_memory_capacity", return_value={}):
            root = Path(directory)
            state = root / "node"
            state.mkdir(mode=0o700)
            (state / "attempt-interrupted").mkdir()
            (state / "cache").mkdir()
            (root / "other").mkdir()
            (state / "attempt-link").symlink_to(root / "other")
            nested = Mock()
            def run(path, lock):
                self.assertTrue(path.exists())
                self.assertFalse((state / "attempt-interrupted").exists())
                sspks_workspace.in_worker_workspace(nested, nested)
            with patch.object(sspks_workspace, "worker_state", return_value=(state, "scope")):
                sspks_workspace.in_worker_workspace(run, Mock())
            nested.assert_not_called()
            remove.assert_called_once_with("scope")
            self.assertTrue((state / "cache").is_dir())
            self.assertTrue((root / "other").is_dir())
            self.assertEqual(list(state.glob("attempt-*")), [state / "attempt-link"])


class BuildPreflightTest(unittest.TestCase):
    def test_runtime_probe_blocks_claim_until_success_and_does_not_cache_failure(self):
        with tempfile.TemporaryDirectory() as directory, \
                patch.object(sspks_workspace, "worker_state", return_value=(Path(directory), "fixture")), \
                patch.object(os, "geteuid", return_value=501), patch.dict(os.environ, {"PATH": directory}), \
                patch.object(subprocess, "run", side_effect=[subprocess.CalledProcessError(44, "probe"),
                                                           None, None, None]) as probe:
            run, report = Mock(), Mock()
            with self.assertRaises(sspks_workspace.PreflightFailure):
                sspks_workspace.in_worker_workspace(run, report)
            run.assert_not_called()
            report.assert_called_once_with({"state": "BUILD_TOOLS_UNAVAILABLE"})
            sspks_workspace.check_build_environment()
            sspks_workspace.check_build_environment()
            self.assertEqual([call.args[0][1] for call in probe.call_args_list],
                             ["--check-runtime", "--check-runtime", "version", "version"])
            self.assertEqual(probe.call_args_list[0].kwargs["env"]["SPK_HOST_PYTHON"], sys.executable)

    def test_reports_disk_pressure_before_claiming_and_reports_recovery(self):
        with tempfile.TemporaryDirectory() as directory:
            run = Mock()
            report = Mock()
            state = Path(directory)
            with patch.object(sspks_workspace, "worker_state", return_value=(state, "fixture")), patch.object(
                    sspks_workspace, "check_build_environment"), patch.object(sspks_workspace, "remove_interrupted_work"), patch.dict(
                    os.environ, {"SPK_WORKER_MIN_FREE_BYTES": "2048"}):
                with patch.object(sspks_workspace.shutil, "disk_usage", return_value=SimpleNamespace(free=512)):
                    with self.assertRaises(sspks_workspace.PreflightFailure):
                        sspks_workspace.in_worker_workspace(run, report)
                    report.assert_called_once_with({"state": "DISK_LOW", "freeBytes": 512, "minimumFreeBytes": 2048})
                    run.assert_not_called()
                report.reset_mock()
                with patch.object(sspks_workspace.shutil, "disk_usage", return_value=SimpleNamespace(free=4096)):
                    sspks_workspace.in_worker_workspace(run, report)
                    report.assert_called_once_with({"state": "READY", "freeBytes": 4096, "minimumFreeBytes": 2048})
                    run.assert_called_once()

    def test_does_not_claim_build_until_the_memory_reserve_is_available(self):
        with tempfile.TemporaryDirectory() as directory:
            run = Mock()
            report = Mock()
            state = Path(directory)
            with patch.object(sspks_workspace, "worker_state", return_value=(state, "fixture")), patch.object(
                    sspks_workspace, "check_build_environment"), patch.object(sspks_workspace, "remove_interrupted_work"), patch.object(
                    sspks_workspace.shutil, "disk_usage", return_value=SimpleNamespace(free=4096)), patch.dict(os.environ, {
                        "SPK_WORKER_MIN_FREE_BYTES": "2048", "SPK_WORKER_MIN_AVAILABLE_MEMORY_BYTES": "2048",
                    }), patch.object(sspks_workspace, "system_name", return_value="linux"), patch.object(
                        Path, "read_text", side_effect=[
                        "MemFree: 100 kB\nMemAvailable: 1 kB\n", "MemAvailable: 2 kB\n", FileNotFoundError(),
                    ]):
                with self.assertRaises(sspks_workspace.PreflightFailure):
                    sspks_workspace.in_worker_workspace(run, report)
                report.assert_called_once_with({"state": "MEMORY_LOW", "availableMemoryBytes": 1024,
                                                "minimumAvailableMemoryBytes": 2048})
                run.assert_not_called()
                report.reset_mock()
                sspks_workspace.in_worker_workspace(run, report)
                report.assert_called_once_with({"state": "READY", "freeBytes": 4096, "minimumFreeBytes": 2048,
                                                "availableMemoryBytes": 2048, "minimumAvailableMemoryBytes": 2048})
                run.assert_called_once()
                report.reset_mock()
                run.reset_mock()
                with self.assertRaises(sspks_workspace.PreflightFailure):
                    sspks_workspace.in_worker_workspace(run, report)
                report.assert_called_once_with({"state": "MEMORY_UNAVAILABLE"})
                run.assert_not_called()


class OfflineImageArchiveTest(unittest.TestCase):
    def test_rebuilds_archive_without_tags_and_checks_the_layer_digest(self):
        archive = io.BytesIO()
        layer = io.BytesIO()
        with tarfile.open(fileobj=layer, mode="w") as contents:
            write_entry(contents, "sample.txt", b"fixture")
        layer_bytes = layer.getvalue()
        config = {
            "os": "linux", "architecture": "amd64",
            "rootfs": {"type": "layers", "diff_ids": ["sha256:" + hashlib.sha256(layer_bytes).hexdigest()]},
        }
        config_bytes = json.dumps(config).encode()
        pinned = "sha256:" + hashlib.sha256(config_bytes).hexdigest()

        def dump(layer_data):
            archive.seek(0)
            archive.truncate(0)
            with tarfile.open(fileobj=archive, mode="w") as contents:
                write_entry(contents, "original.json", config_bytes)
                write_entry(contents, "original/layer.tar", layer_data)
                write_entry(contents, "manifest.json", json.dumps([{
                    "Config": "original.json", "RepoTags": ["example.invalid:test"], "Layers": ["original/layer.tar"],
                }]).encode())
            archive.seek(0)

        with tempfile.TemporaryDirectory() as directory, patch.dict(os.environ, {"SPK_WORKER_MIN_FREE_BYTES": "1"}):
            output = Path(directory) / "verified.tar"
            dump(layer_bytes)
            self.assertIsNone(sspks_images.docker_load_archive(archive, output, pinned, time.monotonic() + 20))
            with tarfile.open(output) as checked:
                manifest = json.load(checked.extractfile("manifest.json"))
                self.assertIsNone(manifest[0]["RepoTags"])
                self.assertEqual(checked.extractfile("layers/0/layer.tar").read(), layer_bytes)
            dump(layer_bytes[:-1] + b"!")
            with self.assertRaisesRegex(ValueError, "layer digest mismatch"):
                sspks_images.docker_load_archive(archive, output, pinned, time.monotonic() + 20)

class RepositorySpkValidationTest(unittest.TestCase):
    def test_server_native_policy_rejection_closes_upload_as_failed(self):
        self.check_rejection(400, "0040020")

    def test_verification_rejection_closes_upload_without_resending_artifact(self):
        self.check_rejection(400, "0040155", "包内运行记录")
        self.assertFalse(sspks_transport.WorkerApiError(500, "0040155").rejects_artifact())

    def test_new_binding_revision_closes_upload_as_failed(self):
        self.check_rejection(409, "0010054", "重新验收")

    def check_rejection(self, status, code, hint=None):
        with tempfile.TemporaryDirectory() as directory:
            workspace = Path(directory)
            result = {"phaseTrace": ["claimed:0", "validate-spk:1", "upload-spk:2"],
                      "recipeSha256": "b" * 64}
            with patch.object(worker, "execute_attempt", return_value=(workspace / "package.spk", result)), \
                    patch.object(worker, "request", side_effect=[sspks_transport.WorkerApiError(status, code), None]) as report:
                worker.run_claimed_task("fixture", workspace, {}, {"id": "native-policy"},
                                        "lease", 0, lambda phase: None)
            path, fields = report.call_args.args[1:]
            self.assertEqual(path, "/native-policy/finish")
            diagnostic = (workspace / "upload-spk.log").read_text()
            self.assertIn(code, diagnostic)
            if hint:
                self.assertIn(hint, diagnostic)
            self.assertIn("failureStage=upload-spk", fields)
            self.assertFalse(any(field.startswith(("file=", "recipeSha256=")) for field in fields))

    def test_repository_artifact_is_checked_before_upload(self):
        payload = io.BytesIO()
        with tarfile.open(fileobj=payload, mode="w:gz") as archive:
            write_entry(archive, "README", b"application payload")
        valid = payload.getvalue()
        valid_xz = lzma.compress(gzip.decompress(valid))
        cases = {
            "valid": valid,
            "valid xz": valid_xz,
            "invalid xz trailer": valid_xz[:-4] + bytes([valid_xz[-4] ^ 1]) + valid_xz[-3:],
            "gzip trailer checksum": valid[:-8] + bytes([valid[-8] ^ 1]) + valid[-7:],
            "invalid deflate block": valid[:10] + b"\x07" + valid[11:],
            "no application file": gzip.compress(bytes(tarfile.RECORDSIZE)),
        }
        task = {
            "id": "validation",
            "repository": "https://github.com/example/spk",
            "commitSha": "a" * 40,
            "image": "example/spk@sha256:" + "c" * 64,
        }
        cases.update({
            "docker dependency": valid,
            "docker project": valid,
            "invalid JSON": valid,
            "permitted docker project": valid,
            "container manager in PKG_DEPS": valid,
            "legacy docker in PKG_DEPS": valid,
            "native PKG_DEPS": valid,
        })
        dependency_files = {
            "container manager in PKG_DEPS": b"\xef\xbb\xbf[ ContainerManager ]\r\nos_min_ver=7.2-60000\r\n",
            "legacy docker in PKG_DEPS": b"[python312]\n\n[dOcKeR]\npkg_min_ver=20.10\n",
            "native PKG_DEPS": b"; [Docker]\n[python312]\npkg_min_ver=3.12\n",
        }
        for case, content in cases.items():
            with self.subTest(case=case), tempfile.TemporaryDirectory() as directory:
                workspace = Path(directory)

                def complete_build(command, environment, lock_fd, log_path, timeout=None, *, classify_private=None):
                    if command[0] == "git":
                        self.assertTrue(callable(classify_private))
                        return
                    with tarfile.open(command[4], "w") as archive:
                        info = b'package="Example"\n'
                        if case == "docker dependency":
                            info += b'install_dep_packages=ContainerManager\ninstall_dep_packages="python312"\n'
                        write_entry(archive, "./INFO", info)
                        write_entry(archive, "./package.tgz", content)
                        if case in {"docker project", "permitted docker project"}:
                            write_entry(archive, "./conf/resource", b'{"docker-project":{"projects":[]}}')
                        if case == "invalid JSON":
                            write_entry(archive, "./conf/resource", b'{"do-not-log": "secret" broken}')
                        if case in dependency_files:
                            write_entry(archive, "./conf/PKG_DEPS", dependency_files[case])
                    Path(command[5]).write_text("b" * 64)

                with patch.object(subprocess, "run"), patch.object(
                    sspks_steps, "inspect_cached_image", return_value=(True, "sha256:" + "d" * 64, "linux/amd64")
                ) as inspect, patch.object(worker, "run_build_command", complete_build
                ), patch.object(sspks_sources, "run_build_command", complete_build):
                    artifact, result = worker.execute_attempt(
                        workspace, task, None, None, lambda: None, 0,
                        native_package_required=case != "permitted docker project",
                    )
                self.assertEqual(inspect.call_args.args, (task["image"],))
                stages = [step.split(":")[0] for step in result["phaseTrace"]]
                if case in {"valid", "valid xz", "permitted docker project", "native PKG_DEPS"}:
                    self.assertEqual(artifact, workspace / "package.spk")
                    self.assertEqual(stages[-3:], [
                        "validate-spk", "read-recipe-digest", "upload-spk",
                    ])
                    self.assertEqual(result["recipeSha256"], "b" * 64)
                else:
                    self.assertIsNone(artifact)
                    self.assertEqual(result["failureStage"], "validate-spk")
                    self.assertNotIn("upload-spk", stages)
                    log = (workspace / "validate-spk.log").read_text(encoding="utf-8")
                    expected = {
                        "docker dependency": "INFO",
                        "docker project": "conf/resource",
                        "invalid JSON": "conf/resource 的 JSON 格式无效",
                        "no application file": "package.tgz 内没有常规应用文件",
                    }
                    detail = "conf/PKG_DEPS" if case in dependency_files else "归档损坏"
                    self.assertIn(expected.get(case, detail), log)
                    self.assertNotIn("do-not-log", log)


class DependencyArchiveTest(unittest.TestCase):
    def test_pinned_archive_requires_an_exact_match(self):
        with tempfile.TemporaryDirectory() as directory:
            workspace = Path(directory) / "attempt"
            workspace.mkdir()
            root = Path(directory) / "cache"
            archives = root / "archives"
            archives.mkdir(parents=True)
            archive_bytes = io.BytesIO()
            with tarfile.open(fileobj=archive_bytes, mode="w:gz") as archive:
                write_entry(archive, "input.txt", b"pinned dependency")
            digest = hashlib.sha256(archive_bytes.getvalue()).hexdigest()
            archive_file = archives / f"{digest}.tar.gz"
            environment = {"SPK_WORKER_DEPENDENCY_ROOT": str(root)}
            with patch.dict(os.environ, {"SPK_WORKER_MIN_FREE_BYTES": "1"}):
                with self.assertRaisesRegex(sspks_core.DependencyArchiveError, "archive is missing"):
                    sspks_dependencies.stage_dependency_directory(workspace, 1, digest, environment, time.monotonic() + 20)
                archive_file.write_bytes(b"different data")
                with self.assertRaisesRegex(sspks_core.DependencyArchiveError, "SHA-256 mismatch"):
                    sspks_dependencies.stage_dependency_directory(workspace, 1, digest, environment, time.monotonic() + 20)
                archive_file.write_bytes(archive_bytes.getvalue())
                cache = sspks_dependencies.stage_dependency_directory(workspace, 1, digest, environment, time.monotonic() + 20)
            self.assertEqual((cache / "input.txt").read_bytes(), b"pinned dependency")


    def test_cache_fallback_does_not_share_extracted_files_across_attempts(self):
        with tempfile.TemporaryDirectory() as root, patch.dict(os.environ, {"SPK_WORKER_MIN_FREE_BYTES":"1"}):
            cache = Path(root) / "archives"
            managed = Path(root) / "managed"
            managed.mkdir()
            cache.mkdir()
            data = io.BytesIO()
            with tarfile.open(fileobj=data,mode="w:gz") as tar:
                write_entry(tar, "entry", b"original")
            digest = hashlib.sha256(data.getvalue()).hexdigest()
            location = cache / (digest + ".tar.gz")
            location.write_bytes(data.getvalue())
            env = {"SPK_BUILD_DEPENDENCY_ARCHIVES":str(managed), "SPK_WORKER_DEPENDENCY_ROOT":root}
            def extract(index):
                return sspks_dependencies.stage_dependency_directory(Path(root),index,digest,env,time.monotonic()+10)
            (extract(1)/"entry").write_text("modified")
            self.assertEqual((extract(2)/"entry").read_text(),"original")
            self.assertEqual(location.read_bytes(),data.getvalue())
            primary=managed/location.name
            primary.write_bytes(b"invalid")
            with self.assertRaisesRegex(sspks_core.DependencyArchiveError,"mismatch"):
                extract(3)
            primary.unlink()
            primary.symlink_to(location)
            with self.assertRaises(sspks_core.DependencyArchiveError):
                extract(4)

    def test_cache_rejects_unsafe_members_disk_pressure_and_revocation(self):
        with tempfile.TemporaryDirectory() as root:
            env = {"SPK_BUILD_DEPENDENCY_ARCHIVES":root}
            buf=io.BytesIO()
            with tarfile.open(fileobj=buf,mode="w:gz") as tar:
                write_entry(tar,"../escaped",b"escape")
            digest=hashlib.sha256(buf.getvalue()).hexdigest()
            (Path(root)/(digest+".tar.gz")).write_bytes(buf.getvalue())
            def extract():
                return sspks_dependencies.stage_dependency_directory(Path(root),1,digest,env,time.monotonic()+10)
            with patch("shutil.disk_usage",return_value=SimpleNamespace(free=1)),self.assertRaisesRegex(sspks_core.DependencyArchiveError,"Insufficient space"):
                extract()
            cancel=threading.Event()
            cancel.set()
            token=sspks_core.BUILD_CANCELLED.set(cancel)
            try:
                with self.assertRaises(sspks_core.BuildLeaseRevoked):
                    extract()
            finally:
                sspks_core.BUILD_CANCELLED.reset(token)
            with self.assertRaises(sspks_core.DependencyArchiveError):
                extract()
            self.assertFalse((Path(root)/"escaped").exists())


class IsolatedExecutionTests(unittest.TestCase):
    def test_lost_receipt_reuses_the_same_artifact_and_lease(self):
        with tempfile.TemporaryDirectory() as path:
            workspace=Path(path)
            artifact=workspace/"package.spk"
            artifact.write_bytes(b"delivery")
            result={"phaseTrace":["claimed:0","upload-spk:1"], "recipeSha256":"b"*64}
            interrupted=subprocess.CalledProcessError(56,["curl"])
            with patch.object(worker,"execute_attempt",return_value=(artifact,result)) as assemble, patch.object(
                    worker,"request",side_effect=[interrupted,{"state":"SUCCEEDED"}]) as finish:
                worker.run_claimed_task("test",workspace,{},{"id":"one"},"lease",0,lambda phase:None)
            assemble.assert_called_once()
            self.assertEqual(finish.call_count,2)
            self.assertEqual(finish.call_args_list[0],finish.call_args_list[1])
            self.assertIn("file=@"+str(artifact),finish.call_args.args[2])

    def test_replay_has_no_buildkit_egress_or_shared_cache(self):
        task = {"commitSha": "a" * 40, "projectId": "demo", "repository": "https://example.test/demo",
                "pipelineRevisionId": "trial", "replay": True}
        with tempfile.TemporaryDirectory() as path, patch.dict(os.environ, {
                "SPK_BUILDKIT_NETWORK": "proxy", "SPK_BUILDKIT_PROXY": "http://proxy:3128"
        }), patch.object(worker, "fetch_pinned_source", side_effect=ValueError("fixture")) as fetch:
            with self.assertRaisesRegex(ValueError, "fixture"):
                worker.build(task, Path(path), lambda phase: None, 0, {"schemaVersion": 14})
            env = fetch.call_args.args[2]
            self.assertEqual(env["SPK_BUILDKIT_NETWORK"], "none")
            self.assertNotIn("SPK_BUILDKIT_PROXY", env)
            self.assertNotIn("SPK_WORKER_CACHE_SCOPE", env)
            self.assertTrue(fetch.call_args.kwargs["require_git_checkout"])

    def test_buildkit_never_runs_from_a_tree_only_snapshot(self):
        with tempfile.TemporaryDirectory() as path,patch.object(worker,"restore_source_archive") as restore:
            for schema in (14, 16, 20):
                with self.assertRaisesRegex(ValueError,"exact Git checkout"):
                    worker.build({"commitSha":"a"*40},Path(path),lambda phase:None,0,{"schemaVersion":schema},source_archive="b"*64)
            restore.assert_not_called()

    def test_step_budget_applies_equally_to_scripts_and_templates(self):
        for executor in ("shell","python-script","npm","buildkit-shell"):
            step={"executor":executor,"timeoutSeconds":1141,"cpuPercent":70,"memoryMiB":400,"fileMiB":256,"tmpMiB":128,"pids":32}
            env={"SPK_CONTAINER_PIDS":"48"}
            with patch.object(time,"monotonic",return_value=100):
                self.assertEqual(sspks_steps.step_limits(step,env,2200),1241)
                self.assertEqual(sspks_steps.step_limits(step,env,1200),1200)
            self.assertEqual(env["SPK_STEP_MEMORY_MIB"],"400")
            self.assertEqual(env["SPK_CONTAINER_PIDS"],"32")
            for invalid in [dict(pids=49),dict(timeoutSeconds=True),dict(memoryMiB=1025),dict(tmpMiB=0),dict(fileMiB=513),dict(cpuPercent=101)]:
                with self.assertRaises(ValueError):
                    sspks_steps.step_limits(invalid,env,2200)

    def test_expired_lease_does_not_resubmit_after_a_lost_receipt(self):
        def revoke(*args):
            cancelled.set()
            raise subprocess.CalledProcessError(56,["curl"])
        cancelled=threading.Event()
        token=sspks_core.BUILD_CANCELLED.set(cancelled)
        try:
            with tempfile.TemporaryDirectory() as path:
                artifact=Path(path)/"out.spk"
                with patch.object(worker,"execute_attempt",return_value=(artifact,{"phaseTrace":["claimed:0"]})),patch.object(worker,"request",side_effect=revoke) as finish:
                    with self.assertRaises(sspks_core.BuildLeaseRevoked):
                        worker.run_claimed_task("test",Path(path),{},{"id":"one"},"lease",0,lambda phase:None)
                    finish.assert_called_once()
        finally:
            sspks_core.BUILD_CANCELLED.reset(token)


class BuildCancellationTest(unittest.TestCase):
    def test_group_signal_denied_preserves_source_timeout(self):
        with tempfile.TemporaryDirectory() as directory, open(os.devnull, "rb") as lock:
            log = Path(directory) / "fetch-source.log"
            completed = Path(directory) / "completed"
            command = [sys.executable, "-c",
                       "import pathlib, sys, time; time.sleep(1); pathlib.Path(sys.argv[1]).touch()",
                       str(completed)]
            with patch.object(os, "killpg", side_effect=PermissionError):
                with self.assertRaises(subprocess.TimeoutExpired) as caught:
                    sspks_sources.fetch_public_git(command, os.environ, lock.fileno(), log,
                                                   timeout=0.1, private=True)
            self.assertEqual(sspks_sources.source_failure(caught.exception), "source-transient")
            self.assertFalse(completed.exists())
            self.assertIn("timed out", log.read_text())
            self.assertNotIn(str(completed), log.read_text())

    def test_group_signal_denied_after_exit_does_not_hide_cancellation(self):
        process = Mock(pid=42)
        process.poll.return_value = -15
        with patch.object(os, "killpg", side_effect=[None, PermissionError()]):
            sspks_core.stop_build_process(process)
        process.send_signal.assert_not_called()

    def test_cancel_interrupts_a_silent_process(self):
        event = threading.Event()
        token = sspks_core.BUILD_CANCELLED.set(event)
        timer = threading.Timer(0.1, event.set)
        try:
            with tempfile.TemporaryDirectory() as directory, open(os.devnull, "rb") as lock:
                path = Path(directory) / "completed"
                timer.start()
                with self.assertRaises(sspks_core.BuildLeaseRevoked):
                    sspks_core.run_build_command(
                        [sys.executable, "-c", "import pathlib, sys, time; time.sleep(3); pathlib.Path(sys.argv[1]).touch()", str(path)],
                        os.environ,
                        lock.fileno(),
                        Path(directory) / "build.log",
                    )
                self.assertFalse(path.exists())
        finally:
            timer.cancel()
            sspks_core.BUILD_CANCELLED.reset(token)


class BuildTranscriptTest(unittest.TestCase):
    def test_stage_report_keeps_only_host_recorded_images_with_truncated_output(self):
        with tempfile.TemporaryDirectory() as directory:
            workspace = Path(directory)
            image_id = "sha256:" + "a" * 64
            spoofed_id = "sha256:" + "b" * 64
            (workspace / "stage-1-image-evidence").write_text(f"{image_id}\nlinux/amd64\n")
            (workspace / "stage-2-image-evidence").write_text(f"{spoofed_id}\nlinux/arm64\n")
            (workspace / "custom-stage-1.log").write_text("x" * 280000 + "\nlast\n")
            (workspace / "custom-stage-2.log").write_text(f"{spoofed_id}\nlinux/amd64\n")
            path = sspks_core.stage_log_report(workspace, [
                "custom-stage-1:10", "custom-stage-2:20", "custom-stage-3:30",
            ])
            self.assertEqual(path.name, "build-stage-report.json")
            self.assertLessEqual(path.stat().st_size, sspks_core.BUILD_LOG_LIMIT)
            report = json.loads(path.read_bytes())
            self.assertEqual(report["phaseImages"], {
                "custom-stage-1": {"actualImageId": image_id, "actualImagePlatform": "linux/amd64"},
            })
            self.assertTrue(report["phaseOutputs"]["custom-stage-1"].endswith("\nlast\n"))
            self.assertIn(spoofed_id, report["phaseOutputs"]["custom-stage-2"])

    def test_archive_contains_early_output_omitted_from_preview(self):
        def build(task, workspace, log_stage, lock_fd, *inputs, native_package_required=False, script=None,
                  source_archive=None, application_only=False, application_archive=None):
            log_stage("build-spk")
            sspks_core.run_build_command(
                [sys.executable, "-c", "print('early'); print('x' * 280000); print('last')"],
                os.environ,
                lock_fd,
                workspace / "build-spk.log",
            )
            return workspace / "package.spk", None

        with tempfile.TemporaryDirectory() as directory, open(os.devnull, "rb") as lock:
            workspace = Path(directory)
            with open(os.devnull, "w") as quiet, patch.object(sys, "stdout", quiet), patch.object(
                    worker, "build", build):
                _, result = worker.execute_attempt(
                    workspace, {"id": "archive-fixture"}, None, None, lambda: None, lock.fileno(),
                )
            archive = gzip.decompress((workspace / sspks_core.ARCHIVE_LOG_NAME).read_bytes())
            self.assertIn(b"early\n" + b"x" * 280000 + b"\nlast\n", archive)
            self.assertIn(b"--- build-spk", archive)
            preview = sspks_core.stage_log_report(workspace, result["phaseTrace"]).read_bytes()
            self.assertIn(b"[Earlier build output omitted]", preview)
            self.assertIn(b"last", preview)
            self.assertNotIn(b"early", preview)

    def test_archive_is_bounded_and_reports_truncation(self):
        stream = io.BytesIO()
        transcript = sspks_core.BuildTranscript(stream, remaining=4)
        transcript.write(b"abcdefgh")
        transcript.write(b"later")
        self.assertEqual(stream.getvalue(), b"abcd" + sspks_core.ARCHIVE_LIMIT_NOTICE)


class ManagedSpkValidationTest(unittest.TestCase):
    def test_uploaded_bundle_preserves_dsm_files_and_approved_version(self):
        self.check_package_application_layout("WORKSPACE", "")

    def test_git_build_bundle_preserves_dsm_files_and_approved_version(self):
        self.check_package_application_layout("BRANCH", "build-output/")

    def check_package_application_layout(self, source, prefix):
        task = {"commitSha": ("0" if source == "WORKSPACE" else "a") * 40,
                "repository": "" if source == "WORKSPACE" else "https://git.example.com/project",
                "source": source, "pipelineRevisionId": "pack"}
        profile = {"id": "pack", "template": "package",
                   "packageInfo": 'package="fixture"\nversion="1.0-1"\narch="x86_64"\n',
                   "serviceScript": "#!/bin/sh\nexit 0\n"}
        start = b"#!/bin/sh\nexit 42\n"
        text_chunk = b"tEXtSource\x00uploaded application"
        marker = struct.pack(">I", len(text_chunk) - 4) + text_chunk + struct.pack(">I", zlib.crc32(text_chunk))
        archive_icons = {}
        for name, side in sspks_core.PACKAGE_ICONS:
            default_icon = (sspks_core.INSTALL_DIR / "sspks/assets" / f"default-package-icon-{side}.png").read_bytes()
            archive_icons[name] = default_icon[:-12] + marker + default_icon[-12:]  # Before IEND.
        with tempfile.TemporaryDirectory() as directory, tempfile.TemporaryFile() as lock:
            root = Path(directory)
            package_workspace = root / "workspace"
            package_workspace.mkdir()
            archive = root / "upload.tar.gz"
            with tarfile.open(archive, "w:gz") as bundle:
                write_entry(bundle, prefix + "sspks-application.json", json.dumps({
                    "schemaVersion": 1, "packageId": "fixture", "version": "1.1-2",
                }).encode())
                write_entry(bundle, prefix + "payload/application", b"ready")
                write_entry(bundle, prefix + "dsm/scripts/postinst", start, mode=0o755)
                write_entry(bundle, prefix + "dsm/conf/privilege", b'{"defaults":{"run-as":"package"}}')
                write_entry(bundle, prefix + "dsm/WIZARD_UIFILES/install_uifile", b"[]")
                for name, content in archive_icons.items():
                    write_entry(bundle, prefix + "dsm/" + name, content)
            digest = hashlib.sha256(archive.read_bytes()).hexdigest()
            archive.rename(root / f"{digest}.tar.gz")
            with patch.dict(os.environ, {"SPK_BUILD_DEPENDENCY_ARCHIVES": str(root)}), patch.object(
                worker, "fetch_pinned_source",
            ) as checkout:
                spk_path, _ = worker.build(task, package_workspace, lambda _: None,
                                           lock.fileno(), profile, package_version="1.1-2",
                                           application_archive=digest)
            checkout.assert_not_called()
            with tarfile.open(spk_path, "r:") as spk:
                self.assertIn(b'version="1.1-2"', spk.extractfile("INFO").read())
                self.assertEqual(spk.extractfile("scripts/postinst").read(), start)
                self.assertEqual(spk.extractfile("WIZARD_UIFILES/install_uifile").read(), b"[]")
                for name, content in archive_icons.items():
                    self.assertEqual(spk.extractfile(name).read(), content)
                self.assertNotIn("sspks-application.json", spk.getnames())
                with tarfile.open(fileobj=spk.extractfile("package.tgz"), mode="r:gz") as payload:
                    self.assertEqual(payload.getnames(), ["application"])
                    self.assertEqual(payload.extractfile("application").read(), b"ready")

    def test_managed_workspace_packages_a_staged_payload_without_git(self):
        image = "sha256:" + "a" * 64
        task = {"commitSha": "0" * 40, "repository": "", "source": "WORKSPACE",
                "image": image, "pipelineRevisionId": "recipe"}
        stage = {"stepKey": "app", "executor": "shell", "image": image}
        pipeline = {"id": "recipe", "schemaVersion": 4, "packageStep": "app", "image": image,
                    "template": "shell", "stages": [stage], "serviceScript": "#!/bin/sh\nexit 0\n",
                    "packageInfo": 'package="workspace-fixture"\nversion="1.0-1"\narch="geminilake"\n'}
        with tempfile.TemporaryDirectory() as directory, tempfile.TemporaryFile() as lock:
            workspace = Path(directory)
            payload = workspace / "payload"
            payload.mkdir()
            (payload / "status").write_text("ready", encoding="utf-8")
            evidence = workspace / "fixture-image"
            evidence.write_text(image, encoding="utf-8")

            def prepare(stages, key, root, commit, metadata, environment, *args):
                self.assertEqual(stages, [stage])
                self.assertEqual(key, "app")
                self.assertEqual(root, workspace)
                self.assertEqual(commit, "0" * 40)
                self.assertTrue((metadata / "INFO").is_file())
                self.assertEqual(environment["SPK_WORKER_EMPTY_SOURCE"], "1")
                self.assertEqual(environment["SPK_WORKER_WORKSPACE_PIPELINE"], "1")
                return payload, evidence

            with patch.object(worker, "check_pipeline_images"), patch.object(
                worker, "fetch_pinned_source"
            ) as checkout, patch.object(worker, "run_pipeline_steps", side_effect=prepare):
                result, digest = worker.build(task, workspace, lambda _: None, lock.fileno(), pipeline)
            checkout.assert_not_called()
            self.assertIsNone(digest)
            with tarfile.open(result, "r:") as spk:
                self.assertEqual(spk.extractfile("INFO").read(), pipeline["packageInfo"].encode())
                inner = spk.extractfile("package.tgz").read()
            with tarfile.open(fileobj=io.BytesIO(inner), mode="r:gz") as data:
                self.assertEqual(data.extractfile("status").read(), b"ready")

    def test_split_application_archive_round_trips_through_the_real_packager(self):
        image = "sha256:" + "a" * 64
        task = {"commitSha": "0" * 40, "repository": "", "source": "WORKSPACE",
                "image": image, "pipelineRevisionId": "build"}
        stage = {"stepKey": "app", "executor": "shell", "image": image}
        pipeline = {"id": "build", "schemaVersion": 4, "packageStep": "app", "image": image,
                    "template": "shell", "stages": [stage]}
        info = ('package="split-fixture"\nversion="1.0-1"\narch="geminilake"\n'
                'install_dep_packages="ffmpeg8>=8.1.2-3:Node.js_v22:python314"\n')
        profile = {"id": "pack", "template": "package", "packageInfo": info,
                   "serviceScript": "#!/bin/sh\nexit 0\n"}
        with tempfile.TemporaryDirectory() as directory, tempfile.TemporaryFile() as lock:
            root = Path(directory)
            build_workspace = root / "build"
            build_workspace.mkdir()
            payload = root / "payload"
            payload.mkdir()
            start = payload / "start"
            start.write_text("#!/bin/sh\nexit 0\n", encoding="utf-8")
            start.chmod(0o755)
            (payload / "launch").symlink_to("start")
            evidence = root / "image-evidence"
            evidence.write_text(image, encoding="utf-8")
            with patch.object(worker, "check_pipeline_images"), patch.object(
                worker, "run_pipeline_steps", return_value=(payload, evidence),
            ), patch.object(worker, "assemble_spk") as assemble:
                archive, _ = worker.build(task, build_workspace, lambda _: None,
                                          lock.fileno(), pipeline, application_only=True)
            assemble.assert_not_called()
            digest = hashlib.sha256(archive.read_bytes()).hexdigest()
            archive.rename(root / f"{digest}.tar.gz")
            package_workspace = root / "pack"
            package_workspace.mkdir()
            pack_task = {**task, "pipelineRevisionId": "pack"}
            with patch.dict(os.environ, {"SPK_BUILD_DEPENDENCY_ARCHIVES": str(root)}), patch.object(
                worker, "fetch_pinned_source",
            ) as checkout, patch.object(worker, "run_pipeline_steps") as rebuild, patch.object(
                sspks_package, "run_build_command", wraps=sspks_core.run_build_command,
            ) as execute_packager:
                spk_path, _ = worker.build(pack_task, package_workspace, lambda _: None,
                                           lock.fileno(), profile, application_archive=digest)
            checkout.assert_not_called()
            rebuild.assert_not_called()
            self.assertEqual(execute_packager.call_args.args[1]["TMPDIR"], str(package_workspace))
            with tarfile.open(spk_path, "r:") as spk:
                self.assertEqual(spk.extractfile("INFO").read(), info.encode())
                payload_bytes = spk.extractfile("package.tgz").read()
            with tarfile.open(fileobj=io.BytesIO(payload_bytes), mode="r:gz") as data:
                self.assertEqual(data.extractfile("start").read(), start.read_bytes())
                self.assertTrue(data.getmember("start").mode & 0o100)
                self.assertEqual(data.getmember("launch").linkname, "start")

    def test_payload_icon_cannot_escape_the_packaging_directory(self):
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            payload = root / "payload"
            payload.mkdir()
            outside = root / "outside.png"
            outside.write_bytes(b"outside")
            (payload / "link.png").symlink_to(outside)
            for path in ("../outside.png", str(outside), "link.png"):
                with self.subTest(path=path), self.assertRaisesRegex(ValueError, "build output"):
                    sspks_package.write_payload_icons(payload, path, root)

    @unittest.skipUnless(importlib.util.find_spec("PIL"), "Pillow is required to render package icons")
    def test_assembled_spk_contains_menu_and_upgrade_rules(self):
        profile = {"template": "package", "serviceScript": "#!/bin/sh\nexit 0\n",
                   "packageInfo": "package = 'Demo'\nversion='7.1-2'\narch=\"armv8\"\n"
                                  'dsmuidir="sspks-ui"\ndsmappname="com.sspks.Demo"\nadminport="8184"\n',
                   "upgradePolicy": {"paths": ["data/*.db"], "healthPort": 8184, "healthPath": "/health"}}
        with tempfile.TemporaryDirectory() as directory, tempfile.TemporaryFile() as lock:
            root = Path(directory)
            metadata = sspks_package.prepare_package_metadata(root, profile, None)
            payload = root / "payload"
            payload.mkdir()
            (payload / "private").touch(mode=0o600)
            spk = root / "demo.spk"
            sspks_package.assemble_spk(payload, profile, metadata, spk, lambda stage: None, os.environ, lock.fileno())
            with tarfile.open(spk) as archive:
                self.assertIn(b"data/*.db", archive.extractfile("scripts/sspks-upgrade").read())
                self.assertIn(b"Demo 7.1-2 1 check", archive.extractfile("scripts/start-stop-status").read())
                with tarfile.open(fileobj=archive.extractfile("package.tgz"), mode="r:gz") as content:
                    for dirname in ("sspks-ui", "sspks-ui/images"):
                        self.assertEqual(content.getmember(dirname).mode, 0o755)
                    self.assertEqual(content.getmember("private").mode, 0o600)
                    self.assertEqual(content.getmember("sspks-ui/images/256.png").mode, 0o644)
                    config = json.load(content.extractfile("sspks-ui/config"))
                    self.assertEqual(config[".url"]["com.sspks.Demo"]["port"], "8184")

    def test_dsm_menu_generated_and_existing_visibility_preserved(self):
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            info = 'package="Reader"\nadminport="8184"\nadminurl="web/index.html"\n'
            (root / "INFO").write_text(info + 'dsmuidir="sspks-ui"\ndsmappname="com.sspks.Reader"\n')
            sspks_package.configure_menu(root, root)
            menu = json.loads((root / "sspks-ui/config").read_text())[".url"]["com.sspks.Reader"]
            self.assertEqual((menu["port"], menu["url"], menu["allUsers"]), ("8184", "/web/index.html", False))
            self.assertTrue((root / "sspks-ui/images/72.png").is_file())
            (root / "INFO").write_text(info + 'dsmuidir="ui"\ndsmappname="Existing"\n')
            ui = root / "ui"
            ui.mkdir(mode=0o700)
            (ui / "config").write_text(json.dumps({".url": {"Existing": {"type": "url", "allUsers": True}}}))
            sspks_package.configure_menu(root, root)
            self.assertEqual(ui.stat().st_mode & 0o777, 0o755)
            self.assertTrue(json.loads((ui / "config").read_text())[".url"]["Existing"]["allUsers"])
            (ui / "config").unlink()
            (ui / "config").symlink_to(root / "INFO")
            with self.assertRaises(ValueError):
                sspks_package.configure_menu(root, root)

    def test_payload_icon_is_rendered_at_both_dsm_sizes(self):
        from PIL import Image

        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            payload = root / "payload"
            (payload / "public").mkdir(parents=True)
            metadata = root / "metadata"
            metadata.mkdir()
            icon_path = payload / "public" / "logo.png"
            Image.new("RGB", (512, 256), (98, 50, 210)).save(icon_path)
            sspks_package.write_payload_icons(payload, "public/logo.png", metadata)
            for name, side in sspks_core.PACKAGE_ICONS:
                with Image.open(metadata / name) as icon:
                    self.assertEqual(icon.size, (side, side))
                    self.assertEqual(icon.getpixel((side // 2, side // 2)), (98, 50, 210, 255))
                    self.assertEqual(icon.getpixel((0, 0))[3], 0)
            icon_path.write_bytes(bytes(sspks_core.MAX_ICON_BYTES + 1))
            with self.assertRaisesRegex(ValueError, "exceeds 256 KiB"):
                sspks_package.write_payload_icons(payload, "public/logo.png", metadata)

    def test_service_and_configured_upgrade_script_must_match_the_revision(self):
        application = io.BytesIO()
        with tarfile.open(fileobj=application, mode="w:gz") as archive:
            write_entry(archive, "application", b"payload")
        info = b'package="Example"\n'
        service = b"#!/bin/sh\nexit 0\n"
        upgrade = b"#!/bin/sh\nprintf upgraded\n"
        with tempfile.TemporaryDirectory() as directory:
            metadata = Path(directory)
            (metadata / "scripts").mkdir()
            (metadata / "INFO").write_bytes(info)
            (metadata / "scripts" / "start-stop-status").write_bytes(service)
            (metadata / "scripts" / "preupgrade").write_bytes(upgrade)
            artifact = metadata / "candidate.spk"
            for outcome, service_content, upgrade_content in (
                    ("matches", service, upgrade),
                    ("changed service", service.replace(b"0", b"1"), upgrade),
                    ("changed hook", service, upgrade.replace(b"upgraded", b"modified")),
                    ("missing hook", service, None)):
                with self.subTest(outcome=outcome):
                    with tarfile.open(artifact, "w") as spk:
                        write_entry(spk, "INFO", info)
                        write_entry(spk, "package.tgz", application.getvalue())
                        write_entry(spk, "scripts/start-stop-status", service_content, 0o755)
                        if upgrade_content is not None:
                            write_entry(spk, "scripts/preupgrade", upgrade_content, 0o755)
                    if outcome == "matches":
                        sspks_package.validate_spk(artifact, metadata, native=True)
                    else:
                        with self.assertRaisesRegex(ValueError, "scripts/"):
                            sspks_package.validate_spk(artifact, metadata, native=True)


if __name__ == "__main__":
    unittest.main()
