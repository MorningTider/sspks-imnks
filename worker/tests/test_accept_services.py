"""Policy, identity, isolation and cleanup tests for temporary dependency containers."""
from contextlib import nullcontext
import json
import os
from pathlib import Path
import tempfile
import time
import unittest
from unittest.mock import patch

from sspks.acceptance import sspks_accept_services as services
from sspks.acceptance import sspks_accept_runtime as runtime


RUNNER = "f" * 64
IMAGE = "sha256:" + "b" * 64
SAMPLE = [{"kind": "postgres", "version": "16"}, {"kind": "mysql", "version": "8.0"},
          {"kind": "redis", "version": "7"}, {"kind": "rabbitmq", "version": "4"}]


class Gate:
    class Refused(Exception):
        pass

    defer_term = nullcontext

    def __init__(self):
        self.calls = []
        self.created = []
        self.deleted = []
        self.files = []
        self.missing = False
        self.network = "none true"
        self.origin = None
        self.restoring = False
        self.bad_restore = False

    def docker(self, *args, data=None, timeout=None):
        self.calls.append(args)
        if args[0] == "inspect":
            return self.network
        if args[0] == "pull":
            self.missing = False
        elif args[0] == "image":
            if self.missing:
                raise self.Refused()
            kind = self.origin or args[-1].split("/")[-1].split(":")[0]
            return IMAGE + " linux/amd64 " + json.dumps([kind + "@" + IMAGE])
        elif args[0] == "create":
            env = Path(args[args.index("--env-file") + 1])
            self.files.append((env, env.stat().st_mode & 0o777))
            identifier = str(len(self.created) + 1) * 64
            self.created.append(identifier)
            return identifier
        elif args[0] == "rm":
            self.deleted.append(args[-1])
        elif args[0] == "exec":
            if "mkdir" in args:
                self.signal(args[-1]).mkdir(mode=0o700)
                return
            if "read -r marker" in args[-1]:
                return "ready" if self.signal(data.strip()).exists() else ""
            if "psql" in args or "sh" in args:
                if not data:
                    self.restoring = "pg_restore" in args[-1] or "mysql --binary-mode" in args[-1]
                    return
                if data.startswith("SELECT value_text FROM accept_"):
                    if self.restoring and self.bad_restore:
                        return "corrupt"
                    return data.split("accept_")[1].split(";")[0]
                if data.startswith("SELECT"):
                    return "PostgreSQL 16.4" if "psql" in args else "8.0.42"
                return data.split("VALUES ('")[1].split("'")[0]
            if "redis-cli" in args:
                return "OK\n" + data.split()[2] + "\n1" if data else "redis_version:7.4.2"
            if "python3" in str(args):
                return json.loads(data)[1] or "4.0.1"
            raise AssertionError(args[0])


class ServiceTests(unittest.TestCase):
    def setUp(self):
        self.gate = Gate()

    def test_empty_plan_creates_nothing(self):
        with services.dependencies(self.gate, RUNNER, []) as result:
            self.assertEqual(result, ({}, []))
        self.assertEqual([], self.gate.calls)

    def test_fresh_install_has_disposable_services_without_upgrade_checkpoints(self):
        with services.dependencies(self.gate, RUNNER, SAMPLE[:1], snapshots=False) as (env, records):
            self.assertIn("POSTGRES_URL", env)
            self.assertNotIn("SSPKS_CHECKPOINT", env)
            self.assertEqual(["services.postgres"], [row["id"] for row in records])
        self.assertEqual(self.gate.created, self.gate.deleted)

    def test_resolves_official_image_ids_and_disposes_in_reverse_order(self):
        with services.dependencies(self.gate, RUNNER, SAMPLE) as (env, records):
            self.assertEqual([row["id"] for row in records], ["services." + s["kind"] for s in SAMPLE])
            self.assertTrue(all(row["status"] == "PASSED" and IMAGE in row["detail"] for row in records))
            self.assertEqual(env["DATABASE_URL"], env["POSTGRES_URL"])
            for key in ("MYSQL_URL", "REDIS_URL", "POSTGRES_URL", "AMQP_URL"):
                self.assertIn("@127.0.0.1:", env[key])
            for key in ("PGPASSWORD", "MYSQL_PASSWORD", "REDIS_PASSWORD", "RABBITMQ_PASSWORD"):
                self.assertNotIn(env[key], str(self.gate.calls) + str(records))
            for call in self.gate.calls:
                if call[0] == "create":
                    self.assertIn(IMAGE, call)
                    self.assertIn("--read-only", call)
                    self.assertIn("--pull=never", call)
                    self.assertIn("--cap-drop=ALL", call)
                    self.assertNotIn("--publish", call)
                    self.assertEqual(call[call.index("--network") + 1], "container:" + RUNNER)
                    self.assertNotEqual(call[call.index("--user") + 1], "root")
            self.assertFalse(self.gate.deleted)
            for path, mode in self.gate.files:
                self.assertEqual(mode, 0o600)
                self.assertFalse(path.exists())
        self.assertEqual(self.gate.created[::-1], self.gate.deleted)

    def test_pull_on_cache_miss_uses_exact_official_name(self):
        self.gate.missing = True
        with services.dependencies(self.gate, RUNNER, SAMPLE[2:]):
            pass
        pulls = [call for call in self.gate.calls if call[0] == "pull"]
        self.assertEqual(pulls, [("pull", "docker.io/library/redis:7")])

    def test_rejects_untrusted_alias_and_malformed_requests(self):
        for entry in (dict(kind="custom", version="7"), dict(kind="redis", version="7;echo"),
                      dict(kind="redis", version="latest"), dict(kind="redis", version="7", args=[])):
            with self.subTest(item=entry), self.assertRaisesRegex(ValueError, "service-image"):
                with services.dependencies(self.gate, RUNNER, [entry]):
                    self.fail()
        self.assertEqual([], [item for item in self.gate.calls if item[0] != "inspect"])
        self.gate.origin = "mirror.invalid/library/postgres"
        with self.assertRaisesRegex(ValueError, "service-image"):
            with services.dependencies(self.gate, RUNNER, SAMPLE):
                self.fail()
        self.assertFalse(self.gate.created)

    def test_runner_must_be_already_networkless(self):
        self.gate.network = "bridge true"
        with self.assertRaisesRegex(ValueError, "service-start"):
            with services.dependencies(self.gate, RUNNER, SAMPLE):
                self.fail()
        self.assertFalse(self.gate.created)

    def test_wrong_version_and_corrupt_reads_block_and_clean_up(self):
        with patch.object(services, "probe", return_value="160.8"):
            with self.assertRaisesRegex(ValueError, "service-start"):
                with services.dependencies(self.gate, RUNNER, SAMPLE):
                    self.fail()
        with patch.object(services, "probe", side_effect=["16.3", "corrupt"]):
            with self.assertRaisesRegex(ValueError, "service-data"):
                with services.dependencies(self.gate, RUNNER, SAMPLE):
                    self.fail()
        self.assertEqual(self.gate.created, self.gate.deleted)

    def test_interrupted_application_releases_every_service(self):
        with self.assertRaises(InterruptedError):
            with services.dependencies(self.gate, RUNNER, SAMPLE):
                raise InterruptedError()
        self.assertEqual(self.gate.created[::-1], self.gate.deleted)

    def test_database_snapshots_reset_caches_and_use_private_signals(self):
        with tempfile.TemporaryDirectory() as folder:
            self.gate.signal = lambda name: Path(folder) / Path(name).name
            with services.dependencies(self.gate, RUNNER, SAMPLE) as (env, records):
                plan = dict(packageId="demo", version="1-1", serviceEnv=env, services=SAMPLE)
                service = runtime.Service(plan, Path(folder), runtime.Client(None))
                self.assertNotIn("SSPKS_CHECKPOINT", service.environment(runtime.PREVIOUS, "START"))
                with patch.object(runtime, "Path", self.gate.signal):
                    self.assertTrue(runtime.checkpoint(plan, "backup"))
                    self.assertTrue(runtime.checkpoint(plan, "restore"))
                self.assertNotIn(env["SSPKS_CHECKPOINT"], str(self.gate.calls) + str(records))
                self.assertEqual(len(list(Path(folder).iterdir())), 4)
        self.assertEqual([r["id"] for r in records[4:]], [
            "services.postgres.backup", "services.mysql.backup", "services.postgres.restore",
            "services.mysql.restore", "services.redis.reset", "services.rabbitmq.reset"])
        self.assertEqual(self.gate.created[2:], [cmd[-1] for cmd in self.gate.calls if cmd[0] == "restart"])

    def test_bad_restored_probe_blocks_completion_and_disposes_database(self):
        self.gate.bad_restore = True
        with tempfile.TemporaryDirectory() as folder:
            self.gate.signal = lambda name: Path(folder) / Path(name).name
            with self.assertRaisesRegex(ValueError, "service-data"):
                with services.dependencies(self.gate, RUNNER, SAMPLE[:1]) as (env, records):
                    plan = dict(serviceEnv=env, services=SAMPLE[:1])
                    with patch.object(runtime, "Path", self.gate.signal):
                        self.assertTrue(runtime.checkpoint(plan, "backup"))
                        with self.assertRaises(ValueError):
                            runtime.checkpoint(plan, "restore")
        self.assertEqual(self.gate.created, self.gate.deleted)
        self.assertNotIn("services.postgres.restore", [row["id"] for row in records])

    def test_database_requires_supervisor_acknowledgement(self):
        plan = dict(services=SAMPLE[:1], serviceEnv={})
        with self.assertRaises(ValueError):
            runtime.checkpoint(plan, "backup")
        plan["serviceEnv"]["SSPKS_CHECKPOINT"] = "a" * 48
        with tempfile.TemporaryDirectory() as folder:
            with patch.object(runtime, "Path", lambda name: Path(folder) / Path(name).name), \
                    patch.object(time, "monotonic", side_effect=[0, 250]), self.assertRaises(ValueError):
                runtime.checkpoint(plan, "restore")

    @unittest.skipUnless(os.getenv("SSPKS_ACCEPTANCE_INTEGRATION") == "1", "requires isolated Docker")
    def test_four_live_services_across_an_unregistered_spk_upgrade(self):
        from tests import test_acceptance

        fixture = test_acceptance.ArchiveTest()
        self.addCleanup(fixture.doCleanups)
        fixture.setUp()
        config = dict(fixture.plan, services=[dict(SAMPLE[0], version="18"), *SAMPLE[1:]])
        result = fixture.verify(config)
        self.assertEqual("CROSS", result["scope"])
        self.assertEqual("PASSED", result["status"], result["checks"])
        passed = {row["id"] for row in result["checks"] if row["status"] == "PASSED"}
        self.assertLessEqual({"services", "services.postgres.backup", "services.postgres.restore",
                              "services.mysql.backup", "services.mysql.restore", "services.redis.reset",
                              "services.rabbitmq.reset", "api.seed", "api.read", "api.second", "api.check",
                              "api.recover", "backup", "process", "restart", "upgrade", "sqlite"}, passed)
        self.assertNotIn("SSPKS_CHECKPOINT", json.dumps(result))
