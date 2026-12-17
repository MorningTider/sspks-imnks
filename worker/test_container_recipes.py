"""Cover the generated Worker commands without starting an upstream application."""

from contextlib import chdir
import os
from pathlib import Path
import shutil
import struct
import subprocess
import tempfile
import unittest
from unittest.mock import patch

import sspks_compose as compose
import sspks_native as native


def elf_fixture(machine=62, kind=1):
    header = struct.pack("<16sHHIQQQIHHHHHH", b"\x7fELF\x02\x01\x01", 2, machine, 1,
                         0x400078, 64, 0, 0, 64, 56, 1, 0, 0, 0)
    return header + struct.pack("<IIQQQQQQ", kind, 5, 0, 0x400000, 0, 124, 124, 4096) + b"test"


class NativeRecipes(unittest.TestCase):
    def test_only_export_application_subtree(self):
        with tempfile.TemporaryDirectory() as folder:
            root = Path(folder) / "root"
            app = root / "opt/app"
            app.mkdir(parents=True)
            entry = app / "server"
            entry.write_bytes(elf_fixture())
            entry.chmod(0o755)
            (app / "favicon.png").write_bytes(b"test")
            (root / "other").write_text("base files")
            dest = Path(folder) / "sspks-native"
            native.export_application(root, "opt/app", "server", dest)
            self.assertEqual({"server", "favicon.png"}, {p.name for p in dest.iterdir()})
            self.assertTrue(os.access(dest / "server", os.X_OK))

    def test_reject_interpreter_dynamic_and_wrong_architecture(self):
        with tempfile.TemporaryDirectory() as folder:
            path = Path(folder) / "app"
            for data in (elf_fixture(183), elf_fixture(kind=2), elf_fixture(kind=3),
                         elf_fixture()[:-1], b"#!/bin/sh\ntrue\n"):
                with self.subTest(size=len(data)):
                    path.write_bytes(data)
                    path.chmod(0o755)
                    with self.assertRaises(ValueError):
                        native.require_static_amd64(path)

    def test_reject_path_escape_and_changes_before_build(self):
        with tempfile.TemporaryDirectory() as folder, chdir(folder), patch("subprocess.run") as invoked:
            Path("Dockerfile").write_text("FROM scratch")
            with self.assertRaisesRegex(ValueError, "changed"):
                native.build_native("Dockerfile", "0" * 64, ".", "service")
            invoked.assert_not_called()
            Path("service").write_bytes(elf_fixture())
            Path("service").chmod(0o755)
            Path("linked").symlink_to("service")
            for program in ("../service", "/service", "linked", "service"):
                with self.assertRaises(ValueError):
                    native.export_application(Path("."), ".", program, Path("out"))
            self.assertFalse(Path("out").exists())


class ComposeRecipes(unittest.TestCase):
    def test_arguments_are_explicit_argv_and_not_runtime_environment(self):
        for raw in ({"REV": "1.2", "MODE": "release"}, ["REV=1.2", "MODE=release"]):
            with tempfile.TemporaryDirectory() as folder, chdir(folder):
                Path("Dockerfile").write_text("FROM scratch")
                spec = {"services": {"web": {"build": {"args": raw}}}}
                builds = compose.prepare_services(spec, False, False)
                self.assertEqual(["--file", "Dockerfile", "--build-arg", "REV=1.2",
                                  "--build-arg", "MODE=release"], builds[0][1])
                self.assertEqual({}, spec["services"]["web"])

    def test_build_arguments_reject_secrets_and_host_values(self):
        for raw in ({"TOKEN": "hidden"}, ["API_KEY=hidden"], ["REV"], ["REV=1", "REV=2"],
                    {"REV": None}, {"REV": "$(id)"}, {"HTTP_PROXY": "proxy"},
                    {f"K{i}": i for i in range(33)}):
            with self.assertRaises(ValueError) as error:
                compose.build_arguments(raw)
            self.assertNotIn("hidden", str(error.exception))
        with patch.dict(os.environ, {"PORT": "9000"}):
            self.assertEqual("8080", compose.compose_defaults("${PORT:-8080}"))
        for name in ("HOME", "{REV}", "{TOKEN:-hidden}", "{PORT:-$(cmd)}"):
            with self.assertRaises(ValueError):
                compose.compose_defaults("$" + name)

    def test_external_image_preload_requires_a_digest_and_has_no_checkout_context(self):
        digest = "registry.example/test@sha256:" + "a" * 64
        spec = {"services": {"db": {"image": digest}}}
        self.assertEqual([], compose.prepare_services(spec, False, False))
        self.assertEqual([("db", [], "-", f"FROM {digest}\n".encode())],
                         compose.prepare_services(spec, False, True))
        for image in ("repo:latest", digest + "\nRUN echo 1", "http://bad image"):
            with self.assertRaises(ValueError):
                compose.prepare_services({"services": {"db": {"image": image}}}, False, True)

    def test_data_volumes_are_opt_in_shared_and_empty(self):
        with tempfile.TemporaryDirectory() as folder, chdir(folder):
            mount = {"type": "bind", "source": "./data", "target": "/data", "read_only": True}
            spec = {"services": {name: {"image": "example", "volumes": [dict(mount)]} for name in ("web", "api")}}
            with self.assertRaises(ValueError):
                compose.prepare_services(spec, False, False)
            compose.prepare_services(spec, True, False)
            self.assertEqual(1, len(spec["volumes"]))
            for service in spec["services"].values():
                mapped = service["volumes"][0]
                self.assertIn(mapped["source"], spec["volumes"])
                self.assertEqual("volume", mapped["type"])
                self.assertTrue(mapped["read_only"])
            Path("data").mkdir()
            Path("data/file").touch()
            Path("link").symlink_to("data")
            for path in ("./data", "/etc", "./../elsewhere", "./link", "./link/subdir"):
                with self.assertRaises(ValueError):
                    compose.map_volume({}, dict(mount, source=path), {})

    def test_a_bad_service_blocks_all_builds(self):
        with tempfile.TemporaryDirectory() as folder, chdir(folder), patch("subprocess.run") as invoked:
            Path("Dockerfile").write_text("FROM scratch")
            spec = {"services": {"web": {"build": "."}, "db": {"environment": {"PASSWORD": "hidden"}}}}
            with self.assertRaises(ValueError):
                compose.package_services(spec)
            invoked.assert_not_called()
            self.assertFalse(Path(compose.BUNDLE).exists())

    @unittest.skipUnless(shutil.which("docker") and subprocess.run(
        ["docker", "compose", "version"], capture_output=True).returncode == 0, "Compose CLI not installed")
    def test_real_compose_config_without_dotenv_or_service_start(self):
        with tempfile.TemporaryDirectory() as folder, chdir(folder):
            Path(".env").write_text("APP_PORT=9999\n")
            Path("Dockerfile").write_text("FROM scratch")
            Path("compose.yml").write_text("""services:
  web:
    build:
      args: ["MODE=production"]
    ports: ["${APP_PORT:-8181}:80"]
    volumes: ["./data:/data"]
""")
            spec = compose.compose_config("compose.yml")
            plans = compose.prepare_services(spec, True, False)
            self.assertEqual("8181", str(spec["services"]["web"]["ports"][0]["published"]))
            self.assertIn("MODE=production", plans[0][1])
            self.assertNotIn("build", spec["services"]["web"])
