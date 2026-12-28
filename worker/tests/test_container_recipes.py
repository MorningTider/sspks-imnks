"""Cover the generated Worker commands without starting an upstream application."""

from contextlib import chdir
import os
import json
from pathlib import Path
import shutil
import struct
import subprocess
import tempfile
import unittest
from unittest.mock import patch

from sspks.packaging import sspks_compose as compose
from sspks.packaging import sspks_native as native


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

    def test_node_bin_link_is_materialized_only_for_local_command_files(self):
        with tempfile.TemporaryDirectory() as folder, chdir(folder):
            root = Path("root")
            (root / "usr/local/bin").mkdir(parents=True)
            binary = root / "usr/local/bin/node"
            binary.write_bytes(elf_fixture())
            binary.chmod(0o755)
            modules = root / "app/node_modules"
            (modules / ".bin").mkdir(parents=True)
            (modules / "cli").mkdir()
            (modules / "cli/run.js").write_text("console.log(1)")
            (root / "app/main.js").write_text("console.log(2)")
            command = modules / ".bin/cli"
            command.symlink_to("../cli/run.js")
            dest = Path("app")
            native.export_application(root, "app", "main.js", dest, "node", True)
            self.assertEqual("console.log(1)", (dest / "node_modules/.bin/cli").read_text())
            self.assertFalse((dest / "node_modules/.bin/cli").is_symlink())
            self.assertIn("./sspks-runtime/bin/node ./main.js", (dest / "sspks-run").read_text())
            command.unlink()
            command.symlink_to("../../../usr/local/bin/node")
            with self.assertRaises(ValueError):
                native.export_application(root, "app", "main.js", Path("unsafe"), "node", True)

    def test_reject_interpreter_dynamic_and_wrong_architecture(self):
        with tempfile.TemporaryDirectory() as folder:
            path = Path(folder) / "app"
            for data in (elf_fixture(183), elf_fixture(kind=2), elf_fixture(kind=3),
                         elf_fixture()[:-1], b"#!/bin/sh\ntrue\n"):
                with self.subTest(size=len(data)):
                    path.write_bytes(data)
                    path.chmod(0o755)
                    with self.assertRaises(ValueError):
                        native.require_static_elf(path)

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


class RecipeUpdates(unittest.TestCase):
    def test_preserves_managed_data_after_mount_rename(self):
        from sspks.packaging.sspks_package import migration_sources, persist_hook
        import os
        import subprocess
        import hashlib
        for invalid in ["./new=../old", "./new=./sspks-data/old", "./new=./old;id", "./new=/tmp"]:
            with self.assertRaises(ValueError):
                migration_sources([invalid])
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            (root / "scripts").mkdir()
            previous = root / "sspks-data" / hashlib.sha256(b"./old").hexdigest()[:16]
            previous.mkdir(parents=True)
            (previous / "db").write_text("live")
            persist_hook(root, {"new": "1234"}, migration_sources(["./new=./old"]))
            script = ["/bin/sh", str(root / "scripts/postinst")]
            env = dict(os.environ, SYNOPKG_PKGVAR=tmp, SYNOPKG_PKGDEST=tmp)
            subprocess.run(script, env=env, check=True)
            after = root / "sspks-data/1234/db"
            self.assertEqual(after.read_text(), "live")
            after.write_text("updated")
            subprocess.run(script, env=env, check=True)
            self.assertEqual(after.read_text(), "updated")
            self.assertEqual((previous / "db").read_text(), "live")

    def test_runtime_contract_matches_server_and_rejects_changed_commands(self):
        from sspks.packaging import sspks_recipe as recipe

        original = 'FROM base\nARG VERSION=1.2.3\nWORKDIR /app\nCMD ["python3","main.py"]'
        expected = "1910411dd1a35d55e1488f012d8fc07c93b6b8a9d2152f29a35a1dea5229db47"
        self.assertEqual(expected, recipe.contract(original, True))
        self.assertEqual(expected, recipe.contract("# update\r\n" + original.replace("1.2.3", "2.0.0"), True))
        with tempfile.TemporaryDirectory() as folder, chdir(folder):
            path = Path("Dockerfile")
            path.write_text(original.replace("main.py", "other.py"))
            with self.assertRaises(ValueError):
                recipe.verify(path, "0"*64, expected)
        compose_file = "services:\n  web:\n    image: example/web:2.0.1"
        self.assertEqual(recipe.contract(compose_file, False), recipe.contract(compose_file[:-1]+"2", False))
        self.assertNotEqual(recipe.contract(compose_file, False), recipe.contract(compose_file.replace("2.0", "2.1"), False))

    def test_native_export_uses_only_selected_image_files(self):
        with tempfile.TemporaryDirectory() as folder, chdir(folder):
            root = Path("root")
            (root / "app").mkdir(parents=True)
            (root / "app/main.py").write_text("print(1)")
            native.export_application(root, "app", "main.py", Path("python-app"), "python")
            self.assertTrue(Path("python-app/main.py").exists())
            with self.assertRaises(ValueError):
                native.export_application(root, "app", "main.py", Path("other"), "node")
            exe = root / "app/server"
            exe.write_bytes(elf_fixture())
            exe.chmod(0o755)
            native.export_application(root, "app", "server", Path("native-app"), "elf")
            self.assertTrue(os.access("native-app/sspks-run", os.X_OK))
            (root / "lib").symlink_to("/app")
            self.assertEqual(exe, native.image_file(root, "/lib/server"))
            (root / "outside").symlink_to("../app")
            with self.assertRaises(ValueError):
                native.image_file(root, "/outside/server")

    def test_public_parameters_and_build_context_pins(self):
        self.assertEqual("8181:80", compose.compose_defaults("$"+"{PORT:-9090}:80", ["PORT=8181"]))
        self.assertEqual("prod", compose.compose_defaults("$"+"{MODE}", ["MODE=prod"]))
        for invalid in (["TOKEN=hidden"], ["X=value", "X=other"], ["MODE=$(id)"]):
            with self.assertRaises(ValueError):
                compose.compose_defaults("value", invalid)
        git = "https://example.org/app/lib.git#" + "a"*40
        image = "docker-image://example/app@sha256:"+"b"*64
        plan = {"context": git, "additional_contexts": {"lib": image}}
        result = compose.prepare_services({"services":{"app":{"build":plan}}},False,False)
        self.assertEqual(git, result[0][2])
        self.assertIn("lib="+image,result[0][1])
        for bad in (git[:-1], "https://user:pw@example.org/app/lib.git", "../other", "docker-image://test:latest"):
            with self.assertRaises((ValueError, OSError)):
                compose.contexts({"input":bad})

    def test_included_mount_is_explicit_read_only_and_checked(self):
        with tempfile.TemporaryDirectory() as folder, chdir(folder):
            Path("config").mkdir()
            Path("config/app.json").write_text("{}")
            mount = {"source":"./config", "target":"/app/cfg", "type":"bind", "read_only":False}
            spec = {"services":{"web":{"image":"app", "volumes":[mount]}}}
            with self.assertRaises(ValueError):
                compose.prepare_services(spec,True,False,include_data=["./config"])
            mount["read_only"] = True
            copies = {}
            compose.prepare_services(spec,True,False,include_data=["./config"], copies=copies)
            self.assertEqual("./inputs/"+copies["./config"],mount["source"])
            Path("config/.env").touch()
            with self.assertRaises(ValueError):
                compose.check_files(Path("config"))

    def test_persist_with_no_seed_keeps_writable_mount_separate(self):
        with tempfile.TemporaryDirectory() as folder, chdir(folder):
            mount = {"source": "./data", "target": "/data", "type": "bind"}
            spec = {"services": {"web": {"image": "app", "volumes": [mount]}}}
            copies = {}
            compose.prepare_services(spec, True, False, persist_data=["./data"], copies=copies)
            self.assertEqual("./persist/data", mount["source"])
            self.assertIn("./data", copies)
            self.assertFalse(Path("data").exists())
            with self.assertRaises(ValueError):
                compose.approved_mount(dict(mount, source="./data", read_only="false"), {})

    def test_nested_public_interpolation(self):
        self.assertEqual("8080-prod:80", compose.compose_defaults(
            "$"+"{PORT:-$"+"{HTTP:-8080}}-$"+"{MODE:+prod}:$TARGET", ["MODE=x", "TARGET=80"]))
        self.assertEqual("yes", compose.compose_defaults("$"+"{MODE:?missing}", ["MODE=yes"]))
        self.assertEqual("exists", compose.compose_defaults("$"+"{A:-$"+"{B:?missing}}", ["A=exists"]))
        self.assertEqual("/app", compose.compose_defaults("$"+"{ROOT:-/app}", ["ROOT="]))
        self.assertEqual("", compose.compose_defaults("$"+"{ROOT-/app}", ["ROOT="]))
        for raw in ["$"+"{MODE:?required}", "$"+"{TOKEN:-private}", "$"+"{PORT:-$(cmd)}"]:
            with self.assertRaises(ValueError):
                compose.compose_defaults(raw)
        git = "https://example.org/x/y.git#" + "1"*40 + ":dir/sub"
        self.assertTrue(compose.GIT.fullmatch(git))
        self.assertFalse(compose.GIT.fullmatch(git + "/.."))

    def test_persistent_mount_survives_reinstall_and_refuses_links(self):
        from sspks.packaging.sspks_package import configure_compose_project
        for scenario in ("upgrade", "install", "link"):
            with self.subTest(scenario=scenario), tempfile.TemporaryDirectory() as folder, chdir(folder):
                payload = Path("payload").absolute()
                meta = Path("meta").absolute()
                data = Path("var").absolute()
                data.mkdir()
                (meta/"scripts").mkdir(parents=True)
                (meta/"INFO").write_text('package="demo"\n')
                Path("data").mkdir()
                Path("data/file").write_text("seed")
                mount = {"type":"bind", "source":"./data", "target":"/data"}
                spec = {"services":{"app":{"image":"test:1", "volumes":[mount]}}}
                files = {}
                compose.prepare_services(spec, True, False, persist_data=["./data"], copies=files)
                key = files["./data"]
                shutil.copytree("data", payload/"inputs"/key)
                (payload/"compose.yaml").write_text(json.dumps(spec))
                configure_compose_project(payload, meta, "input:app/sspks-bundle/compose.yaml", {}, ["./data"])
                target = data/"sspks-data"/key
                self.assertIn("/var/packages/demo/var/sspks-data/" + key, (payload/"compose/compose.yaml").read_text())
                if scenario == "upgrade":
                    (data/"data").mkdir()
                    (data/"data/file").write_text("legacy")
                if scenario == "link":
                    (data/"data").symlink_to(payload)
                env = dict(os.environ, SYNOPKG_PKGVAR=str(data), SYNOPKG_PKGDEST=str(payload))
                script = ["/bin/sh", str(meta/"scripts/postinst")]
                if scenario == "link":
                    self.assertNotEqual(0, subprocess.run(script, env=env).returncode)
                    self.assertFalse(target.exists())
                    continue
                subprocess.run(script, env=env, check=True)
                self.assertEqual("legacy" if scenario == "upgrade" else "seed", (target/"file").read_text())
                (target/"file").write_text("changed")
                subprocess.run(script, env=env, check=True)
                self.assertEqual("changed", (target/"file").read_text())
                if scenario == "upgrade":
                    self.assertEqual("legacy", (data/"data/file").read_text())
