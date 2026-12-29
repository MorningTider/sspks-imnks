"""Distribution and synthetic profiles use the same protocol runners."""
import copy
import io
import os
from pathlib import Path
import sys
import tempfile
import unittest
from tests import legacy_declarations
from unittest.mock import Mock, patch

from sspks.acceptance import sspks_app_probe as app
from sspks.acceptance import sspks_probe_http as http
from sspks.acceptance import sspks_probe_pg as pg
from sspks.acceptance import sspks_probe_steps as steps


def bind(name, profile):
    return app.extensions({"profiles": {"demo": profile}, "bindings": {name: "demo"}})[name]


class DatabaseProfileTests(unittest.TestCase):
    def setUp(self):
        legacy_declarations.install(self)
        self.bundled = app.CONFIGURATION["profiles"]["database"]
        self.custom = {
            "phase": "verify", "runtime": "unix-user", "standalone": True,
            "postgres": {
                "major": 16, "directory": "db", "bin": "executables", "share": "resources", "libs": "lib",
                "extensions": [], "localeProvider": "libc",
                "sample": {"initial": ["employee's badge"], "added": ["新行", "another"],
                           "expected": ["employee's badge", "新行", "another"]}
            }
        }

    def test_distinct_cluster_profiles_and_restored_data(self):
        for name, profile, version, location in (
                ("bundled", self.bundled, "18.6", "runtime/usr/lib/postgresql/18/bin"),
                ("synthetic", self.custom, "16.2", "db/executables")):
            with self.subTest(name=name), tempfile.TemporaryDirectory() as tmp, \
                    patch.object(pg.Runtime, "command", return_value="postgres (PostgreSQL) " + version) as command:
                options = bind(name, profile)["postgres"]
                root = Path(tmp)
                db = pg.Runtime(root, root, "fixture", options)
                self.assertEqual(db.bin, root / location)
                db.data.mkdir()
                db.initialize()
                settings = (db.data / "postgresql.conf").read_text()
                self.assertIn("listen_addresses = ''", settings)
                self.assertEqual("--locale-provider=builtin" in command.call_args.args, profile is self.bundled)
                self.assertEqual("io_method" in settings, profile is self.bundled)
                with patch.object(db, "sql") as sql:
                    db.create_sample("owner")
                    db.insert("owner", "added")
                    commands = [call.args[0] for call in sql.call_args_list]
                    self.assertEqual([cmd for cmd in commands if cmd.startswith("CREATE EXTENSION")],
                                     [f'CREATE EXTENSION "{ext}";' for ext in options["extensions"]])
                    self.assertEqual("gin_trgm_ops" in "".join(commands), profile is self.bundled)
                    self.assertNotIn("employee's badge", "".join(commands))
                expected = "1|cafe\n2|旧记录\n3|升级后" if profile is self.bundled else "1|employee's badge\n2|新行\n3|another"
                with patch.object(db, "sql", side_effect=[expected, "sample_owner|f|f|items_idx"]) as sql:
                    db.verify("restored", "owner", True)
                    self.assertEqual("unaccent" in sql.call_args_list[0].args[0], profile is self.bundled)
                    self.assertIn("pg_extension", sql.call_args.args[0])
                with patch.object(db, "sql", return_value=expected.splitlines()[0]), self.assertRaisesRegex(
                        ValueError, "pg-rows"):
                    db.verify("restored", "owner", True)

    def test_unsupported_cluster_configuration_is_rejected_before_any_command(self):
        for change in ({"ioMethod": "worker"}, {"localeProvider": "builtin"}, {"major": True},
                       {"extensions": ['unaccent";']}, {"extensions": ["hstore", "hstore"]},
                       {"sample": {"initial": ["one"], "added": ["two"], "expected": ["one"]}},
                       {"bin": "../tools"}):
            profile = copy.deepcopy(self.custom)
            profile["postgres"].update(change)
            with self.subTest(change=change), self.assertRaises(ValueError):
                bind("invalid", profile)


@patch.dict(os.environ, SSPKS_TARGET_VERSION="4.2-1", SSPKS_CLEANUP="0")
class ServiceProfileTests(unittest.TestCase):
    def setUp(self):
        legacy_declarations.install(self)
        self.profiles = app.CONFIGURATION["profiles"]
        self.custom = {"phase": "verify", "runtime": "standard",
                       "http": {"port": 17970, "groups": {phase: [{"id": "ok", "path": "/health"}]
                                                          for phase in ("seed", "verify", "restart", "restore")}},
                       "backup": {"prefix": "snapshot.", "suffixLength": 5, "pointer": "last", "directories": []},
                       "passPort": True, "phasePorts": {"verify": 19700},
                       "curl": {"path": "/ready", "method": "GET", "status": 204, "timeout": 5,
                                "args": ["-fsS", "${url}"]},
                       "video": {"sample": "trial.avi", "ffmpeg": "tools/ffmpeg", "width": 320, "height": 240,
                                 "duration": 8, "frameRate": 3, "quality": 5, "color": "red", "codec": "mjpeg"}}

    def test_port_overrides_do_not_move_the_verified_http_listener(self):
        for name, spec, phase, wanted in (("queue", self.profiles["queue"], "restart", "18086"),
                                         ("alternate", self.custom, "verify", "19700"),
                                         ("alternate", self.custom, "restart", "17970")):
            with self.subTest(name=name, phase=phase), tempfile.TemporaryDirectory() as tmp:
                root = Path(tmp)
                exercise = steps.Exercise(name, bind(name, spec), root, root, root)
                with patch.object(exercise, "hook") as hook, patch.object(steps.Client, "group"):
                    with exercise.service(phase) as client:
                        self.assertEqual(client.options["port"], spec["http"]["port"])
                    self.assertEqual([call.kwargs["SYNOPKG_PKGPORT"] for call in hook.call_args_list], [wanted] * 3)

    def test_readiness_uses_only_the_declared_loopback_request(self):
        for spec in (self.profiles["notes"], self.custom):
            port = spec["http"]["port"]
            request = spec["curl"]
            url = f"http://127.0.0.1:{port}" + request["path"]
            argv = (["curl", "-fsS", url] if spec is self.custom else
                    ["curl", "-q", "--noproxy", "*", "-fs", "--max-time", "2", "-H",
                     "Content-Type: application/json", "-d", "{}", url])
            script = steps.readiness(request, port)
            with self.subTest(port=port), patch("http.client.HTTPConnection") as connect, \
                    patch.object(sys, "stdout", Mock(buffer=io.BytesIO())), patch.object(sys, "argv", argv):
                reply = connect.return_value.getresponse.return_value
                reply.status, reply.read.return_value = request["status"], b"data"
                exec(script, {})
                connect.assert_called_once_with("127.0.0.1", port, timeout=request["timeout"])
                self.assertEqual(connect.return_value.request.call_args.args[:2], (request["method"], request["path"]))
                self.assertEqual(sys.stdout.buffer.getvalue(), b"data")
                reply.status = 500
                with self.assertRaisesRegex(SystemExit, "1"):
                    exec(script, {})
                connect.reset_mock()
                argv[-1] = "https://example.invalid"
                with self.assertRaisesRegex(SystemExit, "2"):
                    exec(script, {})
                connect.assert_not_called()

    def test_video_and_version_parameters(self):
        root = Path("/payload")
        for spec, expected in ((self.custom, ["color=c=red:s=320x240:r=3", "-t", "8", "-c:v", "mjpeg", "-q:v", "5"]),
                               (self.profiles["media"], ["color=c=blue:s=96x96:r=1", "-t", "360", "-c:v", "mpeg4", "-q:v", "9"])):
            args = steps.video_command(spec["video"], root, Path("out"))
            self.assertEqual(args[0], str(root / spec["video"]["ffmpeg"]))
            self.assertEqual(args[4:-1], expected)
        with tempfile.TemporaryDirectory() as tmp:
            for kind, text in (("assignment", 'number="v4.2"'), ("json", '{"number":"4.2"}'), ("text", "4.2\n")):
                (Path(tmp) / "build").write_text(text)
                stage = {"versionFile": "build", "versionKey": "number", "versionFormat": kind}
                steps.check_version(Path(tmp), stage, "4.2")
                with self.assertRaisesRegex(ValueError, "package-version"):
                    steps.check_version(Path(tmp), stage, "4.3")

    def test_pointer_length_and_unicode_fixture(self):
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp).resolve()
            pointer = root / "last"
            pointer.write_text("./snapshot.abc12")
            name = root / "snapshot.abc12"
            name.mkdir()
            self.assertEqual(steps.backup_directory(root, self.custom["backup"]), name)
            pointer.write_text("./snapshot.abc123")
            with self.assertRaisesRegex(ValueError, "pointer"):
                steps.backup_directory(root, self.custom["backup"])
        self.assertIn("4:name10:样本.txt".encode(), http.fixture("样本.txt")[1])
        with self.assertRaisesRegex(ValueError, "torrent-name"):
            http.fixture("../secret")

    def test_invalid_or_missing_setting_is_never_used_as_a_fallback(self):
        self.assertEqual(app.extensions({"profiles": {"example": self.custom}, "bindings": {}}), {})
        for change in ({"phasePorts": {"resume": 8080}}, {"phasePorts": {"seed": True}},
                       {"curl": dict(self.custom["curl"], path="//remote")},
                       {"curl": dict(self.custom["curl"], args=["https://example.invalid"])},
                       {"video": dict(self.custom["video"], codec="invalid;")},
                       {"video": dict(self.custom["video"], duration=0)},
                       {"video": dict(self.custom["video"], sample="../escape")}):
            with self.subTest(change=change), self.assertRaises(ValueError):
                bind("invalid", dict(self.custom, **change))
