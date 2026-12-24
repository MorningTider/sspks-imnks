"""Validate architecture advertisement, Docker evidence and ELF machine codes."""

import io
import tarfile
import os
from pathlib import Path
import subprocess
import tempfile
import unittest
from unittest.mock import patch

from sspks_core import host_architecture, worker_target_platform
from sspks_package import verify_runtime_elf
import sspks_native
import sspks_images
from test_container_recipes import elf_fixture


class WorkerArchitectureTest(unittest.TestCase):
    def test_arm_host_requires_explicit_target(self):
        with patch("platform.machine", return_value="aarch64"), patch.dict(os.environ, {}, clear=True):
            self.assertEqual("arm64", host_architecture())
            self.assertEqual("linux/amd64", worker_target_platform())
            os.environ["SPK_WORKER_TARGET_PLATFORM"] = "linux/arm64"
            self.assertEqual("linux/arm64", worker_target_platform())
            with patch("platform.machine", return_value="x86_64"), self.assertRaises(ValueError):
                worker_target_platform()

    def test_shell_refuses_to_advertise_arm_on_x86(self):
        with tempfile.TemporaryDirectory() as directory:
            uname = Path(directory) / "uname"
            uname.write_text("#!/bin/sh\necho x86_64\n")
            uname.chmod(0o755)
            script = Path(__file__).with_name("build-spk.sh")
            probe = subprocess.run(["bash", str(script), "--check-runtime"], env={
                "PATH": directory + os.pathsep + os.environ["PATH"], "SPK_WORKER_TARGET_PLATFORM": "linux/arm64",
            }, capture_output=True, text=True)
            self.assertEqual(2, probe.returncode)
            self.assertIn("ARM64 host", probe.stderr)

    def test_selects_arm_variant_of_multiarch_image(self):
        image = "sha256:" + "a" * 64
        with patch("platform.machine", return_value="arm64"), patch.dict(
            os.environ, {"SPK_WORKER_TARGET_PLATFORM": "linux/arm64"}
        ), patch.object(subprocess, "run", side_effect=[
            subprocess.CompletedProcess([], 0, image + " linux/amd64", ""),
            subprocess.CompletedProcess([], 0, image + " linux/arm64", ""),
        ]) as run:
            self.assertEqual("linux/arm64", sspks_images.inspect_cached_image(image)[2])
            self.assertEqual(["--platform", "linux/arm64"], run.call_args.args[0][3:5])

    def test_package_stream_rejects_foreign_library(self):
        archive = io.BytesIO()
        with tarfile.open(fileobj=archive, mode="w") as output:
            library = tarfile.TarInfo("runtime/lib/libexample.so.1")
            library.mode = 0o644
            content = elf_fixture()
            library.size = len(content)
            output.addfile(library, io.BytesIO(content))
        archive.seek(0)
        with tarfile.open(fileobj=archive, mode="r|") as payload, self.assertRaises(ValueError):
            verify_runtime_elf(payload, payload.next(), "linux/arm64")

    def test_arm_export_rejects_x86_elf(self):
        with tempfile.TemporaryDirectory() as folder, patch.object(sspks_native, "TARGET_PLATFORM", "linux/arm64"):
            path = Path(folder) / "service"
            path.write_bytes(elf_fixture(machine=183))
            path.chmod(0o755)
            sspks_native.require_static_elf(path)
            path.write_bytes(elf_fixture(machine=62))
            with self.assertRaises(ValueError):
                sspks_native.require_static_elf(path)
