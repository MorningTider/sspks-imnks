"""Offline gate tests. These fixtures never issue a passing acceptance report."""
from contextlib import nullcontext
import io
import json
import os
from pathlib import Path
import signal
import subprocess
import sys
import tarfile
import tempfile
from types import SimpleNamespace
import unittest
from unittest.mock import call, patch

sys.path.insert(0, str(Path(__file__).resolve().parent))
import verify_schema_upgrade as gate
import native_probe as probe


class SchemaUpgradeTest(unittest.TestCase):
    def setUp(self):
        temp = tempfile.TemporaryDirectory()
        self.addCleanup(temp.cleanup)
        self.root = Path(temp.name)
        self.previous = self.root / "previous"
        self.target = self.root / "target"
        self.stage(self.previous, 1)
        self.stage(self.target, 2)
        self.arguments = SimpleNamespace(stage=self.target, previous_root=[self.previous],
                                         output=self.root / "result.json", source_commit="2" * 40,
                                         package_version="3.13.0-10102", pg_image="sha256:" + "a" * 64,
                                         runner_image="sha256:" + "b" * 64, protection_scripts=None)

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
        meta["packageVersion"] = "3.13.0-10101"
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
            entries.append({"tag": tag, "idx": i, "when": 100 + i})
            inputs["app/migrations/" + tag + ".sql"] = f"SELECT {i};".encode()
        inputs["app/migrations/meta/_journal.json"] = json.dumps({"entries": entries}).encode()
        for name in ("native-service.py", "schema-upgrade-policy.py", "initialize-service.py", "initialize-database.cjs"):
            inputs[name] = b"# test"
        source = put("sources/bookorbit-source.tar", b"")
        with tarfile.open(source, "w", pax_headers={"comment": commit}) as archive:
            for name, content in inputs.items():
                put(name, content)
                archived = ("server/src/db/" + name[4:] if name.startswith("app/")
                            else "scripts/synology/native/" + name)
                entry = tarfile.TarInfo(archived)
                entry.size = len(content)
                archive.addfile(entry, io.BytesIO(content))
            for name in ("preupgrade", "postupgrade"):
                entry = tarfile.TarInfo("scripts/synology/native/spk/scripts/" + name)
                entry.size = len(b"#!/bin/sh\n")
                archive.addfile(entry, io.BytesIO(b"#!/bin/sh\n"))
        put("bin/node", b"test").chmod(0o755)
        for name in ("lib/libatomic.so.1", "app/dist/scripts/migrate.js", "app/dist/main.js"):
            put(name, b"test")
        put("provenance/source-build.json", json.dumps({"sourceCommit": commit, "platform": "linux/amd64",
            "sharpNativeCheck": True, "sourceArchiveSha256": gate.sha(source)}).encode())
        inventory = put(gate.INVENTORY, json.dumps({"files": gate.inventory(folder)}).encode())
        put(gate.META, json.dumps({
            "sourceCommit": commit, "packageVersion": "3.13.0-1010" + str(count),
            "applicationMigrationSha256": gate.migrations(folder)["fingerprint"],
            "schemaUpgradePolicySha256": gate.sha(folder / "schema-upgrade-policy.py"),
            "controllerSha256": gate.sha(folder / "native-service.py"),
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
        new["entries"][0]["when"] += 1
        with self.assertRaisesRegex(gate.Refused, "history"):
            gate.check_pair(old, new)

    def test_missing_journal_entry_disallowed(self):
        (self.target / "app/migrations/extra.sql").write_text("SELECT 42;")
        with self.assertRaisesRegex(gate.Refused, "unjournaled"):
            gate.migrations(self.target)

    def test_inventory_covers_permissions_and_rejects_escaping_links(self):
        (self.target / "app/dist/main.js").chmod(0o755)
        with self.assertRaisesRegex(gate.Refused, "inventory"):
            gate.package(self.target, True)
        (self.target / "escape").symlink_to(self.previous)
        with self.assertRaisesRegex(gate.Refused, "link"):
            gate.inventory(self.target)

    def test_changed_source_refused_before_execution(self):
        (self.target / "sources/bookorbit-source.tar").write_bytes(b"changed")
        with patch.object(gate, "docker") as docker, self.assertRaisesRegex(gate.Refused, "provenance"):
            gate.verify(self.arguments)
        docker.assert_not_called()
        self.assertFalse(self.arguments.output.exists())

    def test_wrong_requested_release_or_source_refused(self):
        for name, value in (("package_version", "3.13.0-10109"), ("source_commit", "c" * 40)):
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
        meta["packageVersion"] = "3.13.0-10100"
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


class NativeLifecycleTest(unittest.TestCase):
    def setUp(self):
        probe.configure(gate.PROFILE, gate.PACKAGE)
        temp = tempfile.TemporaryDirectory()
        self.addCleanup(temp.cleanup)
        self.state = Path(temp.name)
        state = patch.object(probe, "STATE", self.state)
        state.start()
        self.addCleanup(state.stop)
        self.config = {"previousDigest": "a" * 64, "targetDigest": "b" * 64,
                       "sourceCommit": "c" * 40, "previousCount": 1, "targetCount": 2,
                       "jwt": "fixture", "bootstrap": "fixture", "db": "fixture", "key": "fixture"}

    @staticmethod
    def write(path, data):
        path.write_bytes(data)
        path.chmod(0o600)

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
        new = [(201, b'{"bookId":2}'), info, (200, updated), (206, updated[:12])]
        seed = [(200, b'{"needsSetup":true}'), (201, b""), login,
                (201, b'{"id":3}'), (201, b'{"bookId":1}'), *original]
        with patch.object(probe.loopback.Client, "send", side_effect=seed):
            probe.exercise(True, config)
        with patch.object(probe.loopback.Client, "send", side_effect=[login, *original, *new]):
            probe.exercise(False, config)
        for index, response, error in [(2, (200, updated), "content"), (3, (206, initial[:11]), "range"),
                                       (4, (201, b'{"bookId":1}'), "new-import")]:
            sequence = [login, *original, *new]
            sequence[index] = response
            with self.subTest(error=error), patch.object(probe.loopback.Client, "send", side_effect=sequence), \
                    self.assertRaisesRegex(probe.Failure, error):
                probe.exercise(False, config)

    def test_native_start_failure_is_not_retried_with_supervisor(self):
        with patch.object(os, "readlink", return_value="/usr/local/bin/python3"), \
                patch.object(probe, "lifecycle_command", side_effect=probe.Failure("failed")) as command, \
                patch.object(subprocess, "Popen") as process:
            with self.assertRaises(probe.Failure), probe.native_service(self.state):
                self.fail("unexpected start")
            self.assertEqual(command.call_args_list, [call(self.state, "start")])
            process.assert_not_called()


if __name__ == "__main__":
    unittest.main()
