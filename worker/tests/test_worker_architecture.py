"""Validate architecture advertisement, Docker evidence and ELF machine codes."""

from contextlib import redirect_stdout
import gzip
import hashlib
import io
import os
from pathlib import Path
import struct
import subprocess
import tarfile
import tempfile
import unittest
from unittest.mock import patch

from sspks.runtime.sspks_core import ARCHIVE_LOG_NAME, host_architecture, worker_target_platform
from sspks.packaging.sspks_package import RuntimeElfMismatch, select_linux_tools, verify_runtime_elf
from sspks.packaging import sspks_native
from sspks.sources import sspks_images
from sspks.packaging import sspks_package
from tests.test_build_worker import worker, write_entry
from tests.test_container_recipes import elf_fixture


def elf32(machine):
    header = struct.pack("<16sHHIIIIIHHHHHH", b"\x7fELF\x01\x01\x01", 2, machine, 1,
                         0x10054, 52, 0, 0, 52, 32, 1, 0, 0, 0)
    return header + struct.pack("<IIIIIIII", 1, 0, 0x10000, 0, 88, 88, 5, 4096) + b"test"


def executable(path, content):
    path.write_bytes(content)
    path.chmod(0o755)
    return path


class WorkerArchitectureTest(unittest.TestCase):
    def test_managed_spk_selects_linux_tools_without_changing_the_application_archive(self):
        profile = {"id": "pack", "template": "package", "packageInfo": 'package="sample"\nversion="1.0-1"\n',
                   "serviceScript": "#!/bin/sh\nexit 0\n"}
        task = {"id": "fixture", "commitSha": "0" * 40, "source": "WORKSPACE", "pipelineRevisionId": "pack"}
        tools = {"32bit": elf32(3), "arm": elf32(40), "64bit": elf_fixture(), "arm64": elf_fixture(183)}
        with tempfile.TemporaryDirectory() as directory, tempfile.TemporaryFile() as lock:
            root = Path(directory)
            archive = root / "inputs.tar.gz"
            with tarfile.open(archive, "w:gz") as bundle:
                for suffix, content in tools.items():
                    write_entry(bundle, "bin/helper-linux-" + suffix, content, mode=0o755)
                write_entry(bundle, "bin/readme", b"keep")
            digest = hashlib.sha256(archive.read_bytes()).hexdigest()
            original = archive.rename(root / f"{digest}.tar.gz")
            for target, expected in (("amd64", "64bit"), ("arm64", "arm64")):
                platform = "linux/" + target
                workspace = root / target
                workspace.mkdir()
                with self.subTest(target=target), patch("platform.machine", return_value="arm64"), patch.dict(
                    os.environ, SPK_BUILD_DEPENDENCY_ARCHIVES=str(root), SPK_WORKER_TARGET_PLATFORM=platform,
                    SPK_WORKER_MIN_FREE_BYTES="1",
                ):
                    spk, _ = worker.build({**task, "targetPlatform": platform}, workspace, lambda _: None,
                                          lock.fileno(), profile, application_archive=digest)
                    with tarfile.open(spk) as package, tarfile.open(
                        fileobj=package.extractfile("package.tgz"), mode="r:gz"
                    ) as payload:
                        name = "bin/helper-linux-" + expected
                        self.assertEqual({entry.name for entry in payload if entry.isfile()}, {name, "bin/readme"})
                        self.assertEqual(payload.extractfile(name).read(), tools[expected])
                        self.assertTrue(payload.getmember(name).mode & 0o100)
                    self.assertEqual(digest, hashlib.sha256(original.read_bytes()).hexdigest())

    def test_target_aliases_require_an_unambiguous_local_group(self):
        for suffix in ("x64", "x86_64", "amd64", "64bit", "arm64", "aarch64"):
            arm = suffix in ("arm64", "aarch64")
            with self.subTest(suffix=suffix), tempfile.TemporaryDirectory() as directory:
                root = Path(directory)
                target = executable(root / ("app-cli-linux-" + suffix), elf_fixture(183 if arm else 62))
                other = executable(root / "app-cli-linux-arm", elf32(40))
                unrelated = executable(root / "other-linux-arm", elf32(40))
                nested = root / "nested"
                nested.mkdir()
                separate = executable(nested / "app-cli-linux-arm", elf32(40))
                select_linux_tools(root, "linux/arm64" if arm else "linux/amd64")
                self.assertFalse(other.exists())
                for retained in (target, unrelated, separate):
                    self.assertTrue(retained.exists())

    def test_compose_and_non_staged_directories_are_never_filtered(self):
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            workspace = root / "workspace"
            workspace.mkdir()
            for template, payload in (("compose", workspace / "payload"), ("package", root / "other")):
                payload.mkdir()
                executable(payload / "tool-linux-amd64", elf_fixture())
                extra = executable(payload / "tool-linux-arm64", elf_fixture(183))
                with self.subTest(template=template), patch.object(sspks_package, "configure_compose_project"), \
                        patch.object(sspks_package, "configure_menu", side_effect=InterruptedError), \
                        self.assertRaises(InterruptedError):
                    sspks_package.assemble_spk(payload, {"template": template, "artifactPath": "app"},
                                               workspace / "metadata", workspace / "package.spk", None, {}, 0)
                self.assertTrue(extra.exists())

    def test_dynamic_executable_must_declare_pie(self):
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            executable(root / "tool-linux-amd64", elf_fixture())
            header = struct.pack("<16sHHIQQQIHHHHHH", b"\x7fELF\x02\x01\x01", 3, 183, 1,
                                 176, 64, 0, 0, 64, 56, 2, 0, 0, 0)
            code = struct.pack("<IIQQQQQQ", 1, 5, 0, 0, 0, 180, 180, 4096)
            dynamic = struct.pack("<IIQQQQQQ", 2, 4, 180, 180, 0, 32, 32, 8)
            for flags in (0, 0x08000000):
                content = header + code + dynamic + b"test" + struct.pack("<QQQQ", 0x6ffffffb, flags, 0, 0)
                path = executable(root / "tool-linux-arm64", content)
                select_linux_tools(root, "linux/amd64")
                self.assertEqual(path.exists(), flags == 0)

    def test_ambiguous_unsafe_or_mislabeled_group_is_preserved(self):
        for case in ("missing", "duplicate", "foreign duplicate", "no execute", "not ELF", "truncated",
                     "wrong machine", "wrong class", "big endian", "shared object", "no load", "library name",
                     "symlink", "linked", "linked directory", "hardlink", "non Linux", "trailing extension"):
            with self.subTest(case=case), tempfile.TemporaryDirectory() as directory:
                root = Path(directory)
                folder = root / "tools"
                folder.mkdir()
                prefix = {"library name": "helper.so-linux-", "non Linux": "helper-darwin-"}.get(case, "helper-linux-")
                target = executable(folder / (prefix + "amd64"), elf_fixture())
                other = executable(folder / (prefix + "arm64"), elf_fixture(183))
                executable(folder / (prefix + "arm"), elf32(40))
                if case == "missing":
                    target.unlink()
                elif case == "duplicate":
                    executable(folder / (prefix + "64bit"), elf_fixture())
                elif case == "foreign duplicate":
                    executable(folder / (prefix + "aarch64"), elf_fixture(183))
                elif case == "no execute":
                    target.chmod(0o644)
                elif case == "not ELF":
                    target.write_bytes(b"#!/bin/sh\nexit 0\n")
                elif case == "truncated":
                    other.write_bytes(elf_fixture(183)[:20])
                elif case == "wrong machine":
                    other.write_bytes(elf_fixture())
                elif case in ("wrong class", "big endian", "shared object", "no load"):
                    content = bytearray(other.read_bytes())
                    position, value = {"wrong class": (4, 1), "big endian": (5, 2), "shared object": (16, 3),
                                       "no load": (64, 2)}[case]
                    content[position] = value
                    other.write_bytes(content)
                elif case == "symlink":
                    source = other.rename(root / "file")
                    other.symlink_to(source)
                elif case == "linked":
                    (root / "alias").symlink_to(other.relative_to(root))
                    (root / "chained").symlink_to("alias")
                elif case == "linked directory":
                    (root / "alias").symlink_to("tools")
                elif case == "hardlink":
                    os.link(other, root / "second")
                elif case == "trailing extension":
                    target.rename(folder / (prefix + "amd64.bak"))
                before = set(folder.iterdir())
                select_linux_tools(root, "linux/amd64")
                self.assertEqual(set(folder.iterdir()), before)

    def test_only_safe_elf_diagnostic_reaches_phase_and_archive_logs(self):
        for name in ("bin/helper-linux-arm", "../escape", "/etc/secret", "bin/private-key", "a\nInjected",
                     "api-token-123", "bin/\x1b[31m", "bin/" + "x" * 250, None):
            with self.subTest(name=name), tempfile.TemporaryDirectory() as directory:
                workspace = Path(directory)

                def invalid(task, workspace, log_stage, *args, **kwargs):
                    log_stage("validate-spk")
                    if name is None:
                        raise ValueError("do not log this")
                    payload = io.BytesIO()
                    with tarfile.open(fileobj=payload, mode="w") as archive:
                        write_entry(archive, name, elf_fixture(183), mode=0o755)
                    payload.seek(0)
                    with tarfile.open(fileobj=payload, mode="r|") as archive:
                        verify_runtime_elf(archive, archive.next(), "linux/amd64")

                with patch.object(worker, "build", invalid), redirect_stdout(io.StringIO()) as output:
                    artifact, result = worker.execute_attempt(
                        workspace, {"id": "fixture", "source": "WORKSPACE"}, None, None, lambda: None, 0)
                self.assertIsNone(artifact)
                self.assertEqual(result["failureStage"], "validate-spk")
                for log in (output.getvalue(), (workspace / "validate-spk.log").read_text(),
                            gzip.decompress((workspace / ARCHIVE_LOG_NAME).read_bytes()).decode()):
                    if name is None:
                        self.assertNotIn("do not log this", log)
                        self.assertNotIn("ELF architecture mismatch", log)
                    else:
                        self.assertIn("ELF architecture mismatch (expected linux/amd64)", log)
                        if name == "bin/helper-linux-arm":
                            self.assertIn(name, log)
                        else:
                            self.assertNotIn(name, log)
                            self.assertIn("[path omitted]", log)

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
            script = (Path(__file__).resolve().parents[1] / "build-spk.sh")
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
        with tarfile.open(fileobj=archive, mode="r|") as payload, self.assertRaisesRegex(
            RuntimeElfMismatch, "runtime/lib/libexample.so.1"
        ):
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
