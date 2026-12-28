"""Build-time backup simulations must never call the original package or a real service."""
import copy
import hashlib
from pathlib import Path
import tempfile
import unittest
from unittest.mock import patch

from sspks.packaging import sspks_package as package
from sspks.upgrade import sspks_upgrade as upgrade
from sspks.upgrade import sspks_upgrade_rehearsal as rehearsal
from sspks.upgrade.sspks_upgrade_contract import MIGRATIONS


POINTER = {"pointer": "upgrade-guard.json", "pointerField": "copy.configurationBackup", "parent": "backups",
           "requiredEntries": ["service.json"], "optionalEntries": ["upgrade-guard.json", "result.json"]}
ARCHIVE = {"archive": "before.tar", "requiredEntries": ["workspace", "home", "key"], "optionalEntries": ["cache"]}


class RehearsalTests(unittest.TestCase):
    def metadata(self):
        temporary = tempfile.TemporaryDirectory()
        self.addCleanup(temporary.cleanup)
        metadata = Path(temporary.name)
        (metadata / "INFO").write_text('package="Example"\nversion="1.2-3"\n')
        scripts = metadata / "scripts"
        scripts.mkdir()
        for name in ("preupgrade", "postupgrade", "start-stop-status"):
            entry = scripts / name
            entry.write_text(f'#!/bin/sh\ntouch "{metadata / "executed"}"\nexit 1\n')
            entry.chmod(0o755)
        return metadata

    def hooks(self, policy, cleanup=True, contract=None):
        metadata = self.metadata()
        upgrade.install_hooks(metadata, cleanup, policy, contract)
        return metadata

    def test_assembly_binds_effective_policy_and_every_final_script_to_the_receipt(self):
        metadata = self.metadata()
        scripts = metadata / "scripts"
        spec = {"pointer": "upgrade-guard.json", "pointerField": "configurationBackup",
                "parent": "backups", "requiredEntries": ["service.json"]}
        policy = {"paths": [], "rules": {"scriptBackup": spec}}
        delivery = {"sourceCommit": "a" * 40, "applicationMigrationSha256": "b" * 64, "verifiedMigrations": 12,
                    "protection": MIGRATIONS["drizzle-postgres"]["protection"]}
        package.rehearse_upgrade(metadata, policy, True, delivery)
        self.assertNotIn("optionalEntries", spec)
        self.assertFalse((metadata / "executed").exists())
        files = {"scripts/" + path.name: path.read_bytes() for path in scripts.iterdir()}
        self.assertIn("scripts/sspks-original-preupgrade", files)
        self.assertIn("scripts/postuninst", files)
        helper = "scripts/sspks-upgrade"
        source, receipt = files[helper].split(b"# SSPKS-REHEARSAL-V1 ")
        expected = dict(spec, optionalEntries=["upgrade-guard.json", "schema-upgrade-result.json"])
        effective = {"paths": [], "rules": {"scriptBackup": expected}}
        self.assertEqual(source, upgrade.helper_source(effective, True, delivery).encode())
        files[helper] = source
        manifest = "".join(f"{name} {hashlib.sha256(files[name]).hexdigest()}\n" for name in sorted(files))
        self.assertEqual(receipt.decode(), hashlib.sha256(manifest.encode()).hexdigest() + "\n")

    def test_assembly_does_not_mark_a_failed_simulation_as_passed(self):
        metadata = self.metadata()
        with patch.object(package, "run_rehearsal", side_effect=ValueError("failed")), \
                self.assertRaises(package.UpgradeError):
            package.rehearse_upgrade(metadata, {"paths": ["config"]}, True)
        self.assertNotIn(b"# SSPKS-REHEARSAL-V1 ", (metadata / "scripts/sspks-upgrade").read_bytes())

    def test_effective_policy_clean_and_retain_without_running_package_or_host_checks(self):
        for policy in (
            {"paths": ["config", "data/*.db"], "healthPort": 8103, "healthPath": "/ready", "rules": {
                "optionalPaths": ["plugins"], "lifecycle": {"persistentPaths": ["config/user"],
                                                            "minimumVersion": "1.0-1", "minimumFreeMiB": 2147483647}}},
            {"paths": ["config"], "rules": {"lifecycle": {
                "allowRestore": True, "restoreOnStartFailure": True, "verifyStart": True}}},
            {"paths": [], "rules": {"scriptBackup": POINTER}},
            {"paths": [], "rules": {"scriptBackup": {"pointer": ".copy", "requiredEntries": ["config"]}}},
            {"paths": [], "rules": {"scriptBackup": ARCHIVE}},
            {"paths": ["config"], "rules": {"scriptBackup": POINTER}},
            {"paths": ["config"], "rules": {"database": {"engine": "POSTGRESQL", "name": "demo",
             "profile": "example", "checks": [{"table": "demo"}]}}},
        ):
            for cleanup in (None, True, False):
                with self.subTest(policy=policy, cleanup=cleanup):
                    original = copy.deepcopy(policy)
                    metadata = self.hooks(policy, cleanup)
                    with patch("subprocess.Popen", side_effect=AssertionError("unexpected execution")), \
                            patch("socket.create_connection", side_effect=AssertionError("unexpected connection")):
                        rehearsal.run_rehearsal(metadata, policy, cleanup)
                    self.assertEqual(policy, original)
                    self.assertIsNone(upgrade.POLICY)
                    self.assertFalse((metadata / "executed").exists())

    def test_no_managed_policy_and_readiness_only(self):
        rehearsal.run_rehearsal(Path("unused"), None, None)
        policy = {"paths": [], "healthPort": 8123, "healthPath": "/"}
        rehearsal.run_rehearsal(self.hooks(policy), policy, True)

    def test_delivery_contract_is_bound_to_the_helper_and_is_not_a_live_database_check(self):
        policy = {"paths": [], "rules": {"scriptBackup": POINTER}}
        contract = {"verifier": "example"}
        metadata = self.hooks(policy, contract=contract)
        rehearsal.run_rehearsal(metadata, policy, True, contract)
        self.assertIsNone(upgrade.DELIVERY)
        with self.assertRaisesRegex(ValueError, "策略不一致"):
            rehearsal.run_rehearsal(metadata, policy, True)

    def test_tampered_helper_or_wrong_policy_is_rejected_before_execution(self):
        policy = {"paths": ["config"]}
        metadata = self.hooks(policy)
        with self.assertRaisesRegex(ValueError, "策略不一致"):
            rehearsal.run_rehearsal(metadata, {"paths": ["data"]}, True)
        with self.assertRaisesRegex(ValueError, "策略不一致"):
            rehearsal.run_rehearsal(metadata, policy, False)
        (metadata / "scripts/sspks-upgrade").write_text("raise AssertionError('untrusted')\n")
        with self.assertRaisesRegex(ValueError, "策略不一致"):
            rehearsal.run_rehearsal(metadata, policy, True)

    def test_missing_capture_and_start_check_block_packaging(self):
        policy = {"paths": [], "rules": {"scriptBackup": POINTER}}
        for script, action in (("preupgrade", "capture"), ("start-stop-status", "check")):
            metadata = self.hooks(policy)
            wrapper = metadata / "scripts" / script
            wrapper.write_text(wrapper.read_text().replace(action, "omitted"))
            with self.assertRaisesRegex(ValueError, "演练失败"):
                rehearsal.run_rehearsal(metadata, policy, True)

    def test_exercise_detects_failed_cleanup_and_premature_deletion(self):
        policy = {"paths": ["config"]}
        metadata = self.hooks(policy)
        for failure in ("ignored", "premature"):
            hooks = rehearsal.simulation(policy)
            if failure == "ignored":
                hooks.retire_snapshot = lambda *args: None
            else:
                lifecycle = hooks.lifecycle

                def premature(*args):
                    lifecycle(*args, checked=True)

                hooks.lifecycle = premature
            with patch.object(rehearsal, "simulation", return_value=hooks), self.assertRaisesRegex(ValueError, "演练失败"):
                rehearsal.run_rehearsal(metadata, policy, True)

    def test_negative_cases_detect_an_unsafe_script_cleanup(self):
        for spec, scenario in ((ARCHIVE, "unknown"), (POINTER, "changed")):
            policy = {"paths": [], "rules": {"scriptBackup": spec}}
            hooks = rehearsal.simulation(policy)
            if scenario == "unknown":
                hooks.script_candidate = lambda state, spec: state / spec["archive"]

            def unsafe(state, version, spec):
                if spec.get("archive"):
                    (state / spec["archive"]).unlink()
                else:
                    (state / spec["pointer"]).unlink()

            hooks.retire_script = unsafe
            with tempfile.TemporaryDirectory() as directory, self.assertRaisesRegex(ValueError, "误删"):
                rehearsal.exercise(hooks, Path(directory), "Example", "1.2-3", True, scenario)
