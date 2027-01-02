"""Use actual SPK files and a read-only catalog, with no package-specific registration."""
from contextlib import closing
import hashlib
import json
import os
from pathlib import Path
import sqlite3
import subprocess
import sys
import tarfile
import tempfile
import unittest
from unittest.mock import Mock, patch

from sspks.acceptance import runner as runner
from sspks.acceptance import sspks_accept_discovery as discovery
from sspks.acceptance import sspks_accept_plan as policy
from tests import legacy_declarations
from tests import test_accept_openapi as automatic
from tests import test_accept_runtime as fixture

integration = unittest.skipUnless(os.getenv("SSPKS_ACCEPTANCE_INTEGRATION") == "1", "requires isolated Docker")
CLI = Path(__file__).resolve().parents[1] / "sspks_acceptance.py"


class ArchiveTest(unittest.TestCase):
    def setUp(self):
        app = fixture.RuntimeTest("test_service_migrates_samples_and_restores_old_database")
        self.addCleanup(app.doCleanups)
        with patch.object(fixture, "new_port", return_value=18901):
            app.setUp()
        self.work = app.work
        self.plan = {key: value for key, value in app.plan.items()
                     if key not in ("packageId", "version", "previousVersion")}
        self.plan.update(startupSeconds=10, retries=0, mode="REQUIRED", requireBaseline=True)
        for root, scripts in ((app.previous, app.old_scripts), (app.target, app.scripts)):
            fixture.executable(root / "service", "#!/usr/local/bin/python3 -B\n" + fixture.APP)
            fixture.executable(scripts / "start-stop-status", """#!/bin/sh
set -eu
pidfile="$SYNOPKG_PKGVAR/pid"
case "$1" in
  start) "$SYNOPKG_PKGDEST/service" >/dev/null 2>&1 & echo "$!" >"$pidfile" ;;
  stop) kill "$(cat "$pidfile")"; rm "$pidfile" ;;
  status) kill -0 "$(cat "$pidfile")" ;;
esac
""")
            (root / "openapi.json").write_text('{"paths":{"/health":{"get":{"responses":{"200":{}}}}}}')
        old, old_hash = self.spk("old", app.previous, app.old_scripts)
        self.artifact, self.digest = self.spk("new", app.target, app.scripts)
        self.db = self.work / "test.db"
        with closing(sqlite3.connect(self.db)) as db:
            db.execute("CREATE TABLE spk_artifacts(id,version,sha256,size_bytes,arch,package_id,state)")
            db.execute("INSERT INTO spk_artifacts VALUES ('old','1-1',?,?,'x86_64','unknown-example','PUBLISHED')",
                       (old_hash, old.stat().st_size))
            db.commit()
        self.env = dict(os.environ, SPK_UPGRADE_DATABASE=str(self.db), SPK_UPGRADE_ARTIFACTS=str(self.work),
                        SPK_UPGRADE_DATA_ROOT=str(self.work))
        self.app = app

    def spk(self, name, root, scripts, package="unknown-example"):
        version = (root / "version").read_text()
        info = self.work / "INFO"
        info.write_text(f'package="{package}"\nversion="{version}"\narch="x86_64"\nadminport="18901"\n')
        payload = self.work / "package.tgz"
        with tarfile.open(payload, "w:gz") as tar:
            for item in sorted(root.iterdir()):
                tar.add(item, arcname=item.name)
        artifact = self.work / (name + ".spk")
        with tarfile.open(artifact, "w") as tar:
            for item in (info, payload, scripts):
                tar.add(item, arcname="scripts" if item == scripts else item.name)
        return artifact, hashlib.sha256(artifact.read_bytes()).hexdigest()

    def repack_pair(self, package="unknown-example"):
        old, digest = self.spk("old", self.app.previous, self.app.old_scripts, package)
        self.artifact, self.digest = self.spk("new", self.app.target, self.app.scripts, package)
        with closing(sqlite3.connect(self.db)) as db:
            db.execute("UPDATE spk_artifacts SET package_id=?, sha256=?, size_bytes=? WHERE id='old'",
                       (package, digest, old.stat().st_size))
            db.commit()

    def verify(self, config, *args, code=0):
        output, spec = self.work / "report", self.work / "policy"
        spec.write_bytes(policy.encoded(config))
        result = subprocess.run([sys.executable, "-B", CLI, "--policy", spec, "--artifact", self.artifact,
                                 "--sha256", self.digest, "--output", output, *args], env=self.env,
                                capture_output=True, text=True, timeout=250)
        report = json.loads(output.read_bytes()) if output.exists() else {}
        self.assertEqual(code, result.returncode, [result.stderr, report.get("checks"), report.get("diagnostics")])
        return report

    def test_preview_discovers_plan_without_running(self):
        result = self.verify({}, "--preview")
        self.assertEqual(("PREVIEW", "CROSS", "1-1"), tuple(result[k] for k in ("status", "scope", "previousVersion")))
        self.assertEqual(18901, result["plan"]["port"])
        self.assertEqual("/health", result["plan"]["checks"][0]["path"])
        self.assertNotIn("PASSED", [item["status"] for item in result["checks"][1:]])
        self.assertTrue({"install", "uninstall"}.isdisjoint(result["capabilities"]))

    def test_candidate_checks_are_opt_in_and_preview_never_runs_hooks(self):
        result = self.verify({"required": ["uninstall"]}, "--preview")
        states = {item["id"]: item["status"] for item in result["checks"]}
        self.assertEqual("SKIPPED", states["install"])
        self.assertEqual("SKIPPED", states["uninstall"])

    def test_static_archive_cannot_satisfy_a_candidate_install(self):
        (self.app.scripts / "start-stop-status").unlink()
        self.artifact, self.digest = self.spk("static", self.app.target, self.app.scripts)
        result = self.verify({"required": ["install", "uninstall"]}, code=2)
        states = {item["id"]: item["status"] for item in result["checks"]}
        self.assertEqual("FAILED", result["status"])
        self.assertEqual("UNCOVERED", states["install"])
        self.assertEqual("UNCOVERED", states["uninstall"])

    def test_preview_reads_native_directory_from_guarded_original_service(self):
        wrapped = self.app.scripts / "sspks-original-start-stop-status"
        fixture.executable(wrapped, """#!/bin/sh
export SPK_DATA_DIR="$SYNOPKG_PKGVAR"/'app/data'
echo "$SPK_DATA_DIR/catalog.db"
""")
        self.artifact, self.digest = self.spk("wrapped", self.app.target, self.app.scripts)
        result = self.verify({}, "--preview")
        self.assertEqual(["app/data"], result["plan"]["dataPaths"])
        self.assertEqual(["app/data/catalog.db"], result["plan"]["sqlitePaths"])
        self.assertIn({"kind": "data", "source": "scripts/sspks-original-start-stop-status:SPK_DATA_DIR", "value": "app/data"},
                      result["evidence"])

    def test_wrong_digest_cannot_run(self):
        self.digest = "0" * 64
        self.assertFalse(self.verify({}, "--preview", code=2))

    def test_explicit_runtime_is_never_optional(self):
        (self.app.scripts / "start-stop-status").unlink()
        self.artifact, self.digest = self.spk("static", self.app.target, self.app.scripts)
        self.assertEqual("FAILED", self.verify({"mode": "REQUIRED"}, code=2)["status"])

    def test_registered_delivery_contract_replays_without_old_package_and_catches_backup_failure(self):
        legacy_declarations.install(self)
        with closing(sqlite3.connect(self.db)) as db:
            db.execute("DELETE FROM spk_artifacts")
            db.commit()
        _, script = runner.store.runtime()
        gate = runner.store.load_verifier(script)
        with patch.dict(os.environ, self.env), patch.object(runner.store, "runtime", return_value=(
                {"unknown-example": {"verifier": "drizzle-postgres"}}, script)), patch.object(runner.store, "load_verifier", return_value=gate), \
                patch.object(runner, "delivery_evidence", return_value=False), \
                patch.object(runner.store, "exercise_delivery") as exercise:
            exercise.return_value = True
            for fail in (True, False):
                with tempfile.TemporaryDirectory() as directory:
                    exercise.side_effect = gate.Refused(
                        "isolated application probe failed: protection-capture") if fail else None
                    result = runner.inspect(self.artifact, self.digest, {}, Path(directory))
                    self.assertEqual("REPLAY", result["scope"])
                    self.assertEqual("FAILED" if fail else "UNCOVERED", result["status"])
                    self.assertEqual(exercise.call_args.args[1], exercise.call_args.args[2])
                    if fail:
                        self.assertIn("protection-capture", result["diagnostics"][-1])
                    else:
                        self.assertIn("restart", {c["id"] for c in result["checks"] if c["status"] == "PASSED"})
                        self.assertIn("backup", {c["id"] for c in result["checks"] if c["status"] == "PASSED"})
            for reason, detail in (("lifecycle-preinst", "preinst"), ("lifecycle-reinstall-postinst", "reinstall-postinst"),
                                   ("reinstall-receipt", "缺少迁移回执")):
                with self.subTest(reason=reason), tempfile.TemporaryDirectory() as directory:
                    exercise.side_effect = gate.Refused("isolated application probe failed: " + reason)
                    result = runner.inspect(self.artifact, self.digest, {}, Path(directory))
                    self.assertEqual("FAILED", result["status"])
                    self.assertEqual("FAILED", {c["id"]: c["status"] for c in result["checks"]}["upgrade"])
                    self.assertIn(detail, result["diagnostics"][-1])
            for problem in (None, gate.BackupRefused("no restore")):
                with tempfile.TemporaryDirectory() as directory:
                    exercise.side_effect = problem
                    exercise.return_value = None
                    result = runner.inspect(self.artifact, self.digest, {}, Path(directory))
                    self.assertEqual("FAILED", result["status"])
                    self.assertEqual("FAILED", {c["id"]: c["status"] for c in result["checks"]}["backup"])
            with tempfile.TemporaryDirectory() as directory:
                exercise.side_effect = gate.RestartRefused("missing application start evidence")
                result = runner.inspect(self.artifact, self.digest, {}, Path(directory))
                self.assertEqual("FAILED", result["status"])
                self.assertEqual("FAILED", {c["id"]: c["status"] for c in result["checks"]}["restart"])

    def test_final_delivery_includes_latest_and_nearest_older_schema(self):
        gate = Mock(REPORT="history.json", META="info.json")
        target, previous = self.work / "candidate", self.work / "latest"
        (previous / "payload").mkdir(parents=True)
        (previous / "payload/info.json").write_text("{}")
        (target / "payload").mkdir(parents=True)
        (target / "payload/history.json").write_text(json.dumps({
            "previousMigrationCounts": {"A": 3, "B": 5, "C": 6}}))
        baseline = runner.store.Baseline(self.work / "last.spk", "4-5", "a" * 64, 1, "x86_64")
        older = baseline._replace(version="4-4")
        def check(history, old_count):
            gate.migrations.side_effect = [
                {"ledger": range(6)}, {"ledger": range(6)},
                {"ledger": range(old_count), "fingerprint": "B"}]
            with patch.object(runner.store, "data_root", return_value=self.work), \
                    patch.object(runner.store, "baselines", return_value=history), \
                    patch.object(runner.store, "extract"), \
                    patch.object(runner.store, "exercise_delivery", return_value=True) as exercise:
                summary = runner.exercise_history(gate, target, previous, baseline, "4-7", "x86_64",
                                                  "library-demo", self.work, True)
                self.assertEqual([item.args[4] for item in exercise.call_args_list], ["4-5", "4-4"])
                self.assertIn("5 → 6", summary)

        check([older], 5)
        with self.assertRaisesRegex(runner.store.MissingMigrationBaseline, "5 → 6"):
            check([], 5)
        with self.assertRaisesRegex(runner.store.MissingMigrationBaseline, "5 → 6"):
            check([older], 3)

    def test_same_schema_release_cannot_lose_recorded_migration_after_retention_cleanup(self):
        gate = Mock(REPORT="proof.json", META="release.json")
        target, previous = self.work / "new", self.work / "released"
        payload = previous / "payload"
        payload.mkdir(parents=True)
        proof = json.dumps({"previousMigrationCounts": {"a": 2, "b": 4, "c": 5}}).encode()
        (payload / gate.REPORT).write_bytes(proof)
        (payload / gate.META).write_text(json.dumps({
            "schemaUpgradeAcceptanceSha256": hashlib.sha256(proof).hexdigest()}))
        gate.migrations.return_value = {"ledger": range(5), "fingerprint": "c"}
        baseline = runner.store.Baseline(self.work / "previous.spk", "2-9", "d" * 64, 1, "amd64")
        with patch.object(runner.store, "exercise_delivery") as run:
            with self.assertRaisesRegex(runner.store.MissingMigrationBaseline, "4 → 5"):
                runner.exercise_history(gate, target, previous, baseline, "2-10", "amd64",
                                        "archive-reader", self.work, False)
            run.assert_not_called()
        with self.assertRaises(runner.store.MissingMigrationBaseline):
            runner.store.check_prior_baseline(gate, payload, 5, {"other": 4})
        runner.store.check_prior_baseline(gate, payload, 5, {"b": 4})
        (payload / gate.REPORT).write_bytes(b"{}")
        with self.assertRaisesRegex(ValueError, "摘要"):
            runner.store.check_prior_baseline(gate, payload, 5, {"b": 4})

    def test_delivered_install_script_must_match_source_even_when_wrapped(self):
        scripts, hooks = self.work / "scripts-in-package", self.work / "source-hooks"
        scripts.mkdir()
        hooks.mkdir()
        gate = Mock(PACKAGE="fixture")
        gate.sha.side_effect = lambda path: hashlib.sha256(path.read_bytes()).hexdigest()
        for name in ("preinst", "postinst"):
            body = "#!/bin/sh\nexit 0\n"
            fixture.executable(hooks / name, body)
            with self.assertRaisesRegex(ValueError, name):
                runner.store.check_install_scripts(scripts, hooks, gate, version="2-1")
            fixture.executable(scripts / name, body)
            runner.store.check_install_scripts(scripts, hooks, gate, version="2-1")
            original = scripts / ("sspks-original-" + name)
            (scripts / name).rename(original)
            fixture.executable(scripts / "sspks-upgrade", body)
            wrapper = runner.store.install_script("fixture", "2-1", True, name, True)
            fixture.executable(scripts / name, wrapper)
            runner.store.check_install_scripts(scripts, hooks, gate, version="2-1")
            (scripts / name).write_text(wrapper.replace("set -e", "exit 0"))
            with self.assertRaisesRegex(ValueError, name):
                runner.store.check_install_scripts(scripts, hooks, gate, version="2-1")
            (scripts / name).write_text(wrapper)
            original.write_text("changed")
            with self.assertRaisesRegex(ValueError, name):
                runner.store.check_install_scripts(scripts, hooks, gate, version="2-1")
            original.write_text(body)

    def test_contract_must_match_real_scripts_and_prior_migration(self):
        legacy_declarations.install(self)
        tool = Mock()
        tool.PROFILE = runner.store.MIGRATIONS["drizzle-postgres"]
        tool.package.return_value = {"meta": {"packageVersion": "2-1"}, "fingerprint": "current"}
        tool.sha.side_effect = lambda path: hashlib.sha256(path.read_bytes()).hexdigest()
        tool.stage_hooks.side_effect = lambda root, hooks: [
            (hooks / name).write_bytes((self.app.scripts / name).read_bytes()) for name in ("preupgrade", "postupgrade")]
        target = self.work / "release"
        target.mkdir()
        (target / "scripts").mkdir()
        for hook in ("preupgrade", "postupgrade"):
            (target / "scripts" / hook).write_bytes((self.app.scripts / hook).read_bytes())
        with tempfile.TemporaryDirectory() as directory:
            runner.store.exercise_delivery(tool, target, target, "2-1", None, Path(directory), False)
        tool.run_pair.assert_called_once()
        self.assertIs(tool.run_pair.call_args.kwargs["restart"], True)
        self.assertIs(tool.run_pair.call_args.kwargs["restore"], True)
        (target / "scripts/preupgrade").write_text("changed")
        with tempfile.TemporaryDirectory() as directory, self.assertRaisesRegex(ValueError, "脚本"):
            runner.store.exercise_delivery(tool, target, target, "2-1", None, Path(directory), False)
        tool.package.side_effect = [tool.package.return_value,
                                    {"meta": {"packageVersion": "1-1"}, "fingerprint": "previous"}]
        with tempfile.TemporaryDirectory() as directory, self.assertRaisesRegex(ValueError, "迁移证据"):
            runner.store.exercise_delivery(tool, target, self.work, "2-1", "1-1", Path(directory), False)
        tool.run_pair.assert_called_once()

    def test_untrusted_sources_do_not_supply_additional_programs(self):
        (self.app.target / "acceptance-extensions.json").write_text('{"unknown-example":{"module":"test"}}')
        (self.app.target / "config.yml").write_text("port: 1234")
        self.artifact, self.digest = self.spk("injected", self.app.target, self.app.scripts)
        report = self.verify({}, "--preview")
        self.assertNotIn("extension", report["capabilities"])
        self.assertEqual(18901, report["plan"]["port"])

    def test_missing_mandatory_baseline(self):
        with closing(sqlite3.connect(self.db)) as db:
            db.execute("UPDATE spk_artifacts SET state='WITHDRAWN'")
            db.commit()
        result = self.verify(self.plan, code=2)
        self.assertEqual("FAILED", result["status"])
        self.assertEqual("baseline", result["checks"][-1]["id"])

    def test_corrupt_baseline_cannot_fall_back_to_replay(self):
        (self.work / "old.spk").write_bytes(b"bad")
        self.assertEqual("baseline", self.verify({}, code=2)["checks"][-1]["id"])

    def test_static_only_does_not_claim_functional_coverage(self):
        (self.app.scripts / "start-stop-status").unlink()
        self.artifact, self.digest = self.spk("static", self.app.target, self.app.scripts)
        self.assertEqual("UNCOVERED", self.verify({})["status"])

    @integration
    def test_verified_spk_across_versions(self):
        result = self.verify(self.plan)
        self.assertEqual("CROSS", result["scope"])
        self.assertEqual("PASSED", result["status"], result["checks"])
        self.assertIn("api.recover", {item["id"] for item in result["checks"]})
        self.assertIn("business", {item["id"] for item in result["checks"] if item["status"] == "PASSED"})

    @integration
    def test_incomplete_install_hooks_block_upgrade_and_disclose_missing_coverage(self):
        result = self.verify(dict(self.plan, required=["uninstall"]), code=2)
        states = {item["id"]: item["status"] for item in result["checks"]}
        self.assertEqual("FAILED", result["status"])
        self.assertEqual("UNCOVERED", states["install"])
        self.assertEqual("SKIPPED", states["uninstall"])
        self.assertEqual("FAILED", states["coverage"])
        self.assertNotIn("PASSED", [states.get("upgrade"), states.get("restart")])

    def prepare_candidate(self):
        app = self.app
        app.configure_candidate()
        fixture.executable(app.target / "service", "#!/usr/local/bin/python3 -B\n" +
                           fixture.APP.replace('if version == "2-1":',
                                               'if version == "2-1" and not (data / "started").exists():'))
        with (app.scripts / "postuninst").open("a") as script:
            script.write("touch /tmp/uninstalled\n")
        with (app.scripts / "preupgrade").open("a") as script:
            script.write("test ! -e /tmp/uninstalled\n")

    @integration
    def test_candidate_hooks_run_in_their_own_container_before_upgrade(self):
        self.prepare_candidate()
        app = self.app
        self.artifact, self.digest = self.spk("lifecycle", app.target, app.scripts)
        result = self.verify(dict(self.plan, required=["uninstall", "files", "business"]))
        self.assertEqual("CROSS", result["scope"])
        self.assertEqual("PASSED", result["status"], result["checks"])
        passed = {item["id"] for item in result["checks"] if item["status"] == "PASSED"}
        self.assertTrue({"install", "uninstall", "process", "files", "business", "upgrade", "restart"} <= passed)

    def verify_controlled_service(self, *, code=0):
        self.repack_pair("standalone-service")
        self.plan.pop("entrypoint")
        self.plan.update(port=19027, dataPaths=["state/inbox", "config/app.ini"],
                         required=["install", "uninstall", "upgrade", "restart", "files", "sqlite", "backup", "business"])
        self.plan["checks"].append(dict(self.plan["checks"][1], id="reread", phase="RESTART"))
        return self.verify(self.plan, code=code)

    @integration
    def test_control_script_preserves_old_and_new_rows_and_recovers_original(self):
        self.prepare_candidate()
        result = self.verify_controlled_service()
        self.assertEqual(("standalone-service", "CROSS", "1-1", "2-1", "PASSED"),
                         tuple(result[k] for k in ("packageId", "scope", "previousVersion", "version", "status")))
        passed = {row["id"] for row in result["checks"] if row["status"] == "PASSED"}
        self.assertTrue(set(self.plan["required"]) <= passed)
        self.assertTrue({"process", "tcp", "http", "api.seed", "api.read", "api.second", "api.check",
                         "api.reread", "api.recover"} <= passed)

    @integration
    def test_candidate_redirect_is_not_ready_and_blocks_uninstall(self):
        self.prepare_candidate()
        self.plan.update(healthPath="/readiness", startupSeconds=5)
        result = self.verify_controlled_service(code=2)
        rows = {row["id"]: row for row in result["checks"]}
        self.assertEqual("FAILED", result["status"])
        self.assertEqual("FAILED", rows["install"]["status"])
        self.assertIn("首次启动", rows["install"]["detail"])
        self.assertNotIn("not-for-report", json.dumps(result))
        self.assertEqual("SKIPPED", rows["uninstall"]["status"])
        self.assertNotIn("upgrade", rows)

    @integration
    def test_failed_first_stop_blocks_uninstall_and_upgrade(self):
        self.prepare_candidate()
        script = self.app.scripts / "start-stop-status"
        script.write_text(script.read_text().replace("set -eu\n", 'set -eu\ntest "$1" != stop\n'))
        result = self.verify_controlled_service(code=2)
        rows = {row["id"]: row for row in result["checks"]}
        self.assertEqual("FAILED", result["status"])
        self.assertEqual("FAILED", rows["install"]["status"])
        self.assertIn("首次停止", rows["install"]["detail"])
        self.assertEqual("SKIPPED", rows["uninstall"]["status"])
        self.assertNotIn("upgrade", rows)

    @integration
    def test_lost_data_directory_blocks_upgrade_despite_working_api(self):
        self.prepare_candidate()
        with (self.app.scripts / "postupgrade").open("a") as script:
            script.write('mv "$SYNOPKG_PKGVAR/state/inbox" "$SYNOPKG_PKGVAR/state/misplaced"\n')
            script.write('mkdir "$SYNOPKG_PKGVAR/state/inbox"\n')
        result = self.verify_controlled_service(code=2)
        states = {row["id"]: row["status"] for row in result["checks"]}
        self.assertEqual("FAILED", result["status"])
        for key in ("install", "uninstall", "api.seed", "api.read", "api.second"):
            self.assertEqual("PASSED", states[key], key)
        self.assertEqual("FAILED", states["files"])
        for key in ("upgrade", "restart", "api.reread", "api.recover", "backup"):
            self.assertEqual("SKIPPED", states[key], key)

    @integration
    def test_uninstall_protection_blocks_upgrade_without_retry(self):
        self.prepare_candidate()
        self.plan["retries"] = 1
        with (self.app.scripts / "preuninst").open("a") as script:
            script.write("echo private-content >&2\nexit 1\n")
        result = self.verify_controlled_service(code=2)
        rows = {row["id"]: row for row in result["checks"]}
        self.assertEqual("FAILED", result["status"])
        self.assertEqual("PASSED", rows["install"]["status"])
        self.assertEqual("FAILED", rows["uninstall"]["status"])
        self.assertIn("卸载前脚本", rows["uninstall"]["detail"])
        self.assertNotIn("private-content", json.dumps(result))
        self.assertNotIn("重新创建隔离环境", "".join(result["diagnostics"]))
        self.assertNotIn("upgrade", rows)

    @integration
    def test_uninstall_leaving_background_process_blocks_upgrade(self):
        self.prepare_candidate()
        with (self.app.scripts / "postuninst").open("a") as script:
            script.write("sleep 60 &\n")
        result = self.verify_controlled_service(code=2)
        rows = {row["id"]: row for row in result["checks"]}
        self.assertEqual("FAILED", result["status"])
        self.assertEqual("PASSED", rows["install"]["status"])
        self.assertEqual("FAILED", rows["uninstall"]["status"])
        self.assertIn("卸载后脚本", rows["uninstall"]["detail"])
        self.assertNotIn("upgrade", rows)

    @integration
    def test_zero_config_runs_discovered_service_and_health(self):
        result = self.verify({})
        states = {item["id"]: item["status"] for item in result["checks"]}
        self.assertEqual("UNCOVERED", result["status"])
        self.assertEqual("UNCOVERED", states["business"])
        for key in ("process", "tcp", "http", "api", "upgrade", "restart", "backup"):
            self.assertEqual("PASSED", states[key], key)

    @integration
    def test_broken_business_assertion_blocks_release(self):
        self.plan["checks"][1]["expect"]["version"] = "wrong"
        result = self.verify(self.plan, code=2)
        self.assertEqual("FAILED", result["status"])
        self.assertIn("api.read", {r["id"] for r in result["checks"] if r["status"] == "FAILED"})

    def resource_pair(self, broken=False):
        """Two unregistered SPKs. The artifact provides only an API specification, not a test plan."""
        app = self.app
        for root in (app.previous, app.target):
            service = automatic.NOTE_APP
            if broken and root == app.target:
                service = service.replace('"title":title', '"title":"wrong-value"')
            fixture.executable(root / "service", "#!/usr/local/bin/python3 -B\n" + service)
            (root / "openapi.json").write_text(json.dumps(automatic.resource_document()))
        self.repack_pair()

    @integration
    def test_unregistered_service_writes_and_recovers_without_a_saved_plan(self):
        self.resource_pair()
        result = self.verify({})
        self.assertEqual("CROSS", result["scope"])
        states = {r["id"]: r["status"] for r in result["checks"]}
        for key in ("business", "api", "api.resource1_create", "api.resource1_verify",
                    "api.resource1_restart", "api.resource1_restore", "backup"):
            self.assertEqual("PASSED", states[key], key)

    @integration
    def test_unregistered_service_wrong_sample_after_upgrade_is_rejected(self):
        self.resource_pair(broken=True)
        result = self.verify({}, code=2)
        states = {r["id"]: r["status"] for r in result["checks"]}
        self.assertEqual("FAILED", result["status"])
        self.assertEqual("PASSED", states["api.resource1_create"])
        self.assertEqual("FAILED", states["api.resource1_verify"])
        self.assertEqual("FAILED", states["business"])
        self.assertNotIn("wrong-value", json.dumps(result))


class PolicyTest(unittest.TestCase):
    def test_sqlite_uses_the_delivered_root_across_manifests_and_cached_source(self):
        script = b"""export SPK_DATA_DIR="$SYNOPKG_PKGVAR"/'app/data'"""
        scripts = discovery.collect([("sspks-original-start-stop-status", script)], "scripts")
        payload = discovery.collect([("config.json", b'$SPK_DATA_DIR/notes.db $SYNOPKG_PKGVAR/state.db')], "payload")
        source = discovery.collect([("config.yaml", b'database: ${SPK_DATA_DIR}/audit.sqlite')], "git")
        rows = payload + source + scripts
        self.assertEqual(["app/data/audit.sqlite", "app/data/notes.db", "state.db"],
                         discovery.propose({}, rows)["sqlitePaths"])
        self.assertEqual(["audit.sqlite", "notes.db", "state.db"],
                         discovery.propose({"entrypoint": ["app"]}, rows)["sqlitePaths"])
        self.assertEqual(["manual.db"], discovery.propose({"sqlitePaths": ["manual.db"]}, rows)["sqlitePaths"])
        second = discovery.collect([("start-stop-status", script.replace(b"app/data", b"other"))], "scripts")
        self.assertEqual(["state.db"], discovery.propose({}, rows + second)["sqlitePaths"])

    def test_native_data_export_accepts_only_complete_generated_literal(self):
        def paths(line):
            rows = discovery.collect([("start-stop-status", line.encode())], "scripts")
            return discovery.propose({}, rows).get("dataPaths")
        good = """export SPK_DATA_DIR="$SYNOPKG_PKGVAR"/'data'"""
        self.assertEqual(["data"], paths("#!/bin/sh\n" + good + "\r\n"))
        self.assertEqual(["app/storage-v2"], paths(good.replace("'data'", "'app/storage-v2'")))
        for line in ("# " + good, good + " && run", good + "/extra", good + "suffix",
                     good + "\n" + good.replace("data", "other")):
            self.assertIsNone(paths(line))
        for value in ("../data", "/app", "app/..", "app//data", "$(pwd)", "data/../etc", ".private", "x" * 241):
            self.assertIsNone(paths(good.replace("'data'", "'" + value + "'")), value)

    def test_health_only_cannot_fulfill_required_business_proof(self):
        report = {"plan": {"checks": [{"id": "health", "phase": "VERIFY", "path": "/health"}]},
                  "checks": [{"id": "api", "status": "PASSED"}], "diagnostics": [], "status": "UNCOVERED"}
        runner.record_business(report, [])
        runner.classify(report, {"required": ["business"]}, False)
        self.assertEqual("FAILED", report["status"])

    def test_bounded_and_local(self):
        first = dict(id="read", path="/read", phase="VERIFY")
        for invalid in ({"port": True}, {"startupSeconds": 125}, {"retries": 3}, {"script": "ls"},
                        {"required": ["install", "install"]}, {"candidateOnly": True},
                        {"entrypoint": ["../old"]}, {"sqlitePaths": ["/etc/database"]},
                        {"services": [dict(kind="mysql", version="latest")]}, {"required": ["any"]},
                        {"checks": [first, first]}, {"checks": [dict(first, path="//external")]},
                        {"checks": [dict(first, path="/%2e%2e/a")]},
                        {"checks": [dict(first, headers={"Host": "remote"})]},
                        {"checks": [dict(first, body={"password": "literal"})]},
                        {"checks": [dict(first, body={"name": "{{missing}}"})]}):
            with self.subTest(invalid=invalid), self.assertRaises(ValueError):
                policy.validate(invalid)
        with self.assertRaises(ValueError):
            policy.parse('{"mode":"AUTO","mode":"REQUIRED"}')

    def test_project_inference_never_imports_commands_or_secrets(self):
        data = [("package.json", b'{"scripts":{"test":"secret"},"dependencies":{"redis":"*"}}'),
                ("compose.yml", b"image: redis:7.2-alpine\npassword: secret"),
                ("Dockerfile", b"EXPOSE 8100"), ("pyproject.toml", b"fastapi"),
                ("openapi.yml", b"paths:\n  /ready:\n    get:\n      responses:\n        '200':\n"),
                ("start-stop-status", b'echo "$SYNOPKG_PKGVAR/db/main.sqlite"')]
        facts = discovery.collect(data, "source")
        result = discovery.propose({}, facts)
        self.assertNotIn("secret", json.dumps(facts))
        self.assertEqual(8100, result["port"])
        self.assertEqual("/ready", result["healthPath"])
        self.assertEqual(["db/main.sqlite"], result["sqlitePaths"])
        self.assertEqual([{"kind": "redis", "version": "7.2"}], result["services"])
        self.assertEqual(9000, discovery.propose({"port": 9000}, facts)["port"])
        self.assertNotIn("port", discovery.propose({}, discovery.collect(data + [("config.yml", b"port: 90")], "git")))

    def test_pinned_git_facts_follow_two_distinct_archives(self):
        with tempfile.TemporaryDirectory() as location, patch.dict(os.environ, {"SPK_UPGRADE_DATA_ROOT": location}):
            root = Path(location)
            def git(*args):
                return subprocess.check_output(["git", "-C", root, *args], text=True).strip()
            git("init", "--quiet")
            (root / "go.mod").write_text("module test")
            git("add", "go.mod")
            git("-c", "user.email=test@example.invalid", "-c", "user.name=test",
                "-c", "commit.gpgsign=false", "commit", "--quiet", "-m", "sample")
            commit = git("rev-parse", "HEAD^{tree}")
            (root / "go.mod").unlink()
            artifact = root / "archive"
            artifact.write_bytes(b"first")
            discovery.remember(root, commit, artifact, None)
            artifact.write_bytes(b"second")
            discovery.remember(root, commit, artifact, hashlib.sha256(b"first").hexdigest())
            self.assertEqual([dict(kind="language", source="git/go.mod", value="Go")],
                             discovery.cached(hashlib.sha256(b"second").hexdigest()))

    def test_incomplete_required_checks_fail_and_transient_fault_retries_once(self):
        report = {"plan": {"retries": 1}, "packageId": "x", "version": "2", "capabilities": [],
                  "previousVersion": None, "checks": [], "diagnostics": [], "status": "UNCOVERED"}
        with tempfile.TemporaryDirectory() as directory, patch.object(runner.sandbox, "run", side_effect=[
                ([{"id": "process", "status": "FAILED"}], "START_TIMEOUT"),
                ([{"id": "process", "status": "PASSED"}], None)]) as run:
            runner.run_plan(None, report, None, None, Path(directory), "amd64")
        self.assertEqual(2, run.call_count)
        self.assertEqual("FAILED", runner.classify(report, {"mode": "REQUIRED"}, True)["status"])
