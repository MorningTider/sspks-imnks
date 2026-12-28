"""Regression checks for the non-networked PostgreSQL upgrade exercise."""
import os
from pathlib import Path
import subprocess
import unittest
from unittest.mock import patch

from sspks.acceptance import sspks_probe_pg as pg
from sspks.acceptance.sspks_app_probe import EXTENSIONS

OPTIONS = EXTENSIONS["postgresql18"]["postgres"]


class PostgresTests(unittest.TestCase):
    state = Path("/tmp/state")

    def setUp(self):
        with patch.object(pg.Runtime, "command", return_value="postgres (PostgreSQL) 18.6"):
            self.runtime = pg.Runtime(Path("/target"), self.state, "fixture-admin", OPTIONS)

    def test_other_major_is_not_an_in_place_upgrade(self):
        with patch.object(pg.Runtime, "command", return_value="postgres (PostgreSQL) 19.1"):
            with self.assertRaisesRegex(ValueError, "pg-major-version"):
                pg.Runtime(Path("/target"), self.state, "fixture", OPTIONS)

    @patch.dict(os.environ, PGHOST="outside", PGDATA="other", PGSERVICE="other")
    def test_sql_uses_private_socket_and_only_fixture_credentials(self):
        result = subprocess.CompletedProcess([], 0, stdout="ok")
        with patch.object(pg.subprocess, "run", return_value=result) as run:
            self.assertEqual(self.runtime.sql("select 1;", "sample", "fixture-owner"), "ok")
        args = run.call_args.args[0]
        env = run.call_args.kwargs["env"]
        self.assertEqual(args[args.index("-h") + 1], str(self.state))
        self.assertEqual(args[args.index("-U") + 1], "sample_owner")
        self.assertNotIn("fixture-owner", args)
        self.assertEqual({k: v for k, v in env.items() if k.startswith("PG")}, {"PGPASSWORD": "fixture-owner"})

    def test_polluted_cluster_identity_is_rejected_before_writes(self):
        for identity in ("18.6|/other|", "18.5|/tmp/state/cluster|", "18.6|/tmp/state/cluster|*"):
            with self.subTest(identity=identity), patch.object(self.runtime, "command") as cmd, \
                    patch.object(self.runtime, "sql", return_value=identity):
                with self.assertRaisesRegex(ValueError, "pg-server-identity"):
                    with self.runtime.running():
                        self.fail("wrong server")
                self.assertEqual(cmd.call_args.args[-3:], ("-m", "fast", "stop"))

    def test_recovery_requires_exact_old_and_new_rows_and_owner(self):
        initial = "1|cafe\n2|旧记录"
        updated = initial + "\n3|升级后"
        owner = "sample_owner|f|f|items_idx"
        for after, expected in ((False, initial), (True, updated)):
            with patch.object(self.runtime, "sql", side_effect=[expected, owner]):
                self.runtime.verify("restored", "fixture", after)
            with patch.object(self.runtime, "sql", return_value=initial if after else updated):
                with self.assertRaisesRegex(ValueError, "pg-rows"):
                    self.runtime.verify("restored", "fixture", after)
            with patch.object(self.runtime, "sql", side_effect=[expected, "sample_owner|t|f|"]):
                with self.assertRaisesRegex(ValueError, "pg-role-index"):
                    self.runtime.verify("restored", "fixture", after)

    def test_command_failure_reports_only_stage(self):
        failure = subprocess.CompletedProcess([], 1, stdout="sensitive", stderr="sensitive")
        with patch.object(self.runtime, "sql"), patch.object(pg.subprocess, "run", return_value=failure):
            with self.assertRaisesRegex(ValueError, "^pg-restore$"):
                self.runtime.restore(self.state / "wrong.dump", "restored")
