"""Regression coverage for the bundled policies and operator-owned additions."""
from copy import deepcopy
import json
import os
from pathlib import Path
import tempfile
import unittest
from tests import legacy_declarations
from unittest.mock import patch

from sspks.acceptance.sspks_app_probe import extensions
from sspks.config import registry
from sspks.upgrade import sspks_upgrade_contract as store


class RegistryTest(unittest.TestCase):
    def setUp(self):
        legacy_declarations.install(self)
        directory = tempfile.TemporaryDirectory()
        self.addCleanup(directory.cleanup)
        self.root = Path(directory.name).resolve()
        self.contracts = self.root / registry.CONTRACTS
        self.extensions = self.root / registry.EXTENSIONS
        self.write({}, {})
        self.environment = patch.dict(os.environ, SPK_ACCEPTANCE_CONFIG=str(self.root))
        self.environment.start()
        self.addCleanup(self.environment.stop)
        self.defaults, self.groups = registry.load_config()
        self.package, self.rule = next(iter(self.defaults.items()))
        self.verifier = self.rule["verifier"]
        self.profile = deepcopy(self.groups["migrations"][self.verifier])

    def write(self, contracts, extensions):
        self.contracts.write_text(json.dumps(contracts))
        self.extensions.write_text(json.dumps(extensions))

    def test_installed_and_custom_contracts_select_their_own_runtime(self):
        rule = deepcopy(self.rule)
        rule.update(verifier="alternate", metadata="meta/build-receipt.json")
        self.profile["journal"].update(path="history/order.json", suffix=".ddl", name="identifier")
        self.profile["sourceChecks"]["platform"] = "linux/arm64"
        self.profile["database"] = "isolated_sample"
        self.write({"Synthetic-One": rule}, {"migrations": {"alternate": self.profile}})
        script = Path(store.__file__).with_name("verify_schema_upgrade.py")
        custom = store.load_verifier(script, "Synthetic-One")
        original = store.load_verifier(script, self.package)
        self.assertEqual(custom.PROFILE, self.profile)
        self.assertEqual(custom.META, rule["metadata"])
        self.assertEqual(custom.PLATFORM, "linux/arm64")
        self.assertEqual(original.PROFILE, self.groups["migrations"][self.verifier])
        self.assertEqual(original.CONTRACT, self.rule)
        with self.assertRaises(custom.Refused):
            custom.configure("unbound")

    def test_profiles_can_be_reused_with_no_change_to_bundled_bindings(self):
        name = next(iter(self.groups["profiles"]))
        self.write({}, {"bindings": {"other-1": name, "other-2": name}})
        contracts, groups = registry.load_config()
        self.assertEqual(contracts, self.defaults)
        self.assertEqual(extensions(groups)["other-1"], self.groups["profiles"][name])
        self.assertEqual(extensions(groups)["other-1"], extensions(groups)["other-2"])
        self.assertNotIn("other-1", self.groups["bindings"])

    def test_ambiguous_or_overriding_configuration_stops_before_execution(self):
        name = next(iter(self.groups["profiles"]))
        for contracts, groups in [
                ({self.package: {}}, {}), ({}, {"profiles": {name: {}}}),
                ({}, {"bindings": {self.package: name}}),
                ({next(iter(self.groups["bindings"])): self.rule}, {}),
                ({}, {"bindings": {"demo": "not-registered"}}),
                ({}, {"unknown": {}}), ({"demo": dict(self.rule, verifier="absent")}, {}),
                ({"demo": dict(self.rule, policy=self.rule["metadata"])}, {}),
                ({"demo": dict(self.rule, checks=[])}, {}),
                ({"demo": dict(self.rule, migrations="../outside")}, {}),
                ({"demo": dict(self.rule, requirements={"postgresMajor": -1})}, {})]:
            self.write(contracts, groups)
            with self.assertRaises(ValueError):
                registry.load_config()

    def test_unusable_journal_and_invalid_version_are_rejected(self):
        for changes in ({"path": "a//b"}, {"path": "/journal"}, {"path": "meta/../db"},
                        {"suffix": "..ddl"}, {"index": self.profile["journal"]["time"]},
                        {"path": "order" + self.profile["journal"]["suffix"]}):
            invalid = dict(self.profile, journal=dict(self.profile["journal"], **changes))
            self.write({}, {"migrations": {"additional": invalid}})
            with self.assertRaises(ValueError):
                registry.load_config()
        for major in (True, 0, 2**31, "16"):
            self.write({}, {"migrations": {"additional": dict(self.profile, postgresMajor=major)}})
            with self.assertRaises(ValueError):
                registry.load_config()

    def test_dsm_targets_resolve_only_within_one_cpu_family(self):
        self.assertTrue(store.matches_arch("geminilake apollolake", "linux/amd64"))
        self.assertTrue(store.matches_arch("armv8 rtd1296", "linux/arm64"))
        for arch in ("noarch", "v1000 arm64", "new-unknown", "x86_64 noarch", ""):
            self.assertIsNone(registry.architecture(arch))

    def test_directory_is_selected_only_by_deployment(self):
        key = "SPK_ACCEPTANCE_CONFIG"
        self.assertEqual(store.verification_environment({key: "project"})[key], str(self.root))
        with patch.dict(os.environ, clear=True):
            self.assertNotIn(key, store.verification_environment({key: "project"}))
        with patch.dict(os.environ, {key: "relative"}), self.assertRaises(ValueError):
            registry.load_config()
        self.contracts.write_text('{"bad": {}, "bad": {}}')
        with self.assertRaisesRegex(ValueError, "Duplicate"):
            registry.load_config()
        self.contracts.unlink()
        with self.assertRaises(ValueError):
            registry.load_config()
        self.contracts.symlink_to(self.extensions)
        with self.assertRaises(ValueError):
            registry.load_config()
