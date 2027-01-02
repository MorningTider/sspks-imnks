"""Offline gate tests. These fixtures never issue a passing acceptance report."""
from contextlib import ExitStack, nullcontext
import io
import json
import os
from pathlib import Path
import signal
import subprocess
import tarfile
import tempfile
from types import SimpleNamespace
import unittest
from unittest.mock import call, patch

from sspks.upgrade import native_probe as probe, verify_schema_upgrade as gate


def fixture():
    """An independent ARM fixture with its own journal, ledger, files and HTTP scenario."""
    sample = "Synthetic record data: ${name}"
    groups = {
        "login": [{"id": "access", "path": "session", "body": {"password": "${password}"},
                   "expect": {"accessToken": {"nonempty": True}}, "capture": {"token": "accessToken"}}],
        "upload": [{"id": "put", "path": "sets/${collection}", "headers": {"Authorization": "Bearer ${token}"},
                    "status": [201], "expect": {"recordId": {"positiveId": True}}, "capture": {"key": "recordId"},
                    "upload": {"field": "data", "filename": "${name}.txt", "type": "text/plain", "data": sample}},
                   {"group": "read"}],
        "read": [{"id": "info", "path": "records/${key}", "capture": {"resource": "files.format=txt.id"}},
                 {"id": "content", "path": "resources/${resource}", "bytes": sample},
                 {"id": "range", "path": "resources/${resource}", "headers": {"Range": "bytes=0-11"},
                  "status": [206], "bytes": sample, "limit": 12}],
        "seed": [{"id": "fresh", "path": "init", "expect": {"needsSetup": True}},
                 {"id": "init", "path": "init", "body": {"token": "${credential}"}, "status": [201]},
                 {"group": "login"}, {"id": "create", "path": "sets", "body": {}, "status": [201],
                                      "capture": {"collection": "id"}},
                 {"set": {"name": "before"}}, {"group": "upload"}],
        "verify": [{"group": "login"}, {"set": {"name": "before"}}, {"group": "read"},
                   {"set": {"name": "after"}}, {"group": "upload"}],
    }
    return {
        "database": "fixture_db", "postgresMajor": 16,
        "extensions": ["hstore", "uuid-ossp"], "initializeExtensions": ["hstore"],
        "ledger": {"schema": "fixture", "table": "history", "timestamp": "ts", "id": "n", "hash": "checksum"},
        "journal": {"path": "index.json", "name": "script", "entries": "steps", "index": "sequence",
                    "time": "stamp", "suffix": ".ddl"},
        "runnerImage": "sha256:" + "b" * 64, "databaseImage": "sha256:" + "a" * 64,
        "sourceChecks": {"platform": "linux/arm64", "nativeCheck": True},
        "sourceArchive": "sources/code.tar", "sourceRecord": "provenance/build.json",
        "sourceTools": "tools", "sourceHooks": "lifecycle", "sourceMigrations": "src/sql",
        "tools": ["controller.py", "policy.py"], "controller": "controller.py", "program": "bin/service",
        "requiredFiles": ["app/main", "app/migrate"], "versionPattern": r"\d+\.\d+\.\d+-\d+",
        "arguments": [], "workingDirectory": "app", "migration": "migrate", "launch": "main",
        "storage": "records", "secrets": ["credential"], "env": {"DB": "${databaseUrl}", "KEY": "${credential}"},
        "directEnv": {}, "serviceConfig": {"format": 2},
        "protection": {"pointer": "checkpoint.json", "result": "result.json", "parent": "backups",
                       "pointerField": "configurationBackup", "requiredEntries": ["service.json"],
                       "optionalEntries": ["checkpoint.json", "result.json"],
                       "health": "/health", "response": {"state": "ready"}},
        "http": {"port": 8100, "prefix": "/test/", "preserve": ["key", "collection"],
                 "distinct": "key", "groups": groups},
    }


class ProfileTest(unittest.TestCase):
    def setUp(self):
        contract = {"verifier": "synthetic", "requirements": {"postgresMajor": 16}, "migrations": "app/migrations",
                    "inventory": "provenance/payload.json", "metadata": "manifest.json", "receipt": "receipt.json",
                    "policy": "policy.py", "kind": "test-only",
                    "checks": ["appendOnlySql", "isolatedPg16Migration", "isolatedHttpImports",
                               "previousSchemaReviewed", "interruptedRetry", "healthCheck"]}
        for key, value in (("CONTRACTS", {"alpha": contract}), ("PROFILES", {"synthetic": fixture()})):
            patcher = patch.object(gate, key, value)
            patcher.start()
            self.addCleanup(patcher.stop)
        gate.configure("alpha")


class SchemaUpgradeTest(ProfileTest):
    def setUp(self):
        super().setUp()
        temp = tempfile.TemporaryDirectory()
        self.addCleanup(temp.cleanup)
        self.root = Path(temp.name)
        self.previous = self.root / "previous"
        self.target = self.root / "target"
        self.stage(self.previous, 1)
        self.stage(self.target, 2)
        self.arguments = SimpleNamespace(stage=self.target, previous_root=[self.previous],
                                         output=self.root / "result.json", source_commit="2" * 40,
                                         package_version="2.1.0-2", pg_image="sha256:" + "a" * 64,
                                         runner_image="sha256:" + "b" * 64, protection_scripts=None)

    def test_contract_refuses_unknown_or_invalid_checks_even_before_a_baseline_exists(self):
        for checks in ([], ["healthCheck", "healthCheck"], ["notProvided"], ["isolatedPg18Migration"]):
            with self.subTest(checks=checks), patch.dict(gate.CONTRACT, checks=checks), \
                    self.assertRaisesRegex(gate.Refused, "unsupported migration checks"):
                gate.configure("alpha")
        with patch.dict(gate.PROFILE["protection"], protocolVersion=2), \
                self.assertRaisesRegex(gate.Refused, "native upgrade protocol"):
            gate.configure("alpha")

    def test_only_declared_and_verified_results_can_enter_the_report(self):
        before = gate.package(self.previous)
        after = gate.package(self.target, True)
        sources = [(self.previous, before)]
        http = {"ready": True, "writes": 1, "reads": 2}
        run = {"postgresMajor": 16, "http": {"previous": http, "target": http}, "interruptedRetry": True,
               "previousMigrationSha256": before["fingerprint"], "previousCount": 1, "targetCount": 2,
               "previousVersion": before["meta"]["packageVersion"], "previousFilesSha256": before["filesSha256"],
               "previousSourceCommit": before["meta"]["sourceCommit"]}
        self.assertEqual(gate.confirmed_checks(sources, after, [run]), dict.fromkeys(gate.CONTRACT["checks"], True))
        with patch.dict(gate.CONTRACT, checks=["healthCheck"]):
            self.assertEqual(gate.confirmed_checks(sources, after, [run]), {"healthCheck": True})
        for invalid in ({"previousCount": 2}, {"targetCount": 3}, {"interruptedRetry": False},
                        {"postgresMajor": 15}, {"previousMigrationSha256": "0" * 64},
                        {"http": {"previous": http, "target": {**http, "writes": 0}}},
                        {"http": {"previous": {**http, "ready": False}, "target": http}}):
            with self.subTest(invalid=invalid), self.assertRaisesRegex(gate.Refused, "unproved migration"):
                gate.confirmed_checks(sources, after, [{**run, **invalid}])
        with self.assertRaises(gate.Refused):
            gate.confirmed_checks(sources, after, [])

    def test_requirements_bind_only_the_verified_values_with_exact_types(self):
        target = gate.package(self.target, True)
        runs = [{"postgresMajor": 16}]
        expected = {"postgresMajor": 16, "databaseImage": self.arguments.pg_image,
                    "runnerImage": self.arguments.runner_image,
                    "sourceChecks": {"platform": "linux/arm64", "nativeCheck": True}}
        with patch.dict(gate.CONTRACT, requirements=expected):
            self.assertEqual(gate.confirmed_requirements(self.arguments, target, runs), expected)
            for change in ({"databaseImage": "sha256:" + "c" * 64}, {"runnerImage": "unknown"},
                           {"sourceChecks": {"platform": "linux/arm64", "nativeCheck": 1}},
                           {"unverified": True}):
                with self.subTest(change=change), patch.dict(expected, change), self.assertRaises(gate.Refused):
                    gate.confirmed_requirements(self.arguments, target, runs)
            with self.assertRaises(gate.Refused):
                gate.confirmed_requirements(self.arguments, target, [*runs, {"postgresMajor": 17}])
        self.assertEqual(gate.confirmed_requirements(self.arguments, target, runs), {"postgresMajor": 16})

    def test_profile_selects_the_ledger_extensions_and_platform(self):
        with patch.object(gate, "docker", return_value="yes"), \
                patch.object(gate, "sql", side_effect=["16", "2", "", "", "a|10", "", "t", ""]) as sql:
            gate.initialize("test", "f" * 64)
            gate.ledger("test", ["a|10"])
            gate.interrupt("test", "f" * 64)
            gate.verify_interruption("test")
        statements = [item.args[1] for item in sql.call_args_list]
        self.assertIn("('hstore','uuid-ossp')", statements[1])
        self.assertEqual(statements[3], 'CREATE EXTENSION "hstore";')
        self.assertIn('SELECT "checksum","ts"::text FROM "fixture"."history"', statements[4])
        self.assertIn('ORDER BY "ts"::bigint,"n"', statements[4])
        self.assertIn('BEFORE INSERT ON "fixture"."history"', statements[5])
        self.assertIn('NEW."checksum"', statements[5])
        self.assertIn('DROP TRIGGER acceptance_fault ON "fixture"."history"', statements[7])
        with patch.object(gate, "verify_image") as inspect:
            gate.verify_images(self.arguments)
            inspect.assert_called_with(self.arguments.runner_image, platform="linux/arm64")

    def test_untrusted_image_or_wrong_platform_is_rejected(self):
        with patch.object(gate, "docker") as docker:
            with patch.object(self.arguments, "runner_image", "sha256:" + "c" * 64), \
                    self.assertRaisesRegex(gate.Refused, "trusted profile"):
                gate.verify(self.arguments)
            docker.assert_not_called()
            docker.return_value = self.arguments.runner_image + " linux/amd64"
            with self.assertRaisesRegex(gate.Refused, "incompatible"):
                gate.verify_image(self.arguments.runner_image, platform=gate.PLATFORM)

    def test_rejects_ambiguous_journal_and_unsafe_identifiers_before_docker(self):
        for section, key, value in (("journal", "path", "../index.json"), ("journal", "index", "stamp"),
                                    ("journal", "suffix", ".ext.sql"), ("journal", "time", "1ts"),
                                    ("ledger", "table", 'bad"name'), ("ledger", "hash", "foo.bar"),
                                    (None, "extensions", ["invalid;"]), (None, "initializeExtensions", ["missing"])):
            profile = fixture()
            (profile[section] if section else profile)[key] = value
            with self.subTest(key=key, value=value), patch.dict(gate.PROFILES, synthetic=profile), \
                    self.assertRaises(gate.Refused):
                gate.configure("alpha")
        with patch.object(gate, "sql") as sql, self.assertRaises(gate.Refused):
            gate.interrupt("test", "incomplete")
        sql.assert_not_called()

    def test_delivery_checks_offline_result_before_isolated_rehearsal(self):
        before, after = gate.migrations(self.previous), gate.migrations(self.target)
        result = {"packageCheckPassed": True, "databaseChecked": False, "schemaUpgradeEvidence": True,
                  "previousMigrationSha256": before["fingerprint"], "applicationMigrationSha256": after["fingerprint"],
                  "previousMigrations": 1, "targetMigrations": 2}
        (self.target / gate.REPORT).write_text("fixture")
        meta = json.loads((self.target / gate.META).read_bytes())
        meta["schemaUpgradeAcceptanceSha256"] = gate.sha(self.target / gate.REPORT)
        (self.target / gate.META).write_text(json.dumps(meta))
        with patch.object(gate, "verify_image"), patch.object(gate, "container", return_value=nullcontext("app")), \
                patch.object(gate, "run_pair") as run, \
                patch.object(gate, "docker", return_value=json.dumps(result)) as command:
            gate.check_delivery(self.arguments)
            run.assert_called_once()
            self.assertIn("hooks", run.call_args.kwargs)
            self.assertIn("--previous-root", command.call_args.args)
            self.assertNotIn("--execute", command.call_args.args)
            for field, value in (("previousMigrations", 2), ("databaseChecked", True),
                                 ("schemaUpgradeEvidence", False), ("packageCheckPassed", False)):
                command.return_value = json.dumps({**result, field: value})
                with self.subTest(field=field), self.assertRaises(gate.Refused):
                    gate.check_delivery(self.arguments)
            run.assert_called_once()

    def test_same_schema_runs_real_hook_sequence_and_protection_without_report(self):
        previous = self.root / "same-schema"
        self.stage(previous, 2)
        meta = json.loads((previous / gate.META).read_bytes())
        meta["packageVersion"] = "2.1.0-1"
        (previous / gate.META).write_text(json.dumps(meta))
        self.arguments.previous_root = [previous]
        digest = gate.migrations(previous)["fingerprint"]
        result = {"packageCheckPassed": True, "databaseChecked": False, "schemaUpgradeEvidence": False,
                  "previousMigrationSha256": digest, "applicationMigrationSha256": digest,
                  "previousMigrations": 2, "targetMigrations": 2}
        scripts = self.root / "scripts"
        scripts.mkdir()
        for name in ("sspks-upgrade", "sspks-original-start-stop-status"):
            (scripts / name).touch()
        self.arguments.protection_scripts = scripts
        actions = []

        def execute(*args, **kwargs):
            if "--previous-root" in args:
                return json.dumps(result)
            config = json.loads(kwargs["data"])
            self.assertEqual(config["protectionVersion"], self.arguments.package_version)
            self.assertRegex(config["credential"], "^[a-f0-9]{64}$")
            self.assertEqual(config["previousDigest"], config["targetDigest"])
            actions.append(args[-2:])
            return "native-start" if args[-2] in ("preupgrade", "retry") else ""

        with patch.object(gate, "verify_image"), patch.object(gate, "initialize"), patch.object(gate, "ledger") as ledger, \
                patch.object(gate, "container", return_value=nullcontext("app")) as container, \
                patch.object(gate, "docker", side_effect=execute):
            gate.check_delivery(self.arguments)
        self.assertEqual(actions, [("migrate", "previous"), ("preupgrade", "previous"),
                                   ("postupgrade", "target"), ("retry", "target")])
        self.assertIn(f"type=bind,src={scripts},dst=/protection,readonly", container.call_args.args)
        self.assertIn("linux/arm64", container.call_args.args)
        self.assertEqual(ledger.call_count, 4)
        self.assertFalse(self.arguments.output.exists())

    def test_malformed_hook_and_altered_delivery_refused_before_rehearsal(self):
        hooks = self.root / "hooks"
        hooks.mkdir()
        gate.stage_hooks(self.target, hooks)
        self.assertEqual((hooks / "preupgrade").read_bytes(), b"#!/bin/sh\n")
        with self.assertRaisesRegex(gate.Refused, "duplicate"):
            gate.stage_hooks(self.target, hooks)
        (self.target / gate.REPORT).write_text("unexpected")
        with patch.object(gate, "docker") as docker, self.assertRaisesRegex(gate.Refused, "digest mismatch"):
            gate.check_delivery(self.arguments)
        docker.assert_not_called()

    def test_final_delivery_restarts_target_in_same_database_and_requires_fresh_proof(self):
        previous = gate.package(self.previous)
        target = gate.package(self.target, True)
        hooks = self.root / "hooks"
        with patch.object(gate, "initialize"), patch.object(gate, "ledger") as ledger, \
                patch.object(gate, "container", side_effect=lambda *a, **kw: nullcontext(
                    "pg" if "--user" in a and "postgres" in a else "app")), \
                patch.object(gate, "docker") as command:
            command.side_effect = ["", "native-start", "", "native-start", "native-start"]
            gate.run_pair(self.arguments, self.previous, previous, target, hooks=hooks, restart=True)
            self.assertEqual([item.args[-2:] for item in command.call_args_list], [
                ("migrate", "previous"), ("preupgrade", "previous"), ("postupgrade", "target"),
                ("retry", "target"), ("restart", "target")])
            self.assertEqual(ledger.call_args_list[-2:], [call("pg", target["ledger"])] * 2)
            command.side_effect = ["", "native-start", "", "native-start", ""]
            with self.assertRaisesRegex(gate.RestartRefused, "missing application start evidence"):
                gate.run_pair(self.arguments, self.previous, previous, target, hooks=hooks, restart=True)

    def test_install_hooks_are_staged_and_duplicate_members_rejected(self):
        archive = self.target / gate.PROFILE["sourceArchive"]
        seen = False
        for name in ("preinst", "postinst", "postinst"):
            with tarfile.open(archive, "a") as tar:
                entry = tarfile.TarInfo("lifecycle/" + name)
                body = b"#!/bin/sh\nexit 0\n"
                entry.size = len(body)
                tar.addfile(entry, io.BytesIO(body))
            with tempfile.TemporaryDirectory() as folder:
                if name == "postinst" and seen:
                    with self.assertRaisesRegex(gate.Refused, "duplicate"):
                        gate.stage_hooks(self.target, Path(folder))
                else:
                    gate.stage_hooks(self.target, Path(folder))
                    self.assertEqual((Path(folder) / name).read_bytes(), body)
            seen = name == "postinst"

    def test_reinstall_must_start_from_a_separate_verified_preupgrade_database(self):
        import hashlib

        def transfer(instance, command, stream, *, restore=False):
            if restore:
                self.assertEqual((instance, command[0]), ("clone", "pg_restore"))
                stream.seek(0)
                self.assertEqual(stream.read(), b"old-data")
            else:
                self.assertEqual((instance, command[0]), ("old", "pg_dump"))
                stream.write(b"old-data")
                return hashlib.sha256(b"old-data").hexdigest().encode()

        for database in ("clone", "old"):
            with self.subTest(database=database), patch.object(gate, "initialize") as init, \
                    patch.object(gate, "transfer_snapshot", side_effect=transfer), \
                    patch.object(gate, "database_container", return_value=nullcontext(database)), \
                    patch.object(gate, "ledger") as check:
                recovery = gate.reinstall_database(None, "old", {"db": "test"},
                                                  {"ledger": [1]}, {"ledger": [1, 2]})
                if database == "old":
                    with self.assertRaisesRegex(gate.Refused, "database reused"), recovery:
                        self.fail("must reject original database")
                    init.assert_not_called()
                    continue
                with recovery as clone:
                    self.assertEqual(clone, "clone")
                    check.assert_called_once_with("clone", [1])
                self.assertEqual(check.call_args_list, [call("clone", [1]), call("clone", [1, 2])])

    def test_restore_requires_fresh_containers_verified_state_and_readback(self):
        previous, target = gate.package(self.previous), gate.package(self.target, True)
        homes = []
        from contextlib import contextmanager

        @contextmanager
        def sandbox(*args, **kwargs):
            name = "pg" if "postgres" in args else "app"
            if not homes:
                name += "-new" if instances else "-old"
            else:
                name += homes[0][2:]
            self.assertNotIn(name, homes)
            homes.append(name)
            instances.append(name)
            try:
                yield name
            finally:
                homes.pop()

        import hashlib
        def transfer(source, command, stream, *, restore=False):
            self.assertIn(source, homes)
            content = b"database" if source.startswith("pg") else b"state"
            if not restore:
                stream.write(content)
            else:
                self.assertTrue(source.endswith("-new"))
                stream.seek(0)
                self.assertEqual(stream.read(), content)
                if failure == "state":
                    return b"wrong"
            return hashlib.sha256(content).hexdigest().encode()

        for failure in ("", "state", "readback", "database"):
            instances = []
            with self.subTest(failure=failure), patch.object(gate, "initialize"), \
                    patch.object(gate, "container", side_effect=sandbox), \
                    patch.object(gate, "transfer_snapshot", side_effect=transfer), \
                    patch.object(gate, "ledger") as ledger, patch.object(gate, "docker") as command:
                command.side_effect = ["", "native-start", "", "native-start", "native-start",
                                       "" if failure == "readback" else "native-start"]
                if failure == "database":
                    ledger.side_effect = [None] * 5 + [gate.Refused("ledger mismatch")]
                def run():
                    return gate.run_pair(self.arguments, self.previous, previous, target,
                                         hooks=self.root / "hooks", restart=True, restore=True)
                if failure:
                    with self.assertRaises(gate.BackupRefused):
                        run()
                else:
                    self.assertIs(run(), True)
                    self.assertEqual(instances, ["pg-old", "app-old", "pg-new", "app-new"])
                    self.assertEqual(ledger.call_args_list[-2:], [call("pg-new", target["ledger"])] * 2)
                    self.assertEqual(command.call_args.args[2], "app-new")
                self.assertFalse(homes)

    def stage(self, folder, count):
        def put(name, value):
            path = folder / name
            path.parent.mkdir(exist_ok=True, parents=True)
            path.write_bytes(value)
            return path

        commit = str(count) * 40
        inputs = {}
        entries = []
        for i in range(count):
            tag = f"{i:04}_test"
            entries.append({"script": tag, "sequence": i, "stamp": 100 + i})
            inputs["app/migrations/" + tag + ".ddl"] = f"SELECT {i};".encode()
        inputs["app/migrations/index.json"] = json.dumps({"steps": entries}).encode()
        for name in gate.PROFILE["tools"]:
            inputs[name] = b"# test"
        source = put(gate.PROFILE["sourceArchive"], b"")
        with tarfile.open(source, "w", pax_headers={"comment": commit}) as archive:
            for name, content in inputs.items():
                put(name, content)
                archived = ("src/sql/" + name.split("/")[-1] if name.startswith("app/") else "tools/" + name)
                entry = tarfile.TarInfo(archived)
                entry.size = len(content)
                archive.addfile(entry, io.BytesIO(content))
            for name in ("preupgrade", "postupgrade"):
                entry = tarfile.TarInfo("lifecycle/" + name)
                entry.size = len(b"#!/bin/sh\n")
                archive.addfile(entry, io.BytesIO(b"#!/bin/sh\n"))
        put(gate.PROFILE["program"], b"test").chmod(0o755)
        for name in gate.PROFILE["requiredFiles"]:
            put(name, b"test")
        put(gate.PROFILE["sourceRecord"], json.dumps({
            "sourceCommit": commit, **gate.PROFILE["sourceChecks"], "sourceArchiveSha256": gate.sha(source),
        }).encode())
        inventory = put(gate.INVENTORY, json.dumps({"files": gate.inventory(folder)}).encode())
        put(gate.META, json.dumps({
            "sourceCommit": commit, "packageVersion": "2.1.0-" + str(count),
            "applicationMigrationSha256": gate.migrations(folder)["fingerprint"],
            "schemaUpgradePolicySha256": gate.sha(folder / gate.CONTRACT["policy"]),
            "controllerSha256": gate.sha(folder / gate.PROFILE["controller"]),
            "payloadInventorySha256": gate.sha(inventory),
        }).encode())

    def test_cannot_change_previous_sql_or_time_even_with_rebuilt_metadata(self):
        old = gate.package(self.previous)
        new = gate.package(self.target, True)
        gate.check_pair(old, new)
        new["ledger"][0] = "f" * 64 + "|100"
        with self.assertRaisesRegex(gate.Refused, "history"):
            gate.check_pair(old, new)
        new = gate.package(self.target, True)
        new["entries"][0]["stamp"] += 1
        with self.assertRaisesRegex(gate.Refused, "history"):
            gate.check_pair(old, new)

    def test_missing_journal_entry_disallowed(self):
        (self.target / "app/migrations/extra.ddl").write_text("SELECT 42;")
        with self.assertRaisesRegex(gate.Refused, "unjournaled"):
            gate.migrations(self.target)

    def test_inventory_covers_permissions_and_rejects_escaping_links(self):
        (self.target / "app/main").chmod(0o755)
        with self.assertRaisesRegex(gate.Refused, "inventory"):
            gate.package(self.target, True)
        (self.target / "escape").symlink_to(self.previous)
        with self.assertRaisesRegex(gate.Refused, "link"):
            gate.inventory(self.target)

    def test_changed_source_refused_before_execution(self):
        (self.target / gate.PROFILE["sourceArchive"]).write_bytes(b"changed")
        with patch.object(gate, "docker") as docker, self.assertRaisesRegex(gate.Refused, "provenance"):
            gate.verify(self.arguments)
        docker.assert_not_called()
        self.assertFalse(self.arguments.output.exists())

    def test_wrong_requested_release_or_source_refused(self):
        for name, value in (("package_version", "2.1.0-9"), ("source_commit", "c" * 40)):
            with patch.object(self.arguments, name, value), self.assertRaisesRegex(gate.Refused, "identity"):
                gate.verify(self.arguments)
        self.assertFalse(self.arguments.output.exists())

    def test_all_previous_roots_checked_before_docker_and_existing_output_preserved(self):
        self.arguments.previous_root.append(self.target)
        with patch.object(gate, "docker") as docker, self.assertRaisesRegex(gate.Refused, "older"):
            gate.verify(self.arguments)
        docker.assert_not_called()
        self.arguments.output.write_bytes(b"existing")
        with self.assertRaisesRegex(gate.Refused, "must be new"):
            gate.verify(self.arguments)
        self.assertEqual(self.arguments.output.read_bytes(), b"existing")

    def test_select_newest_build_for_each_verified_migration_history(self):
        older = self.root / "older"
        self.stage(older, 1)
        meta = json.loads((older / gate.META).read_bytes())
        meta["packageVersion"] = "2.1.0-0"
        (older / gate.META).write_text(json.dumps(meta))
        newer = self.root / "newer"
        self.stage(newer, 3)
        target = gate.package(newer, True)
        for roots in ([self.target, older, self.previous], [self.previous, older, self.target]):
            selected = gate.select_sources(roots, target)
            self.assertEqual({root for root, _ in selected}, {self.previous, self.target})

    def test_no_report_on_runtime_failure(self):
        with patch.object(gate, "verify_image"), patch.object(gate, "run_pair", side_effect=gate.Refused("failed")):
            with self.assertRaisesRegex(gate.Refused, "failed"):
                gate.verify(self.arguments)
        self.assertFalse(self.arguments.output.exists())

    def test_ledger_requires_exact_hash_timestamp_order_and_length(self):
        for rows in ("", "a|2", "a|1\nb|2"):
            with patch.object(gate, "sql", return_value=rows), self.assertRaisesRegex(gate.Refused, "ledger"):
                gate.ledger("isolated", ["a|1"])
        with patch.object(gate, "sql", return_value="f"), self.assertRaisesRegex(gate.Refused, "fault"):
            gate.verify_interruption("isolated")

    def test_requires_local_image_id_and_redacts_subprocess_logs(self):
        with patch.object(gate, "docker") as docker, self.assertRaises(gate.Refused):
            gate.verify_image("postgres:latest")
        docker.assert_not_called()
        result = subprocess.CompletedProcess([], 1, "sensitive", "sensitive")
        with patch.dict(os.environ, {}, clear=True), patch.object(subprocess, "run", return_value=result) as run, \
                self.assertRaises(gate.Refused) as error:
            gate.docker("exec", "-i", "isolated", data="sensitive")
        self.assertNotIn("sensitive", str(error.exception))
        self.assertEqual(run.call_args.args[0][:3], ["docker", "--host", "unix:///var/run/docker.sock"])

    def test_fixed_local_host_is_independent_of_worker_home_and_docker_context(self):
        host = "unix:///Users/worker/.docker/run/docker.sock"
        env = {"DOCKER_HOST": host, "DOCKER_CONTEXT": "remote", "DOCKER_CONFIG": "/untrusted",
               "HOME": "/tmp/build/home", "PATH": "/usr/bin", "RECIPE_DOCKER_HOST": "ssh://other"}
        result = subprocess.CompletedProcess([], 0, "ok", "")
        with patch.dict(os.environ, env, clear=True), patch.object(subprocess, "run", return_value=result) as run:
            gate.docker("image", "inspect", "image")
        self.assertEqual(run.call_args.args[0][:3], ["docker", "--host", host])
        self.assertEqual(run.call_args.kwargs["env"], {"PATH": "/usr/bin", "HOME": "/tmp/build/home"})

    def test_rejects_remote_or_ambiguous_socket_paths_before_docker(self):
        for host in ("", "tcp://127.0.0.1:2375", "ssh://other", "http://remote", "unix://remote/socket",
                     "unix:////other/socket", "unix:///", "unix:///tmp/../docker.sock", "unix://relative",
                     "unix:///one?arg", "unix:///socket#fragment", "unix:///line\n", "unix:///%2Fsocket"):
            with self.subTest(host=host), patch.dict(os.environ, DOCKER_HOST=host), patch.object(subprocess, "run") as run:
                with self.assertRaises(gate.Refused):
                    gate.docker("create")
                run.assert_not_called()

    def test_termination_during_nested_creation_cleans_both_containers_in_order(self):
        created = []
        removed = []

        def docker(action, *args, **kwargs):
            if action == "create":
                self.assertIn("--rm", args)
                created.append(str(len(created) + 1) * 64)
                if len(created) == 2:
                    os.kill(os.getpid(), signal.SIGTERM)
                return created[-1]
            if action == "rm":
                removed.append(args[-1])

        with patch.object(gate, "docker", side_effect=docker), self.assertRaises(SystemExit) as exit_code:
            with gate.cancel_on_term(), gate.container(), gate.container():
                self.fail("cancellation was ignored")
        self.assertEqual(exit_code.exception.code, 143)
        self.assertEqual(removed, list(reversed(created)))

    def test_start_failure_removes_only_newly_created_container(self):
        identifier = "a" * 64
        with patch.object(gate, "docker", side_effect=[identifier, gate.Refused("start failed"), ""]) as run:
            with self.assertRaisesRegex(gate.Refused, "start failed"), gate.container("--network", "none"):
                self.fail("unexpected start")
        self.assertIn("--pull=never", run.call_args_list[0].args)
        run.assert_called_with("rm", "--force", "--volumes", identifier)


class NativeLifecycleTest(ProfileTest):
    def setUp(self):
        super().setUp()
        probe.configure(gate.PROFILE, gate.PACKAGE)
        temp = tempfile.TemporaryDirectory()
        self.addCleanup(temp.cleanup)
        self.state = Path(temp.name)
        state = patch.object(probe, "STATE", self.state)
        state.start()
        self.addCleanup(state.stop)
        self.config = {"previousDigest": "a" * 64, "targetDigest": "b" * 64,
                       "sourceCommit": "c" * 40, "previousCount": 1, "targetCount": 2,
                       "db": "fixture", "credential": "fixture"}

    @staticmethod
    def write(path, data):
        path.write_bytes(data)
        path.chmod(0o600)

    def test_fresh_state_archive_preserves_nested_files_modes_and_empty_directories(self):
        for name in ("nested/library/doc.bin", "alternate/app-data/sample"):
            with self.subTest(name=name), tempfile.TemporaryDirectory() as root:
                state = Path(root) / "original"
                target = Path(root) / "restored"
                state.mkdir(mode=0o700)
                data = state / name
                data.parent.mkdir(parents=True)
                data.write_bytes(bytes(range(256)))
                data.chmod(0o640)
                (state / "empty").mkdir()
                (state / "sample.json").write_text("{}")
                (state / "sample.json").chmod(0o600)
                archive = io.BytesIO()
                with patch.object(probe, "STATE", state):
                    probe.state_archive(archive)
                with patch.object(probe, "STATE", target):
                    probe.restore_state(io.BytesIO(archive.getvalue()))
                    reread = io.BytesIO()
                    probe.state_archive(reread)
                    self.assertEqual(archive.getvalue(), reread.getvalue())
                    with self.assertRaises(FileExistsError):
                        probe.restore_state(io.BytesIO(archive.getvalue()))
                self.assertEqual((target / name).read_bytes(), data.read_bytes())
                self.assertTrue((target / "empty").is_dir())

    def test_restore_refuses_escape_links_and_missing_sample(self):
        for name, kind in (("../outside", tarfile.REGTYPE), ("/outside", tarfile.REGTYPE),
                           ("link", tarfile.SYMTYPE), ("data", tarfile.REGTYPE)):
            with self.subTest(name=name), tempfile.TemporaryDirectory() as folder, \
                    patch.object(probe, "STATE", Path(folder) / "destination"):
                raw = io.BytesIO()
                with tarfile.open(fileobj=raw, mode="w") as archive:
                    member = tarfile.TarInfo(name)
                    member.type = kind
                    member.linkname = "../outside" if member.issym() else ""
                    archive.addfile(member)
                raw.seek(0)
                with self.assertRaises((probe.Failure, FileNotFoundError)):
                    probe.restore_state(raw)
                self.assertFalse((Path(folder) / "outside").exists())
        (self.state / "symlink").symlink_to("missing")
        with self.assertRaises(probe.Failure):
            probe.state_archive(io.BytesIO())

    def test_multiple_configured_backup_files_require_seed_data(self):
        protection = {**gate.PROFILE["protection"], "requiredEntries": ["state.ini", "settings.json"],
                      "configEntry": "settings.json", "protocolVersion": 1, "portField": "listen",
                      "environmentField": "env", "previousDigestField": "original"}
        probe.configure({**gate.PROFILE, "protection": protection}, "alpha")
        with self.assertRaisesRegex(probe.Failure, "service-config"):
            probe.original_files(self.config)
        protection["seedFiles"] = {"state.ini": "secret=${credential}"}
        files = probe.original_files(self.config)
        self.assertEqual(files["state.ini"], b"secret=fixture")
        service = json.loads(files["settings.json"])
        self.assertEqual((service["format"], service["listen"], service["env"]["KEY"]), (2, 8100, "fixture"))
        self.assertNotIn("port", service)
        self.assertEqual(json.loads(files[probe.GUARD])["original"], "previous-run")
        self.assertNotIn("service.json", files)

    def test_rejects_unknown_protocol_or_ambiguous_service_configuration(self):
        for change in ({"protocolVersion": True}, {"protocolVersion": 0}, {"configEntry": "../bad"},
                       {"portField": "environment"}, {"requiredEntries": ["a.json", "b.json"]}):
            profile = {**gate.PROFILE, "protection": {**gate.PROFILE["protection"], **change}}
            with self.subTest(change=change), self.assertRaisesRegex(probe.Failure, "service-config"):
                probe.configure(profile, "alpha")

    def test_scenario_assignments_without_http_cannot_verify_evidence(self):
        group = [{"set": {"key": 1, "collection": 2}}]
        with patch.dict(gate.PROFILE["http"]["groups"], seed=group), self.assertRaisesRegex(probe.Failure, "http-evidence"):
            probe.exercise(True, self.config)
        self.assertFalse((self.state / "sample.json").exists())

    def test_backup_has_only_original_private_files_and_live_service_config(self):
        files = probe.original_files(self.config)
        folder = self.state / "backups" / "snapshot"
        folder.parent.mkdir(mode=0o700)
        folder.mkdir(mode=0o700)
        guard = {"oldMigrationSha256": self.config["previousDigest"], "configurationBackup": str(folder)}
        self.write(self.state / probe.GUARD, json.dumps(guard).encode())
        self.write(self.state / "service.json", files["service.json"])
        for name, content in files.items():
            self.write(folder / name, content)

        def check():
            return probe.check_backup(files, self.config["previousDigest"])

        self.assertEqual(check(), folder)
        self.write(folder / "database.sql", b"unexpected")
        with self.assertRaisesRegex(probe.Failure, "backup-contents"):
            check()
        (folder / "database.sql").unlink()
        for name, content in files.items():
            self.write(folder / name, b"changed")
            with self.subTest(name=name), self.assertRaisesRegex(probe.Failure, "backup-contents"):
                check()
            self.write(folder / name, content)
        self.write(self.state / "service.json", b"changed")
        with self.assertRaisesRegex(probe.Failure, "service-config"):
            check()
        (folder / "service.json").unlink()
        (folder / "service.json").symlink_to(self.state / "service.json")
        with self.assertRaisesRegex(probe.Failure, "backup-file"):
            check()

    def test_reject_stale_or_unverified_receipt_on_retry(self):
        result = dict(passed=True, databaseChecked=True, sourceCommit=self.config["sourceCommit"],
                      applicationMigrationSha256=self.config["targetDigest"], previousMigrations=1,
                      verifiedMigrations=2, migrationsRun=True, schemaChanged=True)
        self.write(self.state / probe.RESULT, json.dumps(result).encode())
        probe.check_receipt(self.config, retry=False)
        with self.assertRaisesRegex(probe.Failure, "upgrade-receipt"):
            probe.check_receipt(self.config, retry=True)
        result.update(previousMigrations=2, migrationsRun=False)
        self.write(self.state / probe.RESULT, json.dumps(result).encode())
        probe.check_receipt(self.config, retry=True)
        for key, value in (("databaseChecked", False), ("verifiedMigrations", 1), ("sourceCommit", "old")):
            self.write(self.state / probe.RESULT, json.dumps({**result, key: value}).encode())
            with self.subTest(key=key), self.assertRaisesRegex(probe.Failure, "upgrade-receipt"):
                probe.check_receipt(self.config, retry=True)

    def test_cleanup_requires_removed_snapshot_and_intact_current_files(self):
        files = probe.original_files(self.config)
        backup = self.state / "snapshot"
        self.write(self.state / "service.json", files["service.json"])
        self.write(self.state / probe.RESULT, b"receipt")
        probe.check_cleanup(files, backup, b"receipt")
        for path in (backup, self.state / probe.GUARD, self.state / ".sspks-upgrade-pending"):
            path.touch()
            with self.subTest(path=path.name), self.assertRaisesRegex(probe.Failure, "protection-cleanup"):
                probe.check_cleanup(files, backup, b"receipt")
            path.unlink()
        with self.assertRaisesRegex(probe.Failure, "protection-retained"):
            probe.check_cleanup(files, backup, b"other")

    def test_configured_import_and_read_verify_exact_bytes_range_and_new_identity(self):
        spec = gate.PROFILE["http"]["groups"]
        upload = next(entry["upload"] for entry in spec["upload"] if "upload" in entry)
        config = dict(self.config, password="private")
        initial = probe.loopback.render(upload["data"], {"name": "before"}).encode()
        updated = probe.loopback.render(upload["data"], {"name": "after"}).encode()
        login = (200, b'{"accessToken":"opaque"}')
        info = (200, b'{"files":[{"id":42,"format":"txt"}]}')
        original = [info, (200, initial), (206, initial[:12])]
        new = [(201, b'{"recordId":2}'), info, (200, updated), (206, updated[:12])]
        seed = [(200, b'{"needsSetup":true}'), (201, b""), login,
                (201, b'{"id":3}'), (201, b'{"recordId":1}'), *original]
        with patch.object(probe.loopback.Client, "send", side_effect=seed):
            probe.exercise(True, config)
        with patch.object(probe.loopback.Client, "send", side_effect=[login, *original, *new]):
            probe.exercise(False, config)
        with patch.object(os, "readlink", return_value="/usr/bin/python3"), \
                patch.object(probe, "lifecycle_command") as action, patch.object(probe, "wait_healthy") as healthy, \
                patch.object(probe.loopback.Client, "send", side_effect=[login, *original]) as send:
            probe.lifecycle("restart", self.state, config)
            self.assertEqual(action.call_args_list, [
                call(self.state, "start"), call(self.state, "status"), call(self.state, "stop"),
                call(self.state, "status", expected=1)])
            healthy.assert_called_once_with(None)
            self.assertEqual([item.args[0]["path"] for item in send.call_args_list],
                             ["session", "records/1", "resources/42", "resources/42"])
        with patch.object(probe.loopback.Client, "send", side_effect=[login, info, (200, updated)]), \
                self.assertRaisesRegex(probe.Failure, "http-content"):
            probe.exercise(False, config, readback=True)
        with patch.dict(spec, restart=[{"id": "ping", "path": "health", "expect": {"state": "ready"}}]), \
                patch.object(probe.loopback.Client, "send", return_value=(200, b'{"state":"ready"}')), \
                self.assertRaisesRegex(probe.Failure, "http-evidence"):
            probe.exercise(False, config, readback=True)
        for index, response, error in [(2, (200, updated), "content"), (3, (206, initial[:11]), "range"),
                                       (4, (201, b'{"recordId":1}'), "identity-reused")]:
            sequence = [login, *original, *new]
            sequence[index] = response
            with self.subTest(error=error), patch.object(probe.loopback.Client, "send", side_effect=sequence), \
                    self.assertRaisesRegex(probe.Failure, error):
                probe.exercise(False, config)

    def test_dependency_mount_uses_contract_identity_and_rejects_invalid_names(self):
        (self.state / "preinst").touch()
        for identity in ("database-core>=2.0-1", "sql_engine:assets"):
            with patch.dict(gate.CONTRACT, dependency=identity):
                values = {}
                mounts = gate.install_mounts(SimpleNamespace(), self.state, values)
                self.assertEqual(len(values["privateDependencies"]), len(identity.split(":")))
                for dependency in values["privateDependencies"]:
                    self.assertIn("/var/packages/" + dependency + "/target:ro,", " ".join(mounts))
        for invalid in ("../other", "bad,target=/", gate.PACKAGE, "", "dep::other"):
            with patch.dict(gate.CONTRACT, dependency=invalid), self.assertRaises(gate.Refused):
                gate.install_mounts(SimpleNamespace(), self.state, {})

    @unittest.skipUnless(os.getenv("SSPKS_ACCEPTANCE_INTEGRATION") == "1", "requires isolated Docker")
    def test_upgrade_gap_and_reinstall_as_package_user(self):
        from sspks.acceptance.sspks_accept_sandbox import runner_image

        image = runner_image(gate, "amd64", "synthetic")
        with patch.object(gate, "PLATFORM", "linux/amd64"), patch.dict(gate.CONTRACT, dependency="db-core>=3.0"):
            self.install_containers(image)

    def install_containers(self, image):
        args = SimpleNamespace(runner_image=image)
        hooks = self.state / "scripts"
        hooks.mkdir(mode=0o755)
        pre = hooks / "preinst"
        post = hooks / "postinst"
        pre.write_text("""#!/bin/sh
set -eu
test "$(id -u)" != 0
test ! -e /previous && test ! -e "$SYNOPKG_PKGDEST" || exit 1
test -d /var/packages/db-core/target
test ! -x /var/packages/db-core/target
if [ "$SYNOPKG_PKG_STATUS" = UPGRADE ]; then
    test "$SYNOPKG_OLD_PKGVER" = 1-1
    touch "$SYNOPKG_PKGVAR/upgrade-only"
else
    test "$SYNOPKG_PKG_STATUS" = INSTALL
    test -z "${SYNOPKG_OLD_PKGVER-}"
    test ! -e "$SYNOPKG_PKGVAR/upgrade-only"
    touch "$SYNOPKG_PKGVAR/retry"
fi
touch "$SYNOPKG_PKGVAR/retained"
""")
        post.write_text("""#!/bin/sh
set -eu
test "$SYNOPKG_PKGVER" = 2-1
test -f "$SYNOPKG_PKGDEST/program"
test -f "$SYNOPKG_PKGVAR/retained"
if [ "$SYNOPKG_PKG_STATUS" = INSTALL ]; then
    test -f "$SYNOPKG_PKGVAR/retry"
else
    test ! -e "$SYNOPKG_PKGVAR/retry"
fi
""")
        for f in (pre, post):
            f.chmod(0o755)
        payload = self.state / "payload"
        payload.mkdir(mode=0o755)
        (payload / "program").touch()
        config = dict(self.config, package=gate.PACKAGE, profile=gate.PROFILE, previousVersion="1-1",
                      targetVersion="2-1", previousCount=2, previousDigest=self.config["targetDigest"])
        base = []
        for path in (gate.PROBE, gate.PROBE.with_name("sspks_upgrade_protocol.py"), gate.WORKER / "sspks_probe_http.py"):
            base.extend(["--mount", f"type=bind,src={path},dst=/{'probe.py' if path == gate.PROBE else path.name},readonly"])
        base += gate.install_mounts(args, hooks, config)
        target = ["--mount", f"type=bind,src={payload.resolve()},dst=/target,readonly"]
        with gate.container("--network", "none", "--user", "1000", "--entrypoint", "sleep", image, "240") as pg:
            def rehearse():
                with ExitStack() as active:
                    old = active.enter_context(gate.application_container(args, pg, base))
                    gate.docker("exec", "-i", old, "python3", "-IBS", "-c", """
import os, json, sys
os.umask(0o077)
sys.path.insert(0, "/")
import probe as p
config = json.load(sys.stdin)
p.configure(config["profile"], config["package"])
p.STATE.mkdir(mode=0o700)
backup = p.STATE / p.PROTECTION["parent"] / "copy"
backup.mkdir(mode=0o700, parents=True)
for name, body in p.original_files(config).items():
    (backup/name).write_bytes(body)
    if name in p.PROTECTION["requiredEntries"]:
        (p.STATE/name).write_bytes(body)
(p.STATE/p.GUARD).write_text(json.dumps({"configurationBackup": str(backup), "oldMigrationSha256": config["previousDigest"]}))
(p.STATE/"sample.json").write_text("{}")
""", data=json.dumps(config))
                    # This fixture exercises real isolated hooks. DB cloning and HTTP readback have separate tests.
                    original = gate.docker
                    def without_service(*cmd, **kwargs):
                        if cmd[-2:] == ("restart", "target"):
                            return "native-start"
                        return original(*cmd, **kwargs)
                    with patch.object(gate, "docker", side_effect=without_service), \
                            patch.object(gate, "reinstall_database", return_value=nullcontext(pg)), \
                            patch.object(gate, "ledger"):
                        gate.transition_installation(args, pg, active, old, base, target, config, {}, {"ledger": []})
            rehearse()
            valid_post = post.read_text()
            post.write_text('#!/bin/sh\ntest "$SYNOPKG_PKG_STATUS" != INSTALL\n')
            with self.assertRaisesRegex(gate.Refused, "lifecycle-reinstall-postinst"):
                rehearse()
            post.write_text(valid_post)
            pre.write_text("#!/bin/sh\ntest -f /var/packages/db-core/target/bin/private\n")
            with self.assertRaisesRegex(gate.Refused, "lifecycle-preinst"):
                rehearse()

    def test_native_start_failure_is_not_retried_with_supervisor(self):
        with patch.object(os, "readlink", return_value="/usr/local/bin/python3"), \
                patch.object(probe, "lifecycle_command", side_effect=probe.Failure("failed")) as command, \
                patch.object(subprocess, "Popen") as process:
            with self.assertRaises(probe.Failure), probe.native_service(self.state):
                self.fail("unexpected start")
            self.assertEqual(command.call_args_list, [call(self.state, "start")])
            process.assert_not_called()

    @unittest.skipUnless(os.getenv("SSPKS_ACCEPTANCE_INTEGRATION") == "1", "requires isolated Docker")
    def test_restart_reads_persistent_data_from_a_new_process_and_rejects_loss(self):
        from sspks.acceptance.sspks_accept_sandbox import runner_image
        from tests.test_accept_runtime import APP

        image = runner_image(gate, "amd64", "synthetic")
        (self.state / "version").write_text("2-1")
        (self.state / "service.py").write_text(APP)
        (self.state / "controller.py").write_text("""
from pathlib import Path
import os, signal, subprocess, sys
pid = Path(os.environ["SYNOPKG_PKGVAR"]) / "pid"
action = sys.argv[1]
if action == "start":
    os.environ["PORT"] = "8100"
    child = subprocess.Popen([sys.executable, "-IB", "service.py"], start_new_session=True)
    pid.write_text(str(child.pid))
elif action == "status":
    if not pid.exists():
        raise SystemExit(1)
    os.kill(int(pid.read_text()), 0)
elif action == "stop":
    os.kill(int(pid.read_text()), signal.SIGTERM)
    pid.unlink()
else:
    raise SystemExit(2)
""")
        profile = fixture()
        profile["protection"]["response"] = {"status": "ok"}
        read = {"id": "content", "path": "records/${key}", "headers": {"Authorization": "Bearer local"},
                "expect": {"items.0.name": "synthetic", "count": 1, "version": "2-1"}}
        write = {"id": "create", "path": "records", "body": {"password": "local", "name": "synthetic"},
                 "status": [201], "capture": {"key": "id"}}
        profile["http"].update(preserve=["key"], groups={"seed": [write, read], "verify": [read, write]})
        config = json.dumps(dict(self.config, package="synthetic", profile=profile))
        mounts = []
        for source, path in ((self.state.resolve(), "target"), (gate.PROBE, "tools/native_probe.py"),
                             (gate.PROBE.with_name("sspks_upgrade_protocol.py"), "tools/sspks_upgrade_protocol.py"),
                             (gate.WORKER / "sspks_probe_http.py", "tools/sspks_probe_http.py")):
            mounts.extend(["--mount", f"type=bind,src={source},dst=/{path},readonly"])
        options = ["--network", "none", "--init", "--platform", "linux/amd64",
                   "--user", f"{os.getuid() or 1000}:{os.getgid() or 1000}", *mounts,
                   "--entrypoint", "python3", image, "-IB", "-c", "import time; time.sleep(120)"]
        backup = self.enterContext(tempfile.TemporaryFile())
        with gate.container(*options) as app:
            command = ["exec", "-i", app, "python3", "-IBS"]
            gate.docker(*command, "-c", """
import json, os, sys
from pathlib import Path
os.umask(0o077)
sys.path.insert(0, "/tools")
import native_probe as probe
c = json.load(sys.stdin)
probe.configure(c["profile"], c["package"])
(probe.STATE / "config").mkdir(parents=True)
(probe.STATE / "config/app.ini").write_text("enabled")
(probe.STATE / "upgraded").write_text("1-1")
with probe.native_service(Path("/target")):
    probe.exercise(True, c)
    probe.lifecycle_command(Path("/target"), "stop")
""", data=config)
            restart = [*command, "/tools/native_probe.py", "restart", "target"]
            self.assertEqual(gate.docker(*restart, data=config), "native-start")
            tool = ["python3", "-IBS", "/tools/native_probe.py"]
            digest = gate.transfer_snapshot(app, [*tool, "snapshot", "target"], backup)
            gate.docker(*command, "-c", "import os; os.unlink('/tmp/acceptance/catalog.db')")
            with self.assertRaisesRegex(gate.Refused, "http-content"):
                gate.docker(*restart, data=config)
        with gate.container(*options) as fresh:
            self.assertNotEqual(fresh, app)
            restored = gate.transfer_snapshot(fresh, [*tool, "restore", "target"], backup, restore=True)
            self.assertEqual(restored, digest)
            evidence = gate.docker("exec", "-i", fresh, *tool, "restart", "target", data=config)
            self.assertEqual(evidence, "native-start")


if __name__ == "__main__":
    unittest.main()
