"""Exercise immutable, per-lease source directories with local files and simulated HTTP only."""
from concurrent.futures import ThreadPoolExecutor
import base64
import hashlib
import io
import json
import os
from pathlib import Path
import tempfile
from threading import Barrier
import time
from types import SimpleNamespace
import unittest
from unittest.mock import patch

from tests.test_build_worker import worker
from tests.test_dependency_routes import client
from sspks.build import sspks_auto_dependencies as auto, sspks_dependency_routes as routes
from sspks.build import sspks_npm as npm
from sspks.sources.sspks_resources import POLICY


class DependencyCatalogTest(unittest.TestCase):
    def setUp(self):
        tmp = tempfile.TemporaryDirectory()
        self.addCleanup(tmp.cleanup)
        self.root = Path(tmp.name).resolve()
        self.directory = self.root / "catalog"
        self.directory.mkdir(mode=0o700)
        self.internal = dict(id="team", ecosystem="npm", kind="PRIVATE",
                             base="https://npm.internal.example/group", credential=True)
        env = patch.dict(os.environ, SPK_NETWORK_CATALOG_DIR=str(self.directory),
                         SPK_DEPENDENCY_REPOSITORIES=json.dumps([self.internal]),
                         SPK_CACHE_POOL="pool")
        env.start()
        self.addCleanup(env.stop)
        builtin = json.loads(routes._CONFIG.read_bytes())["repositories"] + [
            self.internal, dict(id="tool-npm-cn", ecosystem="tool-npm", kind="DOMESTIC",
                                base="https://registry.npmmirror.com", credential=False)]
        self.builtin = [dict(row, builtin=True, enabled=True) for row in builtin]
        self.repo = dict(id="near", ecosystem="npm", base="https://mirror.example/near",
                         kind="DOMESTIC", credential=False, builtin=False, enabled=True)
        self.catalog = dict(revision=1, managed=True, catalog=routes.catalog_hash(),
                            repositories=self.builtin + [self.repo])
        self.deadline = time.monotonic() + 18

    def save(self, catalog):
        raw = json.dumps(catalog).encode()
        digest = hashlib.sha256(raw).hexdigest()
        path = self.directory / (digest + ".json")
        path.write_bytes(raw)
        path.chmod(0o600)
        return digest

    def lease(self, *sources, ecosystem="npm", **changes):
        return dict(revision=7, catalog=routes.catalog_hash(), managedCatalog=self.save(self.catalog),
                    groups=[dict(ecosystem=ecosystem, routes=[dict(source=s, proxy="@direct") for s in sources])]) | changes

    @staticmethod
    def default(ecosystem, base):
        return dict(id="@official", ecosystem=ecosystem, kind="OFFICIAL", base=base,
                    credential=False, builtin=True, enabled=True)

    def test_http_and_local_advertise_only_when_private_directory_is_available(self):
        for mode, available in ((0o700, True), (0o750, False)):
            self.directory.chmod(mode)
            exchange = self.root / str(mode)
            exchange.mkdir()
            with patch.object(worker, "run_image_preparation", return_value=False), \
                    patch.object(worker, "worker_schema_version", return_value=0), \
                    patch.object(worker, "worker_capacity", return_value={}), \
                    patch.object(worker, "request", return_value=None) as request, \
                    patch.object(worker.dependency_probe, "_next_check", 0), \
                    patch.object(worker.sys, "stdin", SimpleNamespace(buffer=io.BytesIO())):
                worker.run_task("test", self.root, 0)
                fields, = [call.args[2] for call in request.call_args_list if call.args[1] == "/claim"]
                self.assertEqual("dependencyCatalog=true" in fields, available)
                self.assertEqual("dependencyCatalogV2=true" in fields, available)
                probe, = [call for call in request.call_args_list if call.args[1] == "/dependency-probes/claim"]
                self.assertEqual(probe.args[2], ["dependencyCatalogV2=true"] if available else [])
                worker.exchange_task(exchange, self.root, 0)
                for name in ("dependency-catalog", "dependency-catalog-v2"):
                    marker = exchange / name
                    self.assertEqual(marker.exists(), available)
                    if available:
                        self.assertEqual(marker.read_text(), "1")

    def test_platform_owns_the_new_directory_without_mutating_old_leases(self):
        legacy = self.lease("npm-cn", "near")
        changed = dict(self.builtin[0], base="https://modified.example/public")
        self.catalog.update(format=2, revision=2, repositories=[changed, self.repo])
        current = self.lease("near", "npm-cn")
        self.catalog.update(revision=3, repositories=[self.repo])
        removed = self.lease("npm-cn")
        with routes.bind(legacy):
            previous = auto.Stage(self.root, self.root / "alpha", self.deadline)
            self.assertEqual(routes.destinations(auto.NPM)[0].base, self.builtin[0]["base"])
            with routes.bind(current):
                active = auto.Stage(self.root, self.root / "beta", self.deadline)
                self.assertNotEqual(previous.namespace, active.namespace)
                self.assertEqual([d.address("/pkg") for d in routes.ordered(auto.NPM, None)],
                                 [("mirror.example", "/near/pkg"), ("modified.example", "/public/pkg")])
                with self.assertRaises(auto.DependencyArchiveError), routes.bind(removed):
                    self.fail("deleted built-in was restored")
            self.assertEqual(routes.destinations(auto.NPM)[0].base, self.builtin[0]["base"])
        self.assertNotIn("https", json.dumps(current))

    def test_default_address_is_scoped_to_ecosystem_and_maven_hosts_stay_independent(self):
        primary = self.default("maven", "https://repo.example/main")
        check = self.default("maven-check", "https://check.example/check")
        self.catalog.update(format=2, repositories=[primary, check, self.default("npm", "https://" + auto.NPM)])
        groups = [self.lease("@official", ecosystem=row["ecosystem"])["groups"][0]
                  for row in self.catalog["repositories"]]
        with routes.bind(self.lease(groups=groups)):
            targets = [routes.destinations(origin)[0] for origin in (auto.CENTRAL, auto.CENTRAL_MIRROR)]
            self.assertEqual([t.address("/maven2/org/a.jar") for t in targets],
                             [("repo.example", "/main/org/a.jar"), ("check.example", "/check/org/a.jar")])
            self.assertTrue(all(t.public_mirror for t in targets))
            self.assertFalse(routes.destinations(auto.NPM)[0].public_mirror)
        check["base"] = "https://repo.example/check"
        with self.assertRaises(auto.DependencyArchiveError), routes.bind(self.lease(groups=groups)):
            self.fail("Maven sources must remain independent")
        with self.assertRaises(auto.DependencyArchiveError), routes.bind(self.lease("@official", ecosystem="maven")):
            self.fail("single-source check must account for the other default")

    def test_running_build_uses_migrated_default_in_order_and_checks_independent_bytes(self):
        base = self.default("maven", "https://primary.example/repository")
        check = self.default("maven-check", "https://check.example/public")
        backup = dict(self.repo, ecosystem="maven", id="secondary")
        self.catalog.update(format=2, repositories=[base, check, backup])
        lease = self.lease("@official", "secondary", ecosystem="maven")
        lease["groups"] += self.lease("@official", ecosystem="maven-check")["groups"]
        path = "org/example/pkg/1/pkg-1.jar"
        sessions = {"primary.example": client(503), "mirror.example": client(200), "check.example": client(200)}
        calls = []

        def connect(host, *args, **kwargs):
            calls.append(host)
            return sessions[host]

        with routes.bind(lease), patch.object(auto, "https_client", side_effect=connect), \
                patch.object(routes, "record_build_output"):
            stage = auto.Stage(self.root, self.root / "cache", self.deadline)
            self.assertEqual(stage.maven_file(path).read_bytes(), b"ok")
        self.assertCountEqual(calls, sessions.keys())
        self.assertLess(calls.index("primary.example"), calls.index("mirror.example"))
        for session, prefix in zip(sessions.values(), ("/repository/", "/near/", "/public/")):
            self.assertEqual(session.request.call_args.args[1], prefix + path)

    def test_flat_container_and_index_default_addresses_are_independent(self):
        self.catalog.update(format=2, repositories=[
            self.default("nuget", "https://registry.example/metadata"),
            self.default("nuget-files", "https://files.example/packages")])
        lease = self.lease("@official", ecosystem="nuget")
        lease["groups"] += self.lease("@official", ecosystem="nuget-files")["groups"]
        with routes.bind(lease):
            for path, expected in [("/v3/catalog0/entry", ("registry.example", "/metadata/v3/catalog0/entry")),
                                   ("/v3-flatcontainer/demo", ("files.example", "/packages/demo"))]:
                target, = routes.ordered("api.nuget.org", None, path)
                self.assertEqual(target.address(path), expected)

    def test_single_source_file_probe_uses_exact_platform_default(self):
        self.catalog.update(format=2, repositories=[self.default("nuget-files", "https://files.example/packages")])
        claim = dict(network={}, fileSeconds=20, ecosystem="nuget-files",
                     dependencySources=self.lease("@official", ecosystem="nuget-files"))
        pin = hashlib.sha256(b"ok").hexdigest()
        sample = ("api.nuget.org", "/v3-flatcontainer/example.nupkg", pin)
        probe = worker.dependency_probe
        session = client(200)
        with patch.dict(probe._SAMPLES, {"nuget-files": sample}), \
                patch.object(auto, "https_client", return_value=session) as connect:
            self.assertEqual(probe.verify(claim)["outcome"], "VERIFIED")
            self.assertEqual(connect.call_args.args[0], "files.example")
            self.assertEqual(session.request.call_args.args[1], "/packages/example.nupkg")
            self.catalog["repositories"].clear()
            claim["dependencySources"] = self.lease("@official", ecosystem="nuget-files")
            self.assertEqual(probe.verify(claim)["outcome"], "POLICY")
            self.assertEqual(connect.call_count, 1)

    def test_custom_default_is_a_mirror_for_pnpm_and_go(self):
        default = self.default("npm", "https://custom.example/registry")
        self.catalog.update(format=2, repositories=[default, self.repo,
                            self.default("go", "https://" + auto.GO + "/custom")])
        with routes.bind(self.lease("@official", "near")):
            target, _ = routes.destinations(auto.NPM)
            self.assertTrue(target.public_mirror)
            self.assertFalse(target.official)
            digest = "sha512-" + base64.b64encode(hashlib.sha512(b"demo").digest()).decode()
            path = "/x/-/x-1.0.0.tgz"
            data = {"versions": {"1.0.0": {"dist": {"tarball": target.base + path, "integrity": digest}}},
                    "time": {"1.0.0": "2026-01-01T00:00:00.000Z"}}
            npm.inspect_index(data, "x", {"1.0.0": (digest, path)}, target)
        with routes.bind(self.lease("@official", ecosystem="go")), \
                patch.object(auto, "https_client", return_value=client(302)) as connect, \
                patch.object(auto, "_go_storage_path") as redirect:
            with self.assertRaises(auto.DependencyArchiveError):
                auto.fetch(auto.GO, "/example.org/path/@v/v1.0.0.zip", self.deadline, 4096, bytearray().extend)
            redirect.assert_not_called()
            self.assertEqual(connect.call_count, 1)

    def test_platform_rejects_ambiguous_defaults_and_invalid_directories(self):
        default = self.default("npm", "https://alternative.example/base")
        invalid = [[dict(default, **change)] for change in (
            dict(builtin=False), dict(credential=True), dict(kind="DOMESTIC"), dict(id="renamed"),
            dict(base="http://mirror.example"), dict(base="https://u:p@mirror.example"),
            dict(base="https://mirror.example/../pkg"), dict(enabled=1), dict(unknown="private-example")
        )]
        invalid.extend([[default, dict(default, base="https://duplicate.example")],
                        [default, dict(self.repo, base=default["base"])],
                        [default, self.repo, dict(self.repo, ecosystem="cargo")],
                        [default, dict(self.repo, kind="PRIVATE", credential=True, ecosystem="tool-npm")],
                        [default, *[dict(self.repo, id=f"r{i}", base=f"https://site{i}.example") for i in range(262)]]])
        for entries in invalid:
            self.catalog.update(format=2, repositories=entries)
            with self.subTest(entries=len(entries)), self.assertRaises(auto.DependencyArchiveError), \
                    routes.bind(self.lease("@official")):
                self.fail("invalid platform catalog")
        for version in (1, True, 2.0, 3, "2", None):
            self.catalog.update(format=version, repositories=[default])
            with self.subTest(version=version), self.assertRaises(auto.DependencyArchiveError), \
                    routes.bind(self.lease("@official")):
                self.fail("unknown catalog schema")

    def test_deleted_or_disabled_defaults_do_not_fall_back_to_unapproved_origins(self):
        default = self.default("npm", "https://" + auto.NPM)
        for rows in ([], [dict(default, enabled=False)]):
            self.catalog.update(format=2, repositories=[self.repo, *rows])
            with self.assertRaises(auto.DependencyArchiveError), routes.bind(self.lease("@official")):
                self.fail("unavailable default")
            with routes.bind(self.lease("near")), patch.object(auto, "https_client") as connect:
                self.assertEqual(routes.destinations(auto.NPM)[0].name, "near")
                with self.assertRaises(auto.DependencyArchiveError):
                    auto.fetch(auto.WHEELS, "/packages/a.whl", self.deadline, 4096, bytearray().extend)
                connect.assert_not_called()

    def test_editing_a_deployment_private_registry_does_not_redirect_existing_credentials(self):
        endpoint = dict(self.internal, builtin=True, enabled=True)
        token = self.root / "team.json"
        token.write_text(json.dumps(dict(base=endpoint["base"], authorization="Bearer simulated")))
        token.chmod(0o600)
        self.catalog.update(format=2, repositories=[endpoint])
        initial = self.lease("team")
        endpoint["base"] = "https://other.example/private"
        self.catalog["revision"] += 1
        with patch.dict(os.environ, SPK_DEPENDENCY_AUTH_DIRECTORY=str(self.root)):
            with routes.bind(initial):
                self.assertIn("Authorization", routes.destinations(auto.NPM)[0].headers())
            with routes.bind(self.lease("team")), self.assertRaises(routes.DependencyAccessError):
                routes.destinations(auto.NPM)[0].headers()

    def test_two_project_scopes_and_old_worker_policy_are_independent(self):
        first = self.lease("near")
        self.catalog["revision"] += 1
        self.repo["base"] = "https://another.example/v2"
        second = self.lease("near")
        barrier = Barrier(2)

        def resolve(pair):
            project, lease = pair
            with routes.bind(lease):
                barrier.wait(timeout=3)
                destination, = routes.destinations(auto.NPM)
                stage = auto.Stage(self.root, self.root / project, self.deadline)
                return destination.address("/pkg"), stage.namespace

        with ThreadPoolExecutor(max_workers=2) as pool:
            old, current = pool.map(resolve, [("alpha", first), ("beta", second)])
        self.assertEqual(old[0], ("mirror.example", "/near/pkg"))
        self.assertEqual(current[0], ("another.example", "/v2/pkg"))
        self.assertNotEqual(old[1], current[1])
        self.assertIsNone(routes.destinations(auto.NPM))
        legacy = self.lease("team")
        del legacy["managedCatalog"]
        with routes.bind(legacy):
            self.assertEqual(routes.destinations(auto.NPM)[0].base, self.internal["base"])
        self.assertNotIn("https", json.dumps(first))

    def test_disable_remove_and_change_take_effect_for_new_leases_only(self):
        first = self.lease("npm-cn", "near")
        with routes.bind(first):
            self.builtin[0]["enabled"] = False
            self.catalog["repositories"].pop()
            self.catalog["revision"] += 1
            for name in ("npm-cn", "near", "tool-npm-cn", "unknown"):
                with self.assertRaises(auto.DependencyArchiveError), routes.bind(self.lease(name)):
                    self.fail("revoked source was reachable")
            self.assertEqual([item.name for item in routes.destinations(auto.NPM)], ["npm-cn", "near"])
        with routes.bind(first):
            self.assertEqual(len(routes.destinations(auto.NPM)), 2)

    def test_bad_snapshot_never_reverts_to_deployment_or_runs_build(self):
        lease = self.lease("npm-cn")
        path = self.directory / (lease["managedCatalog"] + ".json")
        path.chmod(0o644)
        with self.assertRaises(auto.DependencyArchiveError), routes.bind(lease):
            self.fail("unsafe file")
        path.chmod(0o600)
        path.write_bytes(path.read_bytes() + b" ")
        with self.assertRaises(auto.DependencyArchiveError), routes.bind(lease):
            self.fail("mismatched hash")
        path.unlink()
        with patch.object(worker, "build") as build:
            artifact, result = worker.execute_attempt(self.root, dict(id="demo"), None, None, self.fail, -1,
                                                      dependency_sources=lease)
            self.assertIsNone(artifact)
            self.assertEqual(result["failureStage"], "prepare-workspace")
            self.assertIn("[worker-cause] dependency-policy", (self.root / "prepare-workspace.log").read_text())
            build.assert_not_called()

    def test_unknown_fields_replaced_builtins_and_private_content_rejected(self):
        invalid = [dict(catalog="e" * 64), dict(revision=True), dict(revision=0), dict(managed=False),
                   dict(repositories=self.builtin[1:]), dict(repositories=self.builtin * 2),
                   dict(repositories=[dict(self.builtin[0], base="https://altered.example")] + self.builtin[1:]),
                   dict(repositories=self.builtin[:-1]), dict(repositories=self.builtin[:-2] + self.builtin[-1:])]
        for change in (dict(id="team"), dict(base=self.internal["base"]), dict(base="https://x:y@mirror.example"),
                       dict(base="https://mirror.example:65536"), dict(base="https://mirror.example/../file"),
                       dict(credential=True), dict(kind="PRIVATE", credential=True, ecosystem="tool-npm"),
                       dict(enabled=1), dict(credential=1), dict(builtin=True), dict(kind="OTHER"),
                       dict(authorization="private-example")):
            invalid.append(dict(repositories=self.builtin + [dict(self.repo, **change)]))
        for override in invalid:
            with self.subTest(case=list(override)):
                lease = self.lease("npm-cn", managedCatalog=self.save(self.catalog | override))
                with self.assertRaises(auto.DependencyArchiveError) as fault, routes.bind(lease):
                    self.fail("invalid source directory")
                self.assertNotIn("private-example", str(fault.exception))

    def test_saved_proxy_order_three_stations_and_pinned_result(self):
        network = dict(revision=1, managed=True, registries=["docker.io"], mirrors=[],
                       proxies=[dict(id="relay", url="http://gateway.example:9000")])
        settings = {"network": {"catalog": self.save(network)}}
        lease = self.lease("near", "npm-cn", "@official")
        lease["groups"][0]["routes"][0]["proxy"] = "relay"
        path = "/pkg/-/pkg-1.tgz"
        responses = [client(503), client(404), client(200)]
        with POLICY.bind(settings), routes.bind(lease) as stats, \
                patch.object(auto.http.client, "HTTPSConnection", side_effect=responses) as calls, \
                patch.object(routes, "record_build_output") as messages:
            stage = auto.Stage(self.root, self.root / "cache", self.deadline)
            stage.materialize(auto.Blob("pkg.tgz", auto.NPM, path, hashlib.sha256(b"ok").hexdigest()))
            self.assertEqual(messages.call_count, 2)
            self.assertEqual((self.root / "pkg.tgz").read_bytes(), b"ok")
            self.assertEqual([c.args[0] for c in calls.call_args_list],
                             ["gateway.example", "registry.npmmirror.com", auto.NPM])
            responses[0].set_tunnel.assert_called_once_with("mirror.example", 443)
            self.assertEqual(responses[0].request.call_args.args[1], "/near" + path)
            self.assertLessEqual(calls.call_args_list[0].kwargs["timeout"], 6)
        self.assertEqual([x["source"] for x in stats], ["near", "npm-cn", "@official"])
        self.assertNotIn("https", json.dumps(stats))

    def test_time_budget_for_a_stalled_source_does_not_consume_the_next_route(self):
        timing = SimpleNamespace(monotonic=lambda: now)
        now = 0

        def stall(size):
            nonlocal now
            now += 10
            return b"stale"

        slow, ready = client(200), client(200)
        slow.getresponse.return_value.__enter__.return_value.read1.side_effect = stall
        body = bytearray()
        with routes.bind(self.lease("near", "npm-cn")) as stats, patch.object(auto, "time", timing), \
                patch.object(auto.http.client, "HTTPSConnection", side_effect=[slow, ready]), \
                patch.object(routes, "record_build_output"):
            auto.fetch(auto.NPM, "/pkg/-/pkg-1.tgz", 20, 4096, body.extend)
        self.assertEqual(body, b"ok")
        self.assertTrue(stats[0]["cooling"])
        self.assertEqual(stats[1]["successes"], 1)

    def test_changing_private_url_does_not_allow_reusing_its_credential_or_falling_back(self):
        self.repo.update(kind="PRIVATE", credential=True)
        token = self.root / "near.json"
        token.write_text(json.dumps(dict(base=self.repo["base"], authorization="Bearer simulated")))
        token.chmod(0o600)
        old = self.lease("near", "@official")
        self.repo["base"] = "https://other.example/near"
        self.catalog["revision"] += 1
        new = self.lease("near", "@official")
        session = client(200)
        with patch.dict(os.environ, SPK_DEPENDENCY_AUTH_DIRECTORY=str(self.root)), \
                patch.object(auto.http.client, "HTTPSConnection", return_value=session) as calls:
            with routes.bind(old):
                auto.fetch(auto.NPM, "/pkg/-/pkg-1.tgz", self.deadline, 4096, bytearray().extend)
                self.assertEqual(session.request.call_args.kwargs["headers"]["Authorization"], "Bearer simulated")
            with routes.bind(new), self.assertRaises(routes.DependencyAccessError):
                auto.fetch(auto.NPM, "/pkg/-/pkg-1.tgz", self.deadline, 4096, bytearray().extend)
            self.assertEqual(calls.call_count, 1)

    def test_no_fallback_on_credential_certificate_digest_or_redirect(self):
        lease = self.lease("near", "@official")
        bad_tls = client(200)
        bad_tls.request.side_effect = auto.ssl.SSLCertVerificationError()
        for first in (client(302), client(401), client(407), client(200, b"bad"), bad_tls):
            with routes.bind(lease), patch.object(auto.http.client, "HTTPSConnection", return_value=first) as calls:
                stage = auto.Stage(self.root, self.root / "cache", self.deadline)
                with self.assertRaises(auto.DependencyArchiveError):
                    stage.materialize(auto.Blob("pkg", auto.NPM, "/p", hashlib.sha256(b"ok").hexdigest()))
                self.assertEqual(calls.call_count, 1)

    def test_nuget_uses_files_group_only_for_flat_container_after_validating_metadata(self):
        host = "api.nuget.org"
        legacy = self.lease("@official", ecosystem="nuget-files")
        del legacy["managedCatalog"]
        with self.assertRaises(auto.DependencyArchiveError), routes.bind(legacy):
            self.fail("file-only groups require a managed catalog")
        self.catalog["repositories"].extend([
            dict(self.repo, id="index", base="https://index.example", ecosystem="nuget"),
            dict(self.repo, id="flat", base="https://files.example/v3", ecosystem="nuget-files"),
            dict(self.repo, id="flat2", base="https://other.example/public", ecosystem="nuget-files"),
        ])
        lease = self.lease("index", ecosystem="nuget")
        lease["groups"] += self.lease("flat", "flat2", "@official", ecosystem="nuget-files")["groups"]
        package = "/demo/1.0.0/demo.1.0.0.nupkg"
        source = "/v3-flatcontainer" + package
        catalog = "/v3/catalog0/data/2023.11.14.13.49.43/demo.1.0.0.json"
        digest = base64.b64encode(hashlib.sha512(b"ok").digest()).decode()
        lock = json.dumps({"version": 1, "dependencies": {"net8.0": {
            "Demo": {"type": "Direct", "resolved": "1.0.0", "contentHash": digest}}}})

        def requests(base):
            register = dict(catalogEntry=base + catalog, packageContent=base + source)
            record = {"@id": base + catalog, "id": "Demo", "version": "1.0.0", "packageHashAlgorithm": "SHA512",
                      "packageHash": digest, "packageSize": 2}
            return [client(200, json.dumps(row).encode()) for row in (register, record)]

        sessions = requests("https://" + host) + [client(404), client(200)]
        with routes.bind(lease), patch.object(auto.http.client, "HTTPSConnection", side_effect=sessions) as calls:
            stage = auto.Stage(self.root, self.root / "cache", self.deadline)
            auto.nuget_lock(stage, lock)
            stage.finish("dotnet")
            self.assertEqual([c.args[0] for c in calls.call_args_list],
                             ["index.example", "index.example", "files.example", "other.example"])
            self.assertEqual([s.request.call_args.args[1] for s in sessions[1:]],
                             [catalog, "/v3" + package, "/public" + package])
            self.assertEqual((self.root / "nuget/demo.1.0.0.nupkg").read_bytes(), b"ok")

        # Files explicitly bound to a private registry must never use flat-container mirrors.
        sessions = requests("https://index.example") + [client(200)]
        with routes.bind(lease), patch.object(auto.http.client, "HTTPSConnection", side_effect=sessions) as calls:
            private = self.root / "private"
            private.mkdir()
            stage = auto.Stage(private, self.root / "other", self.deadline)
            auto.nuget_lock(stage, lock)
            stage.finish("dotnet")
            self.assertEqual([c.args[0] for c in calls.call_args_list], ["index.example"] * 3)
            self.assertEqual(sessions[-1].request.call_args.args[1], source)

        with routes.bind(lease), patch.object(auto.http.client, "HTTPSConnection",
                                              side_effect=[client(404), client(404), client(200)]) as calls:
            auto.fetch(host, source, self.deadline, 4096, bytearray().extend)
            self.assertEqual(calls.call_args.args[0], host)
            self.assertEqual(calls.call_count, 3)

    def test_source_prefix_and_protocol_paths_are_preserved(self):
        examples = {
            "npm": (auto.NPM, "/@org/name/-/name-1.2.3.tgz"),
            "python": (auto.WHEELS, "/packages/ab/cd/" + "a" * 60 + "/example-1-py3-none-any.whl"),
            "pypi": ("pypi.org", "/pypi/example/1.2.3/json"),
            "maven": (auto.CENTRAL, "/maven2/org/example/pkg/1/pkg-1.jar"),
            "maven-check": (auto.CENTRAL_MIRROR, "/maven2/org/example/pkg/1/pkg-1.jar"),
            "go": (auto.GO, "/example.org/!module/@v/v1.2.3.zip"),
            "cargo": ("static.crates.io", "/crates/test-name/test-name-1.2.3.crate"),
            "nuget": ("api.nuget.org", "/v3/registration5-gz-semver2/test/1.2.3.json"),
            "packagist": (auto.PACKAGIST, "/p2/vendor/library.json"),
            "composer": (auto.COMPOSER, "/download/2.0.0/composer.phar"),
            "github-tree": (auto.GITHUB, "/repos/org/project/git/trees/" + "0" * 40 + "?recursive=1"),
            "github-zip": (auto.CODELOAD, "/org/project/zip/" + "1" * 40)
        }
        for key, (origin, path) in examples.items():
            self.repo["ecosystem"] = key
            response = client(200)
            with self.subTest(key), routes.bind(self.lease("near", ecosystem=key)), \
                    patch.object(auto.http.client, "HTTPSConnection", return_value=response) as calls:
                auto.fetch(origin, path, self.deadline, 4096, bytearray().extend)
                self.assertEqual(calls.call_args.args[0], "mirror.example")
                self.assertEqual(response.request.call_args.args[1], "/near" + path.removeprefix("/maven2"))
