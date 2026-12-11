import gzip
import hashlib
import importlib.util
import io
import json
import lzma
import os
import struct
import subprocess
import sys
import tarfile
import tempfile
import threading
import time
import unittest
import zlib
from pathlib import Path
from types import SimpleNamespace
from unittest.mock import Mock, patch


spec = importlib.util.spec_from_file_location(
    "sspks_build_worker", Path(__file__).with_name("build-worker.py")
)
worker = importlib.util.module_from_spec(spec)
sys.modules[spec.name] = worker
spec.loader.exec_module(worker)


def write_entry(archive, name, content, mode=0o644):
    entry = tarfile.TarInfo(name)
    entry.size = len(content)
    entry.mode = mode
    archive.addfile(entry, io.BytesIO(content))


class BuildKitCapabilityTest(unittest.TestCase):
    def test_schema_requires_enabled_and_verified_builder(self):
        with patch.object(worker, "supports_pipeline", return_value=True), patch.object(
                worker.importlib.util, "find_spec", return_value=object()), patch.dict(os.environ, {}, clear=True), patch.object(
                worker.subprocess, "run") as probe:
            self.assertEqual(worker.worker_schema_version(), 13)
            probe.assert_not_called()
            os.environ["SPK_BUILDKIT_IMAGE"] = "sha256:" + "a" * 64
            probe.return_value.returncode = 1
            self.assertEqual(worker.worker_schema_version(), 13)
            probe.return_value.returncode = 0
            self.assertEqual(worker.worker_schema_version(), 14)
            probe.side_effect = subprocess.TimeoutExpired("docker", 8)
            self.assertEqual(worker.worker_schema_version(), 13)


class SourceTransportTest(unittest.TestCase):
    def test_public_fetch_retries_interrupted_transfers_under_the_same_deadline(self):
        command = ["git", "fetch", "https://example.test/org/repo", "a" * 40]
        log = Path("fetch-source.log")
        stalled = subprocess.CalledProcessError(128, command, output=b"Operation too slow.")
        disconnected = subprocess.CalledProcessError(128, command, output=b"Empty reply from server")
        with patch.object(worker, "run_build_command", side_effect=[stalled, disconnected, None]) as run, patch.object(
                worker.time, "monotonic", side_effect=[100, 101, 114, 115, 130, 131]):
            worker.fetch_public_git(command, {}, 3, log)

        self.assertEqual([call.kwargs["timeout"] for call in run.call_args_list], [599, 585, 569])
        self.assertEqual([call.args[0] for call in run.call_args_list], [command, command, command])

    def test_public_fetch_does_not_retry_a_missing_repository(self):
        command = ["git", "fetch"]
        missing = subprocess.CalledProcessError(128, command, output=b"repository not found")
        with patch.object(worker, "run_build_command", side_effect=missing) as run:
            with self.assertRaises(subprocess.CalledProcessError):
                worker.fetch_public_git(command, {}, 3, Path("fetch-source.log"))
        self.assertEqual(run.call_count, 1)

    def test_public_fetch_retries_interrupted_tls_and_tcp_connections(self):
        command = ["git", "fetch"]
        for message in (b"GnuTLS recv error (-110): The TLS connection was non-properly terminated.",
                        b"Failed to connect to github.com port 443 after 133937 ms: Could not connect to server"):
            with self.subTest(message=message), patch.object(worker, "run_build_command", side_effect=[
                    subprocess.CalledProcessError(128, command, output=message), None]) as run:
                worker.fetch_public_git(command, {}, 3, Path("fetch-source.log"))
                self.assertEqual(run.call_count, 2)

    def test_worker_stops_before_retrying_a_revoked_lease(self):
        command = ["git", "fetch"]
        cancelled = threading.Event()

        def revoke(*args, **kwargs):
            cancelled.set()
            raise subprocess.CalledProcessError(128, command, output=b"curl 56 Read failure")

        state = worker.BUILD_CANCELLED.set(cancelled)
        try:
            with patch.object(worker, "run_build_command", side_effect=revoke) as run:
                with self.assertRaises(worker.BuildLeaseRevoked):
                    worker.fetch_public_git(command, {}, 3, Path("fetch-source.log"))
                self.assertEqual(run.call_count, 1)
        finally:
            worker.BUILD_CANCELLED.reset(state)

    def test_command_error_only_reports_output_from_the_current_attempt(self):
        command = [sys.executable, "-c", "import sys; print('repository not found'); sys.exit(128)"]
        with tempfile.TemporaryDirectory() as directory, tempfile.TemporaryFile() as lock:
            log = Path(directory) / "fetch-source.log"
            log.write_bytes(b"Operation too slow.\n")
            with patch.object(worker.sys, "stdout", SimpleNamespace(buffer=io.BytesIO())):
                with self.assertRaises(subprocess.CalledProcessError) as caught:
                    worker.run_build_command(command, os.environ, lock.fileno(), log, timeout=10)
            self.assertEqual(caught.exception.output, b"repository not found\n")
            self.assertEqual(log.read_bytes(), b"Operation too slow.\nrepository not found\n")

    def test_worker_uses_the_source_archive_after_public_github_transport_failure(self):
        commit = "a" * 40
        task = {"repository": "https://github.com/example/repo.git", "commitSha": commit}
        failure = subprocess.TimeoutExpired(["git", "fetch"], 90)
        with tempfile.TemporaryDirectory() as directory, patch.dict(os.environ, {}, clear=True), patch.object(
                worker.subprocess, "run"), patch.object(worker, "fetch_public_git", side_effect=failure), patch.object(
                worker, "prepare_github_source") as prepare:
            workspace = Path(directory)
            environment = {}
            worker.fetch_pinned_source(task, workspace, environment, 5, None)
            prepare.assert_called_once_with("example", "repo", commit, workspace, environment, 5, worker.SOURCE_ARCHIVE_TIMEOUT)

            prepare.reset_mock()
            with self.assertRaises(subprocess.TimeoutExpired):
                worker.fetch_pinned_source(task, workspace, environment, 5, None, require_git_checkout=True)
            prepare.assert_not_called()

            task["gitFetchSettings"] = {"timeoutSeconds": 320, "lowSpeedSeconds": 42,
                                        "maxAttempts": 2, "archiveFallback": False,
                                        "archiveTimeoutSeconds": 78}
            with patch.object(worker, "fetch_public_git", side_effect=failure) as direct:
                with self.assertRaises(subprocess.TimeoutExpired):
                    worker.fetch_pinned_source(task, workspace, environment, 5, None)
                self.assertIn("http.lowSpeedTime=42", direct.call_args.args[0])
                self.assertEqual(direct.call_args.args[-2:], (320, 2))
            prepare.assert_not_called()
            task["repository"] = "https://git.example.test/example/repo"
            prepare.reset_mock()
            with self.assertRaises(subprocess.TimeoutExpired):
                worker.fetch_pinned_source(task, workspace, environment, 5, None)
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

        with tempfile.TemporaryFile() as lock, patch.object(worker, "read_github_source", side_effect=read):
            worker.prepare_github_source("example", "repo", self.commit, self.workspace,
                                         self.environment, lock.fileno())

    def test_imports_only_the_verified_git_tree_and_keeps_file_modes(self):
        self.prepare(self.archive)
        self.assertEqual(self.environment["SPK_WORKER_VERIFIED_TREE"], self.tree)
        self.assertEqual(self.environment["SPK_WORKER_VERIFIED_MTIME"], "2026-12-07T00:00:00Z")
        data = self.git(["-C", str(self.workspace), "archive", "--format=tar",
                         "--mtime=2026-12-07T00:00:00Z", self.tree])
        with tarfile.open(fileobj=io.BytesIO(data), mode="r:") as archive:
            self.assertEqual(archive.getmember("scripts/test.sh").mode & 0o111, 0o111)
            self.assertEqual(archive.getmember("test-link").linkname, "scripts/test.sh")
        self.assertEqual(worker.read_source_icon(self.workspace, self.commit, "scripts/test.sh", self.environment),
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
                with self.assertRaisesRegex(ValueError, reason):
                    self.prepare(output.getvalue())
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
        with tempfile.TemporaryFile() as lock, patch.object(worker, "read_github_source") as network:
            worker.restore_source_archive(task, digest, self.workspace, self.environment, lock.fileno())
            self.assertEqual(self.environment["SPK_WORKER_VERIFIED_TREE"], self.tree)
            wrong_commit = self.workspace.parent / "wrong"
            wrong_commit.mkdir()
            with self.assertRaisesRegex(ValueError, "different repository or commit"):
                worker.restore_source_archive({**task, "commitSha": "b" * 40}, digest,
                                              wrong_commit, self.environment, lock.fileno())
            network.assert_not_called()


class NodeBuildScriptTest(unittest.TestCase):
    def test_node_executors_forward_a_script_name_only_when_configured(self):
        for template in ("npm", "pnpm"):
            with self.subTest(template=template):
                executor = worker.STEP_EXECUTORS[template]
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
            self.assertIsNone(worker.request(password, "/claim"))
            command = run.call_args.args[0]
            self.assertIn("https://workers.example:8443/api/worker/builds/claim", command)
            self.assertNotIn(password, " ".join(command))
            self.assertEqual(run.call_args.kwargs["input"], f'user = "worker-east:{password}"\n')

    def test_worker_uses_loopback_by_default_and_restricts_remote_origins(self):
        with patch.dict(os.environ, {"SPK_WORKER_API_PORT": "8091"}, clear=True):
            self.assertEqual(worker.worker_api(), ("spk-worker", "http://127.0.0.1:8091"))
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
                    worker.worker_api()


class BuildImagePreparationTest(unittest.TestCase):
    image = "registry.example.test/image@sha256:" + "a" * 64
    image_id = "sha256:" + "b" * 64

    def test_pulls_pinned_image_and_verifies_local_amd64_manifest(self):
        with patch.object(subprocess, "run", side_effect=[
            subprocess.CompletedProcess([], 1, "", ""),
            subprocess.CompletedProcess([], 0, "", ""),
            subprocess.CompletedProcess([], 0, self.image_id + " linux/amd64\n", ""),
        ]) as run:
            self.assertEqual(worker.prepare_image(self.image), {"actualImageId": self.image_id})
            self.assertEqual(
                run.call_args_list[1].args[0],
                ["docker", "pull", "--platform", "linux/amd64", self.image],
            )

    def test_rejects_other_architecture_before_using_cached_image(self):
        with patch.object(subprocess, "run", side_effect=[
            subprocess.CompletedProcess([], 0, self.image_id + " linux/arm64", ""),
            subprocess.CompletedProcess([], 1, "", "platform unavailable"),
        ]) as run:
            self.assertEqual(worker.prepare_image(self.image), {"failure": "WRONG_PLATFORM"})
            self.assertEqual(run.call_count, 2)

    def test_cached_multi_platform_image_uses_the_amd64_configuration(self):
        index_id = "sha256:" + "c" * 64
        with patch.object(subprocess, "run", side_effect=[
            subprocess.CompletedProcess([], 0, index_id + " /", ""),
            subprocess.CompletedProcess([], 0, self.image_id + " linux/amd64", ""),
        ]) as run:
            self.assertEqual(worker.prepare_image(self.image), {"actualImageId": self.image_id})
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
            self.assertEqual(worker.prepare_image(self.image), {"actualImageId": self.image_id})
            self.assertEqual(run.call_args_list[2].args[0],
                             ["docker", "pull", "--platform", "linux/amd64", self.image])

    def test_registry_failure_does_not_expose_daemon_output(self):
        with patch.object(subprocess, "run", side_effect=[
            subprocess.CompletedProcess([], 1, "", ""),
            subprocess.CompletedProcess([], 1, "", "unauthorized: fixture-credential"),
        ]):
            self.assertEqual(worker.prepare_image(self.image), {"failure": "REGISTRY_AUTH"})


class BuildPreflightTest(unittest.TestCase):
    def test_reports_disk_pressure_before_claiming_and_reports_recovery(self):
        with tempfile.TemporaryDirectory() as directory:
            run = Mock()
            report = Mock()
            state = Path(directory)
            with patch.object(worker, "worker_state", return_value=(state, "fixture")), patch.object(
                    worker, "check_build_environment"), patch.object(worker, "remove_interrupted_work"), patch.dict(
                    os.environ, {"SPK_WORKER_MIN_FREE_BYTES": "2048"}):
                with patch.object(worker.shutil, "disk_usage", return_value=SimpleNamespace(free=512)):
                    with self.assertRaises(worker.PreflightFailure):
                        worker.in_worker_workspace(run, report)
                    report.assert_called_once_with({"state": "DISK_LOW", "freeBytes": 512, "minimumFreeBytes": 2048})
                    run.assert_not_called()
                report.reset_mock()
                with patch.object(worker.shutil, "disk_usage", return_value=SimpleNamespace(free=4096)):
                    worker.in_worker_workspace(run, report)
                    report.assert_called_once_with({"state": "READY", "freeBytes": 4096, "minimumFreeBytes": 2048})
                    run.assert_called_once()

    def test_does_not_claim_build_until_the_memory_reserve_is_available(self):
        with tempfile.TemporaryDirectory() as directory:
            run = Mock()
            report = Mock()
            state = Path(directory)
            with patch.object(worker, "worker_state", return_value=(state, "fixture")), patch.object(
                    worker, "check_build_environment"), patch.object(worker, "remove_interrupted_work"), patch.object(
                    worker.shutil, "disk_usage", return_value=SimpleNamespace(free=4096)), patch.dict(os.environ, {
                        "SPK_WORKER_MIN_FREE_BYTES": "2048", "SPK_WORKER_MIN_AVAILABLE_MEMORY_BYTES": "2048",
                    }), patch.object(worker.Path, "read_text", side_effect=[
                        "MemFree: 100 kB\nMemAvailable: 1 kB\n", "MemAvailable: 2 kB\n", FileNotFoundError(),
                    ]):
                with self.assertRaises(worker.PreflightFailure):
                    worker.in_worker_workspace(run, report)
                report.assert_called_once_with({"state": "MEMORY_LOW", "availableMemoryBytes": 1024,
                                                "minimumAvailableMemoryBytes": 2048})
                run.assert_not_called()
                report.reset_mock()
                worker.in_worker_workspace(run, report)
                report.assert_called_once_with({"state": "READY", "freeBytes": 4096, "minimumFreeBytes": 2048,
                                                "availableMemoryBytes": 2048, "minimumAvailableMemoryBytes": 2048})
                run.assert_called_once()
                report.reset_mock()
                run.reset_mock()
                with self.assertRaises(worker.PreflightFailure):
                    worker.in_worker_workspace(run, report)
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
            self.assertIsNone(worker.docker_load_archive(archive, output, pinned, time.monotonic() + 20))
            with tarfile.open(output) as checked:
                manifest = json.load(checked.extractfile("manifest.json"))
                self.assertIsNone(manifest[0]["RepoTags"])
                self.assertEqual(checked.extractfile("layers/0/layer.tar").read(), layer_bytes)
            dump(layer_bytes[:-1] + b"!")
            with self.assertRaisesRegex(ValueError, "layer digest mismatch"):
                worker.docker_load_archive(archive, output, pinned, time.monotonic() + 20)

class RepositorySpkValidationTest(unittest.TestCase):
    def test_server_native_policy_rejection_closes_upload_as_failed(self):
        with tempfile.TemporaryDirectory() as directory:
            workspace = Path(directory)
            result = {"phaseTrace": ["claimed:0", "validate-spk:1", "upload-spk:2"],
                      "recipeSha256": "b" * 64}
            with patch.object(worker, "execute_attempt", return_value=(workspace / "package.spk", result)), \
                    patch.object(worker, "request", side_effect=[worker.WorkerApiError(400, "0040020"), None]) as report:
                worker.run_claimed_task("fixture", workspace, {}, {"id": "native-policy"},
                                        "lease", 0, lambda phase: None)
            path, fields = report.call_args.args[1:]
            self.assertEqual(path, "/native-policy/finish")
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
            "image": "example/spk:fixture",
        }
        cases.update({
            "docker dependency": valid,
            "docker project": valid,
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

                def complete_build(command, environment, lock_fd, log_path, timeout=None):
                    if command[0] == "git":
                        return
                    with tarfile.open(command[4], "w") as archive:
                        info = b'package="Example"\n'
                        if case == "docker dependency":
                            info += b'install_dep_packages=ContainerManager\ninstall_dep_packages="python312"\n'
                        write_entry(archive, "./INFO", info)
                        write_entry(archive, "./package.tgz", content)
                        if case in {"docker project", "permitted docker project"}:
                            write_entry(archive, "./conf/resource", b'{"docker-project":{"projects":[]}}')
                        if case in dependency_files:
                            write_entry(archive, "./conf/PKG_DEPS", dependency_files[case])
                    Path(command[5]).write_text("b" * 64)

                with patch.object(worker.subprocess, "run"), patch.object(
                    worker, "run_build_command", complete_build
                ):
                    artifact, result = worker.execute_attempt(
                        workspace, task, None, None, lambda: None, 0,
                        native_package_required=case != "permitted docker project",
                    )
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
                with self.assertRaisesRegex(worker.DependencyArchiveError, "archive is missing"):
                    worker.stage_dependency_directory(workspace, 1, digest, environment, time.monotonic() + 20)
                archive_file.write_bytes(b"different data")
                with self.assertRaisesRegex(worker.DependencyArchiveError, "SHA-256 mismatch"):
                    worker.stage_dependency_directory(workspace, 1, digest, environment, time.monotonic() + 20)
                archive_file.write_bytes(archive_bytes.getvalue())
                cache = worker.stage_dependency_directory(workspace, 1, digest, environment, time.monotonic() + 20)
            self.assertEqual((cache / "input.txt").read_bytes(), b"pinned dependency")


class BuildCancellationTest(unittest.TestCase):
    def test_cancel_interrupts_a_silent_process(self):
        event = threading.Event()
        token = worker.BUILD_CANCELLED.set(event)
        timer = threading.Timer(0.1, event.set)
        try:
            with tempfile.TemporaryDirectory() as directory, open(os.devnull, "rb") as lock:
                path = Path(directory) / "completed"
                timer.start()
                with self.assertRaises(worker.BuildLeaseRevoked):
                    worker.run_build_command(
                        [sys.executable, "-c", "import pathlib, sys, time; time.sleep(3); pathlib.Path(sys.argv[1]).touch()", str(path)],
                        os.environ,
                        lock.fileno(),
                        Path(directory) / "build.log",
                    )
                self.assertFalse(path.exists())
        finally:
            timer.cancel()
            worker.BUILD_CANCELLED.reset(token)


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
            path = worker.stage_log_report(workspace, [
                "custom-stage-1:10", "custom-stage-2:20", "custom-stage-3:30",
            ])
            self.assertEqual(path.name, "build-stage-report.json")
            self.assertLessEqual(path.stat().st_size, worker.BUILD_LOG_LIMIT)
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
            worker.run_build_command(
                [sys.executable, "-c", "print('early'); print('x' * 280000); print('last')"],
                os.environ,
                lock_fd,
                workspace / "build-spk.log",
            )
            return workspace / "package.spk", None

        with tempfile.TemporaryDirectory() as directory, open(os.devnull, "rb") as lock:
            workspace = Path(directory)
            with open(os.devnull, "w") as quiet, patch.object(worker.sys, "stdout", quiet), patch.object(
                    worker, "build", build):
                _, result = worker.execute_attempt(
                    workspace, {"id": "archive-fixture"}, None, None, lambda: None, lock.fileno(),
                )
            archive = gzip.decompress((workspace / worker.ARCHIVE_LOG_NAME).read_bytes())
            self.assertIn(b"early\n" + b"x" * 280000 + b"\nlast\n", archive)
            self.assertIn(b"--- build-spk", archive)
            preview = worker.stage_log_report(workspace, result["phaseTrace"]).read_bytes()
            self.assertIn(b"[Earlier build output omitted]", preview)
            self.assertIn(b"last", preview)
            self.assertNotIn(b"early", preview)

    def test_archive_is_bounded_and_reports_truncation(self):
        stream = io.BytesIO()
        transcript = worker.BuildTranscript(stream, remaining=4)
        transcript.write(b"abcdefgh")
        transcript.write(b"later")
        self.assertEqual(stream.getvalue(), b"abcd" + worker.ARCHIVE_LIMIT_NOTICE)


class ManagedSpkValidationTest(unittest.TestCase):
    def test_uploaded_bundle_preserves_dsm_files_and_approved_version(self):
        task = {"commitSha": "0" * 40, "repository": "", "source": "WORKSPACE",
                "pipelineRevisionId": "pack"}
        profile = {"id": "pack", "template": "package",
                   "packageInfo": 'package="fixture"\nversion="1.0-1"\narch="x86_64"\n',
                   "serviceScript": "#!/bin/sh\nexit 0\n"}
        start = b"#!/bin/sh\nexit 42\n"
        text_chunk = b"tEXtSource\x00uploaded application"
        marker = struct.pack(">I", len(text_chunk) - 4) + text_chunk + struct.pack(">I", zlib.crc32(text_chunk))
        archive_icons = {}
        for name, side in worker.PACKAGE_ICONS:
            default_icon = (worker.INSTALL_DIR / f"default-package-icon-{side}.png").read_bytes()
            archive_icons[name] = default_icon[:-12] + marker + default_icon[-12:]  # Before IEND.
        with tempfile.TemporaryDirectory() as directory, tempfile.TemporaryFile() as lock:
            root = Path(directory)
            package_workspace = root / "workspace"
            package_workspace.mkdir()
            archive = root / "upload.tar.gz"
            with tarfile.open(archive, "w:gz") as bundle:
                write_entry(bundle, "sspks-application.json", json.dumps({
                    "schemaVersion": 1, "packageId": "fixture", "version": "1.1-2",
                }).encode())
                write_entry(bundle, "payload/application", b"ready")
                write_entry(bundle, "dsm/scripts/postinst", start, mode=0o755)
                write_entry(bundle, "dsm/conf/privilege", b'{"defaults":{"run-as":"package"}}')
                write_entry(bundle, "dsm/WIZARD_UIFILES/install_uifile", b"[]")
                for name, content in archive_icons.items():
                    write_entry(bundle, "dsm/" + name, content)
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
                worker, "run_build_command", wraps=worker.run_build_command,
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
                    worker.write_payload_icons(payload, path, root)

    @unittest.skipUnless(importlib.util.find_spec("PIL"), "Pillow is required to render package icons")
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
            worker.write_payload_icons(payload, "public/logo.png", metadata)
            for name, side in worker.PACKAGE_ICONS:
                with Image.open(metadata / name) as icon:
                    self.assertEqual(icon.size, (side, side))
                    self.assertEqual(icon.getpixel((side // 2, side // 2)), (98, 50, 210, 255))
                    self.assertEqual(icon.getpixel((0, 0))[3], 0)
            icon_path.write_bytes(bytes(worker.MAX_ICON_BYTES + 1))
            with self.assertRaisesRegex(ValueError, "exceeds 256 KiB"):
                worker.write_payload_icons(payload, "public/logo.png", metadata)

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
                        worker.validate_spk(artifact, metadata, native=True)
                    else:
                        with self.assertRaisesRegex(ValueError, "scripts/"):
                            worker.validate_spk(artifact, metadata, native=True)


if __name__ == "__main__":
    unittest.main()
