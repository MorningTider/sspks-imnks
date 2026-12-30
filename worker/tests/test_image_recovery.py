"""Exercise image self-repair against in-memory Docker archives and fake daemons only."""

from contextlib import ExitStack
import hashlib
import io
import json
import os
from pathlib import Path
import subprocess
import tarfile
import tempfile
import time
import unittest
from unittest.mock import Mock, patch

from sspks.build.sspks_steps import check_pipeline_images
from sspks.sources import sspks_image_recovery as repair
from sspks.sources.sspks_resources import POLICY


def write_entry(archive, name, content):
    entry = tarfile.TarInfo(name)
    entry.size = len(content)
    archive.addfile(entry, io.BytesIO(content))


def fixture():
    layer = b"sample"
    config = json.dumps({"os": "linux", "architecture": "amd64", "rootfs": {
        "type": "layers", "diff_ids": ["sha256:" + hashlib.sha256(layer).hexdigest()]}}).encode()
    image = "sha256:" + hashlib.sha256(config).hexdigest()
    stream = io.BytesIO()
    with tarfile.open(fileobj=stream, mode="w") as blob:
        write_entry(blob, "manifest.json", json.dumps([{
            "Config": "config", "RepoTags": ["demo:private"], "Layers": ["layer"],
        }]).encode())
        write_entry(blob, "config", config)
        write_entry(blob, "layer", layer)
    return image, stream.getvalue()


class RecoveryTest(unittest.TestCase):
    def setUp(self):
        stack = ExitStack()
        self.addCleanup(stack.close)
        root = Path(stack.enter_context(tempfile.TemporaryDirectory()))
        self.root = root / "cache"
        self.work = root / "work"
        self.work.mkdir()
        self.image, self.content = fixture()
        self.available = True
        self.environment = {"SPK_WORKER_TASK_ID": "b" * 36}
        stack.enter_context(patch.dict(os.environ, SPK_WORKER_RESOURCE_ROOT=str(self.root),
                                       SPK_WORKER_MIN_FREE_BYTES="1", SPK_WORKER_TARGET_PLATFORM="linux/amd64"))
        self.commands = []
        stack.enter_context(patch.object(subprocess, "run", side_effect=self.docker))

    def docker(self, command, **options):
        self.commands.append(command)
        if command[:3] == ["docker", "image", "inspect"]:
            if "{{.Size}}" in command:
                return subprocess.CompletedProcess(command, 0, "4096")
            return subprocess.CompletedProcess(command, 0 if self.available else 1, self.image + " linux/amd64")
        if command[:3] == ["docker", "image", "save"]:
            options["stdout"].write(self.content)
        elif command[:3] == ["docker", "image", "load"]:
            with tarfile.open(command[-1]) as archive:
                self.assertIsNone(json.load(archive.extractfile("manifest.json"))[0]["RepoTags"])
            self.available = True
        else:
            self.fail(f"Unexpected Docker operation {command}")
        return subprocess.CompletedProcess(command, 0)

    def check(self):
        check_pipeline_images([self.image, self.image], self.environment, self.work, Mock(),
                              deadline=time.monotonic() + 30)

    def test_backup_restore_and_repeat_do_not_change_repo_tags(self):
        self.check()
        self.available = False
        self.check()
        self.check()
        self.assertTrue(self.available)
        self.assertEqual(sum(command[2] == "save" for command in self.commands), 1)
        self.assertEqual(sum(command[2] == "load" for command in self.commands), 1)
        lines = (self.work / "prepare-toolchain.log").read_text().splitlines()
        self.assertTrue(any("restored" in line for line in lines), lines)
        self.assertTrue(all(line.startswith("Environment recovery: ") for line in lines))

    def test_changed_layer_never_reaches_load(self):
        self.check()
        archive = next(self.root.rglob("*.tar"))
        archive.write_bytes(archive.read_bytes().replace(b"sample", b"alter!"))
        self.available = False
        with self.assertRaises(subprocess.CalledProcessError):
            self.check()
        self.assertFalse(any(command[2] == "load" for command in self.commands))

    def test_builder_maintenance_restores_before_claim_without_a_job(self):
        with patch.dict(os.environ, SPK_BUILDKIT_IMAGE=self.image), patch("builtins.print"):
            repair.maintain_builder()
            self.available = False
            repair.maintain_builder()
        self.assertTrue(self.available)
        self.assertEqual(sum(command[2] == "load" for command in self.commands), 1)

    def test_backup_budget_and_failed_save_leave_no_broken_archive(self):
        with patch.dict(os.environ, SPK_WORKER_IMAGE_BACKUP_MIB="0"):
            self.check()
        self.assertFalse(any(command[2] == "save" for command in self.commands))
        self.content = b"invalid image"
        self.check()
        self.assertEqual(list(self.root.rglob("*.tar")), [])
        self.assertTrue(self.available)

    def test_wrong_architecture_is_a_failure_without_recovery(self):
        with patch("sspks.build.sspks_steps.inspect_cached_image", return_value=(None, self.image, "linux/arm64")), \
                self.assertRaises(subprocess.CalledProcessError):
            self.check()
        self.assertFalse(self.commands)
        self.assertIn("Environment recovery:", (self.work / "check-image.log").read_text())

    def test_phase_order_for_plain_and_automatic_jobs(self):
        for automatic in (False, True):
            with self.subTest(automatic=automatic), tempfile.TemporaryDirectory(dir=self.work) as temp:
                workspace = Path(temp)
                self.available = False
                phases = []
                if automatic:
                    phases.append("prepare-toolchain")
                    (workspace / "prepare-toolchain.log").write_text("probed\n")
                with self.assertRaises(subprocess.CalledProcessError):
                    check_pipeline_images([self.image], self.environment, workspace, phases.append)
                self.assertEqual(phases, ["prepare-toolchain", "check-image"])
                self.assertIn("Environment recovery: Pinned image", (workspace / "check-image.log").read_text())

    def test_offline_archive_requires_matching_configuration(self):
        root = self.work / "offline"
        root.mkdir()
        self.available = False
        with patch.dict(os.environ, SPK_BUILD_IMAGE_ARCHIVES=str(root)):
            location = root / (self.image[7:] + ".tar")
            location.write_bytes(b"invalid")
            with self.assertRaises(subprocess.CalledProcessError):
                self.check()
            location.write_bytes(self.content)
            self.check()
        self.assertTrue(self.available)

    def test_no_auto_pull_from_unknown_source_or_replay(self):
        self.available = False
        with patch.object(repair, "prepare_image") as prepare:
            for requested in (self.image, "unapproved.example/demo@sha256:" + "a" * 64):
                with self.subTest(requested=requested), self.assertRaises(subprocess.CalledProcessError):
                    check_pipeline_images([requested], self.environment, self.work, Mock())
            prepare.assert_not_called()

    def test_only_a_verified_mapping_can_retry_transient_failures(self):
        source = "registry.example/fixture@sha256:" + "c" * 64
        self.available = False
        repair.remember_origin(source, self.image)
        token = POLICY.set({"maxAttempts": 2})
        self.addCleanup(POLICY.reset, token)
        with patch.object(repair, "prepare_image") as prepare, patch("time.sleep"), patch.dict(
            os.environ, SPK_BUILD_IMAGE_REGISTRIES="registry.example", SPK_TOOLCHAIN_PUBLIC_ENABLED="true"
        ):
            prepare.return_value = {"failure": "REGISTRY_UNAVAILABLE"}
            with self.assertRaises(subprocess.CalledProcessError):
                self.check()
            self.assertEqual(prepare.call_count, 2)
            prepare.reset_mock()
            prepare.return_value = {"failure": "REGISTRY_AUTH"}
            with self.assertRaises(subprocess.CalledProcessError):
                self.check()
            self.assertEqual(prepare.call_count, 1)
            prepare.reset_mock()
            with patch.dict(self.environment, SPK_WORKER_REPLAY="1"):
                with self.assertRaises(subprocess.CalledProcessError):
                    self.check()
            prepare.assert_not_called()


    def test_damaged_archive_is_replaced_while_original_is_available(self):
        self.check()
        archive = next(self.root.rglob("*.tar"))
        clean = archive.read_bytes()
        archive.write_bytes(clean.replace(b"sample", b"alter!"))
        self.check()
        self.assertEqual(archive.read_bytes(), clean)
        self.assertEqual(sum(cmd[2] == "save" for cmd in self.commands), 2)
        self.available = False
        self.check()
        self.assertTrue(self.available)

    def test_idle_audit_checks_unchanged_backups_and_never_replaces_on_failure(self):
        self.check()
        archive = next(self.root.rglob("*.tar"))
        with patch.object(repair, "docker_load_archive", wraps=repair.docker_load_archive) as verify:
            repair.audit_backups()
            verify.assert_not_called()
            with patch.object(time, "time", return_value=time.time() + 90000):
                repair.audit_backups()
                verify.assert_called_once()
        archive.write_bytes(b"damaged")
        self.content = b"bad export"
        with patch("builtins.print") as report:
            repair.audit_backups()
            self.assertTrue(report.called)
        self.assertEqual(archive.read_bytes(), b"damaged")
        self.assertFalse(any(cmd[2] == "load" for cmd in self.commands))

    def test_archive_symlink_is_not_read_or_overwritten(self):
        self.check()
        archive = next(self.root.rglob("*.tar"))
        moved = archive.rename(archive.with_suffix(".moved"))
        archive.symlink_to(moved)
        self.check()
        self.assertTrue(archive.is_symlink())
        self.assertEqual(sum(cmd[2] == "save" for cmd in self.commands), 1)
