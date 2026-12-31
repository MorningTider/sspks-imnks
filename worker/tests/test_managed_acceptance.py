"""The platform may vary approved data, never provide an executable or a definition."""
from contextlib import nullcontext
import copy
import hashlib
import io
import json
import os
from pathlib import Path
import shutil
import subprocess
import sys
from tempfile import TemporaryDirectory
from types import SimpleNamespace
import unittest
from unittest.mock import Mock, patch

from sspks.acceptance import sspks_app_probe as probe
from sspks.config import registry
from sspks.runtime import worker
from sspks.upgrade import sspks_upgrade_contract as gate
from tests import legacy_declarations


class ManagedAcceptanceTest(unittest.TestCase):
    def setUp(self):
        temporary = TemporaryDirectory()
        self.addCleanup(temporary.cleanup)
        self.root = Path(temporary.name).resolve()
        baseline = self.root / "config"
        shutil.copytree(legacy_declarations.PREVIOUS, baseline)
        registry_path = patch.object(registry, "BUNDLED", baseline)
        registry_path.start()
        self.addCleanup(registry_path.stop)
        environment = patch.dict(os.environ)
        environment.start()
        self.addCleanup(environment.stop)
        for key in ("SPK_ACCEPTANCE_CONFIG", "SPK_MANAGED_ACCEPTANCE"):
            os.environ.pop(key, None)
        self.groups = copy.deepcopy(legacy_declarations.GROUPS)
        self.groups["bindings"]["SecondNotes"] = "notes"
        self.contracts = copy.deepcopy(legacy_declarations.CONTRACTS)
        self.contracts["OtherDatabase"] = copy.deepcopy(next(iter(self.contracts.values())))
        hashes = {}
        for name, value in ((registry.EXTENSIONS, self.groups), (registry.CONTRACTS, self.contracts)):
            data = json.dumps(value).encode()
            (baseline / name).write_bytes(data)
            hashes[name] = hashlib.sha256(data).hexdigest()
        (baseline / registry.BASELINE).write_text(json.dumps(hashes))
        self.bundle = {"extensionsSha256": hashes[registry.EXTENSIONS], "contractsSha256": hashes[registry.CONTRACTS],
                       "rules": [{"packageId": name, "revision": 1, "values": {}}
                                 for name in [*self.contracts, *self.groups["bindings"]]]}

    def values(self, name):
        return next(item for item in self.bundle["rules"] if item["packageId"] == name)["values"]

    def test_shared_profiles_and_verifier_are_isolated(self):
        self.values("SecondNotes").update({"/profile/http/port": 14864, "/profile/http/prefix": "/new/api/",
                                            "/profile/curl/path": "/new/api/live", "/profile/backup/directories/0": "usr"})
        self.values("siyuan-native")["/profile/http/port"] = 6507
        self.values("OtherDatabase").update({"/contract/receipt": "proof/ready.json", "/profile/storage": "local/data"})
        self.values("MoviePilot").update({"/profile/aliases/python": "Py/target/bin/python3.13",
                                          "/profile/http/groups/ready/0/attempts": 10})
        self.values("postgresql18")["/profile/postgres/extensions/0"] = "demo_ext"
        with gate.managed_attempt(self.bundle):
            contracts, script = gate.runtime()
            apps = probe.active_extensions()
            self.assertEqual(apps["SecondNotes"]["http"]["port"], 14864)
            self.assertEqual(apps["siyuan-native"]["http"]["port"], 6507)
            self.assertEqual(apps["MoviePilot"]["aliases"]["Py/target/bin/python3.13"], "python")
            self.assertEqual(apps["postgresql18"]["postgres"]["extensions"][0], "demo_ext")
            self.assertEqual(contracts["OtherDatabase"]["receipt"], "proof/ready.json")
            self.assertEqual(gate.load_verifier(script, "OtherDatabase").PROFILE["storage"], "local/data")
            self.assertNotEqual(gate.load_verifier(script, next(iter(self.contracts))).PROFILE["storage"], "local/data")
            env = gate.verification_environment({"SPK_MANAGED_ACCEPTANCE": "/project", "SPK_ACCEPTANCE_CONFIG": "/project"})
            self.assertNotIn("SPK_ACCEPTANCE_CONFIG", env)
            self.assertNotIn("SPK_MANAGED_ACCEPTANCE", os.environ)
            location = Path(env["SPK_MANAGED_ACCEPTANCE"])
            self.assertEqual(json.loads(location.read_bytes()), self.bundle)
        self.assertFalse(location.exists())
        self.assertNotIn("SecondNotes", probe.active_extensions())
        self.assertNotIn("SPK_MANAGED_ACCEPTANCE", gate.verification_environment({"SPK_MANAGED_ACCEPTANCE": "/project"}))
        with gate.managed_attempt(None):
            self.assertEqual(registry.load_config(), (self.contracts, self.groups))

    def test_rejects_unauthorized_changes_before_reading_project(self):
        invalid = [
            ("SecondNotes", "/profile/http/port", True),
            ("SecondNotes", "/profile/http/port", 65536),
            ("SecondNotes", "/profile/backup/directories/0", "workspace"),
            ("SecondNotes", "/profile/backup/archive", "../file"),
            ("SecondNotes", "/profile/curl/path", "//example.org"),
            ("SecondNotes", "/profile/http/prefix", "/%2e%2e/"),
            ("SecondNotes", "/profile/http/groups/login/0/path", "/private"),
            ("SecondNotes", "/profile/http/groups/login/0/attempts", 10),
            ("qBittorrent", "/profile/http/port", 8080),
            ("MoviePilot", "/profile/aliases/python", "pkg/target/shell"),
            ("MoviePilot", "/profile/http/groups/ready/00/attempts", 2),
            ("MoviePilot", "/profile/http/groups/ready/0/attempts", 121),
            ("MoviePilot", "/profile/runnerImage", "sha256:" + "0" * 64),
            ("MoviePilot", "/profile/marker/payload", "file/../plain"),
            ("postgresql18", "/profile/postgres/major", 16),
            ("postgresql18", "/profile/postgres/extensions/0", "pg_trgm"),
            ("OtherDatabase", "/contract/receipt", "app/migrations/file"),
            ("OtherDatabase", "/contract/dependency", "another>=1.0"),
            ("OtherDatabase", "/contract/policy", "other.py"),
            ("OtherDatabase", "/profile/controller", "other.py"),
        ]
        for name, key, value in invalid:
            with self.subTest(key=key, value=value), self.assertRaises(ValueError):
                self.values(name)[key] = value
                with gate.managed_attempt(self.bundle):
                    self.fail("unapproved field reached the build")
            self.values(name).clear()

    def test_snapshot_binding_rejects_invalid_or_missing_rules(self):
        rules = self.bundle["rules"]
        for bad in ({"extensionsSha256": "0"*64}, {"contractsSha256": None}, {"rules": rules[:-1]},
                    {"rules": rules + [rules[0]]}, {"extra": "unexpected"},
                    {"rules": [dict(rules[0], revision=False), *rules[1:]]},
                    {"rules": [dict(rules[0], packageId="unknown"), *rules[1:]]}):
            with self.subTest(fields=list(bad)), self.assertRaises(ValueError):
                with gate.managed_attempt(dict(self.bundle, **bad)):
                    self.fail("invalid revision was accepted")

    def test_isolated_verification_tools_read_same_platform_file(self):
        self.values("SecondNotes")["/profile/http/port"] = 10010
        self.values("OtherDatabase")["/profile/storage"] = "another/storage"
        bundle = self.root / "params.json"
        bundle.write_text(json.dumps(self.bundle))
        # Install the actual distribution modules beside the historical baseline.
        runtime = self.root / "worker"
        for name in (worker.INSTALL_DIR / "runtime.list").read_text().splitlines():
            if name.endswith(".py") or name.endswith("architectures.json"):
                (runtime / name).parent.mkdir(parents=True, exist_ok=True)
                shutil.copyfile(worker.INSTALL_DIR / name, runtime / name)
        for name in (registry.CONTRACTS, registry.EXTENSIONS, registry.BASELINE):
            shutil.copyfile(registry.BUNDLED / name, runtime / "sspks/config" / name)
        env = {**os.environ, registry.MANAGED: str(bundle)}
        command = [sys.executable, "-IB", "-c", """
import sys
sys.path.insert(0, sys.argv[1])
from sspks.acceptance import sspks_app_probe as app
from sspks.upgrade import sspks_upgrade_contract as contract, verify_schema_upgrade as verifier
contract.runtime()
assert app.active_extensions()["SecondNotes"]["http"]["port"] == 10010
verifier.configure("OtherDatabase")
assert verifier.PROFILE["storage"] == "another/storage"
""", str(runtime)]
        subprocess.run(command, env=env, check=True, timeout=10)
        self.bundle["contractsSha256"] = "wrong"
        bundle.write_text(json.dumps(self.bundle))
        result = subprocess.run(command, env=env, capture_output=True, timeout=10)
        self.assertNotEqual(result.returncode, 0)
        self.assertIn(b"Invalid managed acceptance", result.stderr)

    def test_operator_additions_remain_read_only_and_never_affect_baseline_hash(self):
        hashes = registry.installed_hashes()
        operator = self.root / "operator"
        operator.mkdir()
        os.environ["SPK_ACCEPTANCE_CONFIG"] = str(operator)
        (operator / registry.CONTRACTS).write_text("{}")
        (operator / registry.EXTENSIONS).write_text(json.dumps({"bindings": {"Extra": "notes"}}))
        self.values("SecondNotes")["/profile/http/port"] = 3123
        with gate.managed_attempt(self.bundle):
            self.assertEqual(probe.active_extensions()["Extra"]["http"]["port"], 6806)
            self.assertEqual(registry.installed_hashes(), hashes)
        self.bundle["rules"].append({"packageId": "Extra", "revision": 1, "values": {"/profile/http/port": 1}})
        with self.assertRaises(ValueError):
            with gate.managed_attempt(self.bundle):
                self.fail("operator definition must remain read-only")

    def test_failure_does_not_fetch_sources_or_leak_config_to_next_attempt(self):
        task = {"id": "fixture", "managedAcceptance": {"from": "project"}}
        environment = {"SPK_MANAGED_ACCEPTANCE": "project", "SPK_ACCEPTANCE_CONFIG": "/project",
                       "SPK_MANAGED_ACCEPTANCE_SHA256": "project"}
        with patch.object(worker, "build") as build:
            _, result = worker.execute_attempt(self.root, task, None, None, self.fail, 0,
                                               managed_acceptance=dict(self.bundle, rules=[]))
            self.assertEqual(result["failureStage"], "prepare-workspace")
            self.assertIn("[worker-cause] acceptance-policy", (self.root / "prepare-workspace.log").read_text())
            build.assert_not_called()
            def fail(*args, **kwargs):
                self.assertEqual(gate.verification_environment(environment), {})
                self.assertNotIn("SecondNotes", probe.active_extensions())
                raise ValueError("ordinary failure")
            build.side_effect = fail
            _, result = worker.execute_attempt(self.root, task, None, None, lambda: None, 0)
            self.assertEqual(result["failureStage"], "fetch-source")
            build.assert_called_once()

    def test_file_is_removed_on_tampering_or_cancellation(self):
        with self.assertRaisesRegex(ValueError, "parameters changed"):
            with gate.managed_attempt(self.bundle):
                path = Path(gate.verification_environment({})[registry.MANAGED])
                path.chmod(0o600)
                path.write_text("{}")
                registry.load_config()
        self.assertFalse(path.exists())
        self.assertNotIn("SecondNotes", probe.active_extensions())
        with self.assertRaises(KeyboardInterrupt):
            with gate.managed_attempt(self.bundle):
                path = Path(gate.verification_environment({})[registry.MANAGED])
                raise KeyboardInterrupt
        self.assertFalse(path.exists())

    def test_only_top_level_leases_can_supply_rules(self):
        task = {"id": "demo", "managedAcceptance": {"untrusted": True}}
        lease = {"task": task, "managedAcceptance": self.bundle}
        ext, contracts = registry.installed_hashes()
        with patch.object(worker, "run_image_preparation", return_value=False), \
                patch.object(worker, "worker_schema_version", return_value=0), \
                patch.object(worker, "worker_capacity", return_value={}), \
                patch.object(worker, "request", return_value=None) as request:
            worker.run_task("test", self.root, 0)
            fields = next(call.args[-1] for call in request.call_args_list if call.args[1] == "/claim")
            self.assertIn("managedAcceptance=true", fields)
            self.assertIn("acceptanceExtensionsSha256=" + ext, fields)
            self.assertIn("acceptanceContractsSha256=" + contracts, fields)
        for index, spec in enumerate((lease, {"task": task})):
            exchange = self.root / str(index)
            exchange.mkdir()
            expected = spec.get("managedAcceptance")
            stdin = SimpleNamespace(buffer=io.BytesIO(json.dumps(spec).encode()))
            result = {"phaseTrace": ["claimed:0", "prepare-workspace:0"], "failureStage": "prepare-workspace"}
            with patch.object(worker, "worker_schema_version", return_value=0), \
                    patch.object(worker, "worker_capacity", return_value={}), \
                    patch.object(worker, "request", return_value=None), \
                    patch.object(worker, "execute_attempt", return_value=(None, result)) as attempt, \
                    patch.object(worker.sys, "stdin", stdin):
                (self.root / worker.ARCHIVE_LOG_NAME).touch()
                worker.exchange_task(exchange, self.root, 0)
                self.assertEqual((exchange/"managed-acceptance").read_text(), ext + " " + contracts)
                self.assertEqual(attempt.call_args.kwargs["managed_acceptance"], expected)
                worker.run_claimed_task("test", self.root, spec, task, "lease", 0, None)
                self.assertEqual(attempt.call_args.kwargs["managed_acceptance"], expected)

    def test_exercise_receives_only_bound_profile_over_stdin_without_config_mount(self):
        self.values("SecondNotes")["/profile/http/port"] = 16111
        runtime = Mock()
        runtime.container.return_value = nullcontext("test-container")
        runtime.docker.return_value = "passed"
        payload = self.root / "candidate"
        payload.mkdir()
        args = SimpleNamespace(package="SecondNotes", version="1.0", cleanup="0", previous=payload,
                               target=payload, previous_scripts=payload, target_scripts=payload)
        with gate.managed_attempt(self.bundle):
            probe.run(runtime, args, self.root)
        mounts = " ".join(runtime.container.call_args.args)
        self.assertNotIn("profile.json", mounts)
        self.assertNotIn("SPK_MANAGED_ACCEPTANCE", mounts)
        self.assertNotIn(str(registry.BUNDLED), mounts)
        self.assertEqual(runtime.docker.call_args.args[:2], ("exec", "-i"))
        package, profile = json.loads(runtime.docker.call_args.kwargs["data"])
        self.assertEqual(package, "SecondNotes")
        self.assertEqual(profile["http"]["port"], 16111)
        self.assertNotIn("rules", profile)

    def test_direct_file_rejects_links_and_duplicate_keys(self):
        location = self.root / "platform.json"
        location.write_text(json.dumps(self.bundle))
        link = self.root / "linked.json"
        link.symlink_to(location)
        for invalid in (str(link), location.name, ""):
            with self.subTest(invalid=invalid), patch.dict(os.environ, {registry.MANAGED: invalid}):
                with self.assertRaises(ValueError):
                    registry.load_config()
        location.write_text('{"rules":[],' + json.dumps(self.bundle)[1:])
        with patch.dict(os.environ, {registry.MANAGED: str(location)}):
            with self.assertRaisesRegex(ValueError, "Duplicate"):
                registry.load_config()

    def test_other_attempts_cannot_change_a_pinned_revision(self):
        from contextvars import Context, copy_context
        second = Context()
        self.values("SecondNotes")["/profile/http/port"] = 15100
        approved = copy.deepcopy(self.bundle)
        self.values("SecondNotes")["/profile/http/port"] = 16100
        for row in self.bundle["rules"]:
            row["revision"] = 2

        def current():
            return probe.active_extensions()["SecondNotes"]["http"]["port"]

        def later():
            with gate.managed_attempt(self.bundle):
                self.assertEqual(current(), 16100)
                self.assertEqual(first.run(current), 15100)

        with gate.managed_attempt(approved):
            first = copy_context()
            self.assertEqual(current(), 15100)
            second.run(later)
            self.assertEqual(current(), 15100)
