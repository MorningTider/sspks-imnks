"""Profile reuse, interpreter constraints and isolated, previously unseen service."""
import copy
import os
from pathlib import Path
import tempfile
import time
from types import SimpleNamespace
import unittest
from tests import legacy_declarations
from unittest.mock import patch

from sspks.acceptance import sspks_app_probe as runner
from sspks.acceptance.sspks_probe_http import Client, Failure, matches
from sspks.acceptance.sspks_probe_steps import Exercise
from sspks.upgrade import sspks_upgrade_contract as contracts
from tests.test_accept_runtime import APP, executable


def profile():
    def read(version):
        return {"id": "read", "path": "/items/${row}",
                "headers": {"Authorization": "Bearer ${credential}"},
                "expect": {"items.0.name": "${sample}", "version": version, "session": "session=test"}}

    return {"phase": "verify", "runtime": "standard", "environment": {"PORT": "18983"},
            "directories": ["config"], "files": {"config/app.ini": "enabled"},
            "databases": ["catalog.db"], "previousDestination": True,
            "backup": {"archive": "backup.tar", "roots": ["config", "catalog.db"], "exact": True},
            "http": {"port": 18983, "groups": {
                "ready": [{"id": "ready", "path": "/health", "expect": {"status": "ok"}, "attempts": 10}],
                "seed": [{"random": {"sample": 12}},
                         {"id": "create", "path": "/new", "body": {"name": "${sample}", "password": "${password}"},
                          "status": [201], "capture": {"row": "id", "credential": "token"}}, read("1-1")],
                "verify": [read("2-1")], "restart": [read("2-1")], "restore": [read("1-1")]}}}


class ProfileTests(unittest.TestCase):
    def test_same_steps_apply_to_distinct_package_ids_without_python_module(self):
        config = {"profiles": {"service": profile()}, "bindings": {"one": "service", "two": "service"}}
        table = runner.extensions(config)
        self.assertIs(table["one"], table["two"])
        config["profiles"]["service"]["module"] = "untrusted"
        with self.assertRaises(ValueError):
            runner.extensions(config)

    def test_untrusted_image_references_and_unbound_runtime_are_refused(self):
        for options in ({"runnerImage": "example.com/untrusted:latest"}, {"nodeImage": "sha256:" + "a" * 64},
                        {"aliases": {"helper": "node"}}, {"runnerImage": "sha256:weak"}):
            with self.subTest(options=options), self.assertRaises(ValueError):
                runner.extensions({"profiles": {"sample": dict(profile(), **options)}, "bindings": {"x": "sample"}})

    def test_required_phases_cannot_be_absent_or_empty(self):
        for phase in ("seed", "verify", "restart", "restore"):
            spec = profile()
            spec["http"]["groups"][phase] = []
            with self.subTest(phase=phase), self.assertRaises(ValueError):
                runner.extensions({"profiles": {"service": spec}, "bindings": {"demo": "service"}})

    def test_selectors_require_a_unique_row_and_reject_integer_boolean_mismatches(self):
        record = {"id": 1, "active": True}
        expected = {"items.id=1.active": True}
        self.assertTrue(matches({"items": [record]}, expected))
        for items in ([], [record, record], [{"id": 1, "active": 1}], [{"id": 2, "active": True}]):
            self.assertFalse(matches({"items": items}, expected))

    def test_no_external_targets_redirects_or_secret_disclosure(self):
        client = Client({"port": 18983}, {"token": "secret"})
        with patch("sspks.acceptance.sspks_probe_http.http.client.HTTPConnection") as connection:
            for path in ("https://example.invalid", "//remote", "/path\nsecret"):
                with self.assertRaises(Failure):
                    client.execute({"id": "host", "path": path})
            connection.assert_not_called()
            reply = connection.return_value.getresponse.return_value
            reply.status, reply.read.return_value = 302, b"secret"
            with self.assertRaisesRegex(Failure, "^probe-host$"):
                client.execute({"id": "host", "path": "/${token}"})
            connection.assert_called_once_with("127.0.0.1", 18983, timeout=10)

    def test_never_repeat_a_write_on_transport_or_unknown_application_failure(self):
        for response in (OSError("sensitive"), (200, b'{"err":2}')):
            client = Client({"port": 18983}, {})
            with patch.object(client, "send", side_effect=[response]) as call, self.assertRaisesRegex(Failure, "^probe-create$"):
                client.execute({"id": "create", "path": "/insert", "body": {"name": "item"}, "expect": {"err": 0},
                                "retryIf": {"err": 1}, "attempts": 4})
            call.assert_called_once()

    @patch.dict(os.environ, SSPKS_TARGET_VERSION="4.3-1", SSPKS_CLEANUP="0")
    def test_writable_release_version_is_taken_from_staged_subdirectory(self):
        with tempfile.TemporaryDirectory() as temp:
            root = Path(temp)
            stage = root / "source/nested"
            stage.mkdir(parents=True)
            (stage / "release.txt").write_text('VERSION="v4.3"')
            spec = profile()
            spec["stage"] = {"directory": "nested", "versionFile": "release.txt",
                             "versionKey": "VERSION", "writable": [], "executable": []}
            exercise = Exercise("different", spec, stage.parent, stage.parent, root)
            exercise.initialize()
            self.assertEqual((root / "new/nested/release.txt").read_text(), 'VERSION="v4.3"')

    def test_trace_only_reports_a_safe_module_line_and_builtin_type(self):
        try:
            Client({"port": 12234}, {}).group("secret-account")
        except KeyError as exc:
            self.assertRegex(runner.diagnostic(exc), r"^probe-http-\d+-keyerror$")
        else:
            self.fail("unknown group accepted")

    def test_migration_profiles_are_selected_by_contract_not_package_name(self):
        legacy_declarations.install(self)
        table, script = contracts.runtime()
        original = next(iter(table.values()))
        options = copy.deepcopy(runner.CONFIGURATION["migrations"][original["verifier"]])
        options["database"] = "fixture"
        options["sourceArchive"] = "archive.tar"
        gate = contracts.load_verifier(script)
        with patch.dict(gate.CONTRACTS, sample=dict(original, verifier="fixture")), \
                patch.dict(gate.PROFILES, fixture=options):
            gate.configure("sample")
            self.assertEqual((gate.DB, gate.PROFILE["sourceArchive"]), ("fixture", "archive.tar"))
            with self.assertRaises(gate.Refused):
                gate.configure("unregistered")

    @unittest.skipUnless(os.getenv("SSPKS_ACCEPTANCE_INTEGRATION") == "1", "requires isolated Docker")
    def test_unseen_service_upgrade_restore_and_invalid_assertion_in_disposable_container(self):
        gate = contracts.load_verifier(contracts.runtime()[1])
        tmp = tempfile.TemporaryDirectory()
        # Docker Desktop can keep the final read-only mount busy briefly after docker rm.
        self.addCleanup(self.release_mount, tmp)
        with gate.cancel_on_term():
            work = Path(tmp.name).resolve()
            args = SimpleNamespace(package="unknown-service", version="2-1", cleanup="0",
                                   previous=work / "old", target=work / "new",
                                   previous_scripts=work / "old-scripts", target_scripts=work / "new-scripts")
            for root, scripts, version in ((args.previous, args.previous_scripts, "1-1"),
                                           (args.target, args.target_scripts, "2-1")):
                root.mkdir()
                scripts.mkdir()
                (root / "version").write_text(version)
                executable(root / "service", "#!/usr/local/bin/python3 -B\n" + APP)
                executable(scripts / "start-stop-status", """#!/bin/sh
set -eu
pidfile="$SYNOPKG_PKGVAR/pid"
case "$1" in
  start) "$SYNOPKG_PKGDEST/service" >/dev/null 2>&1 & echo "$!" >"$pidfile" ;;
  stop) kill "$(cat "$pidfile")"; rm "$pidfile" ;;
  status) kill -0 "$(cat "$pidfile")" ;;
esac
""")
            executable(args.target_scripts / "preupgrade", """#!/bin/sh
set -eu
cd "$SYNOPKG_PKGVAR"
tar -cf backup.tar config catalog.db
cat "$SYNOPKG_PKGDEST/version" >staged
""")
            executable(args.target_scripts / "postupgrade", """#!/bin/sh
set -eu
cd "$SYNOPKG_PKGVAR"
mv staged upgraded
""")
            recipe = profile()
            with patch.dict(runner.EXTENSIONS, {args.package: recipe}):
                with tempfile.TemporaryDirectory(dir=work) as runtime:
                    runner.run(gate, args, Path(runtime))
                recipe["http"]["groups"]["restore"][0]["expect"]["version"] = "wrong"
                with tempfile.TemporaryDirectory(dir=work) as runtime, self.assertRaisesRegex(ValueError, "probe-read"):
                    runner.run(gate, args, Path(runtime))

    @staticmethod
    def release_mount(tmp):
        for _ in range(10):
            try:
                tmp.cleanup()
                return
            except PermissionError:
                time.sleep(0.25)
        tmp.cleanup()
