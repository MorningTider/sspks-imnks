"""Offline gate tests. These fixtures never issue a passing acceptance report."""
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
from unittest.mock import patch

sys.path.insert(0, str(Path(__file__).resolve().parent))
import verify_schema_upgrade as gate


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
                                         runner_image="sha256:" + "b" * 64)

    def test_delivery_checks_actual_offline_result_without_database(self):
        from contextlib import nullcontext

        before, after = gate.migrations(self.previous), gate.migrations(self.target)
        result = {"packageCheckPassed": True, "databaseChecked": False, "schemaUpgradeEvidence": True,
                  "previousMigrationSha256": before["fingerprint"], "applicationMigrationSha256": after["fingerprint"],
                  "previousMigrations": 1, "targetMigrations": 2}
        (self.target / gate.REPORT).write_text("fixture")
        with patch.object(gate, "verify_image"), patch.object(gate, "container", return_value=nullcontext("app")), \
                patch.object(gate, "docker", return_value=json.dumps(result)) as command:
            gate.check_delivery(self.arguments)
            self.assertIn("--previous-root", command.call_args.args)
            self.assertNotIn("--execute", command.call_args.args)
            for field, value in (("previousMigrations", 2), ("databaseChecked", True),
                                 ("schemaUpgradeEvidence", False), ("packageCheckPassed", False)):
                command.return_value = json.dumps({**result, field: value})
                with self.subTest(field=field), self.assertRaises(gate.Refused):
                    gate.check_delivery(self.arguments)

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


if __name__ == "__main__":
    unittest.main()
