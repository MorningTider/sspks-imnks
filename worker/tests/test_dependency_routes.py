"""Offline transport tests. Nothing here resolves names or opens a socket."""
import base64
import hashlib
import json
import os
from pathlib import Path
import tempfile
import time
import unittest
from unittest.mock import MagicMock, patch

from sspks.build import sspks_auto_dependencies as auto, sspks_dependency_routes as routes
from sspks.build import sspks_dependency_probe as probe
from sspks.sources.sspks_resources import POLICY


def client(status, content=b"ok", length=None):
    session = MagicMock()
    response = session.getresponse.return_value.__enter__.return_value
    response.status = status
    response.getheader.side_effect = ["identity", str(len(content) if length is None else length)]
    response.read1.side_effect = [content, b""]
    return session


class DependencyRoutingTest(unittest.TestCase):
    def setUp(self):
        scope = tempfile.TemporaryDirectory()
        self.addCleanup(scope.cleanup)
        self.root = Path(scope.name).resolve()
        self.record = {"id": "internal", "kind": "PRIVATE", "base": "https://packages.example.com/team",
                       "ecosystem": "npm", "credential": True}
        self.authorization = self.root / "internal.json"
        self.authorization.write_text(json.dumps({"base": self.record["base"], "authorization": "Bearer private-example"}))
        self.authorization.chmod(0o600)
        env = patch.dict(os.environ, SPK_DEPENDENCY_REPOSITORIES=json.dumps([self.record]),
                         SPK_DEPENDENCY_AUTH_DIRECTORY=str(self.root), SPK_APPROVED_PROXIES="relay=http://proxy.example:8888")
        env.start()
        self.addCleanup(env.stop)
        self.policy = {"revision": 2, "catalog": routes.catalog_hash(), "groups": [
            {"ecosystem": "npm", "routes": [
                {"source": "internal", "proxy": "relay"},
                {"source": "npm-cn", "proxy": "@direct"},
                {"source": "@official", "proxy": "@inherit"},
            ]}]}
        self.deadline = time.monotonic() + 20

    def test_probe_uses_real_route_and_auth_and_returns_only_fixed_metrics(self):
        body = b"fixture"
        session = client(200, body)
        pin = hashlib.sha256(body).hexdigest()
        claim = {"network": {}, "fileSeconds": 20, "ecosystem": "npm", "dependencySources": self.policy}
        with patch.object(auto, "https_client", return_value=session) as connect:
            self.assertEqual(probe.verify(claim)["outcome"], "POLICY")  # no failover for probes
            self.policy["groups"][0]["routes"] = self.policy["groups"][0]["routes"][:1]
            self.assertEqual(probe.verify(dict(claim, ecosystem="go"))["outcome"], "POLICY")
            connect.assert_not_called()
            with patch.dict(probe._SAMPLES, npm=(auto.NPM, "/probe.tgz", pin)):
                result = probe.verify(claim)
        self.assertEqual(result["outcome"], "VERIFIED")
        self.assertEqual(result["proxy"], "relay")
        self.assertEqual(result["digest"], pin)
        self.assertNotIn("private-example", str(result))
        self.assertNotIn("example.com", str(result))
        self.assertEqual(session.request.call_args.args[1], "/team/probe.tgz")
        self.assertEqual(session.request.call_args.kwargs["headers"]["Authorization"], "Bearer private-example")
        self.assertEqual(connect.call_args.kwargs["proxy"], "http://proxy.example:8888")
        self.assertEqual(POLICY.get(), {})
        self.assertIsNone(routes.destinations(auto.NPM))
        for status, expected in [(200, "INVALID"), (403, "ACCESS"), (404, "MISSING"), (503, "UNAVAILABLE")]:
            with patch.object(auto, "https_client", return_value=client(status)):
                self.assertEqual(probe.verify(claim)["outcome"], expected)

    def test_worker_probe_supports_fixed_samples_and_nuget_registry_paths_only(self):
        for host, path, _ in probe._SAMPLES.values():
            auto.public_path(host, path)
        self.policy["groups"] = [{"ecosystem": "nuget", "routes": [{"source": "@official", "proxy": "@inherit"}]}]
        claim = {"network": {"dependency": "@direct"}, "fileSeconds": 20, "ecosystem": "nuget",
                 "dependencySources": self.policy}
        host = "https://api.nuget.org"
        registration = {"catalogEntry": host + probe._NUGET_CATALOG, "packageContent": host + probe._NUGET_FILE}
        metadata = {"@id": registration["catalogEntry"], "id": "Newtonsoft.Json", "version": "13.0.3",
                    "packageSize": 2441966, "packageHashAlgorithm": "SHA512",
                    "packageHash": "mbJSvHfRxfX3tR/U6n1WU+mWHXswYc+SB/hkOpx8yZZe68hNZGfymJu0cjsaJEkVzCMqePiU6LdIyogqfIn7kg=="}
        with patch.object(auto, "https_client", side_effect=[client(200, json.dumps(item).encode())
                                                           for item in (registration, metadata)]):
            self.assertEqual(probe.verify(claim)["outcome"], "VERIFIED")
        registration["catalogEntry"] = "https://other.example/catalog"
        with patch.object(auto, "https_client", return_value=client(200, json.dumps(registration).encode())) as connect:
            self.assertEqual(probe.verify(claim)["outcome"], "INVALID")
            connect.assert_called_once()

    def test_nuget_metadata_and_files_have_distinct_cooldowns_even_on_the_same_official_host(self):
        group = {"ecosystem": "nuget", "routes": [{"source": "@official", "proxy": "@direct"},
                                                    {"source": "@official", "proxy": "relay"}]}
        resources = ["/v3/registration5-gz-semver2/demo/1.0.0.json",
                     "/v3-flatcontainer/demo/1.0.0/demo.1.0.0.nupkg",
                     "/v3/catalog0/data/2020.01.01.123/demo.1.0.0.json"]
        responses = [client(503), client(200), client(200), client(200)]
        with routes.bind(dict(self.policy, groups=[group])) as stats, \
                patch.object(auto.http.client, "HTTPSConnection", side_effect=responses) as calls:
            for path in resources:
                auto.fetch("api.nuget.org", path, self.deadline, 30, lambda block: None)
        self.assertEqual([call.args[0] for call in calls.call_args_list],
                         ["api.nuget.org", "proxy.example", "api.nuget.org", "proxy.example"])
        self.assertEqual([(row["ecosystem"], row["proxy"], row["requests"], row["cooling"]) for row in stats],
                         [("nuget", "@direct", 1, True), ("nuget", "relay", 2, False),
                          ("nuget-files", "@direct", 1, False)])

    def test_platform_metadata_authorization_is_never_a_download_source(self):
        metadata = dict(self.record, id="tools", credential=False, ecosystem="tool-npm")
        with patch.dict(os.environ, SPK_DEPENDENCY_REPOSITORIES=json.dumps([metadata, self.record])):
            self.policy["catalog"] = routes.catalog_hash()
            with routes.bind(self.policy):
                pass
            self.policy["groups"][0]["routes"][0]["source"] = "tools"
            with self.assertRaises(routes.DependencyArchiveError), routes.bind(self.policy):
                self.fail("platform-only route entered a Worker lease")

    def test_partial_failure_switches_without_forwarding_bytes_or_auth(self):
        first, second = client(200, b"bad", 9), client(200, b"stable")
        body = bytearray()
        with routes.bind(self.policy), patch.object(auto.http.client, "HTTPSConnection", side_effect=[first, second]) as calls, \
                patch.object(routes, "record_build_output") as logged:
            auto.fetch(auto.NPM, "/pkg/-/pkg-1.tgz", self.deadline, 16, body.extend)
        logged.assert_called_once()
        self.assertIn(b"internal (relay) -> npm-cn (@direct)", logged.call_args.args[0])
        self.assertNotIn(b"private-example", logged.call_args.args[0])
        self.assertNotIn(b"pkg", logged.call_args.args[0])
        self.assertEqual(body, b"stable")
        first.set_tunnel.assert_called_once_with("packages.example.com", 443)
        self.assertEqual(first.request.call_args.args[1], "/team/pkg/-/pkg-1.tgz")
        self.assertEqual(first.request.call_args.kwargs["headers"]["Authorization"], "Bearer private-example")
        self.assertNotIn("Authorization", second.request.call_args.kwargs["headers"])
        self.assertEqual(calls.call_args.args[0], "registry.npmmirror.com")

    @patch("sspks.sources.sspks_resources.time.sleep")
    def test_only_retry_one_failed_file_and_discard_partial_writes(self, sleep):
        stage = auto.Stage(self.root, self.root / "cached", self.deadline)
        responses = [client(200, b'{"ok":true}'), client(200, b'{"broken":', 24),
                     client(503), client(200, b'{"value":12}')]
        with routes.bind(None) as stats, patch.object(auto.http.client, "HTTPSConnection", side_effect=responses):
            self.assertEqual(stage.metadata("pypi.org", "/one"), {"ok": True})
            self.assertEqual(stage.metadata("pypi.org", "/two"), {"value": 12})
        self.assertEqual([s.request.call_args.args[1] for s in responses], ["/one", "/two", "/two", "/two"])
        self.assertEqual([call.args[0] for call in sleep.call_args_list], [1, 2])
        self.assertEqual((stats[0]["requests"], stats[0]["successes"], stats[0]["transient"]), (4, 2, 2))

    @patch("sspks.sources.sspks_resources.time.sleep")
    def test_retry_limit_and_missing_file_are_distinct(self, sleep):
        token = POLICY.set({"maxAttempts": 2})
        self.addCleanup(POLICY.reset, token)
        cache = self.root / "cached"
        output = self.root / "mount"
        output.mkdir()
        stage = auto.Stage(output, cache, self.deadline)
        pin = auto.Blob("file", auto.NPM, "/file", hashlib.sha256(b"ok").hexdigest())
        with routes.bind(None), patch.object(auto.http.client, "HTTPSConnection",
                                             side_effect=[client(429), client(503), client(200)]) as calls:
            with self.assertRaises(auto.DependencyFetchUnavailable):
                stage.materialize(pin)
            self.assertEqual(calls.call_count, 2)
            sleep.assert_called_once_with(1)
        sleep.reset_mock()
        with routes.bind(self.policy), patch.object(auto.http.client, "HTTPSConnection",
                                                    side_effect=[client(404) for _ in range(3)]) as calls:
            with self.assertRaises(auto.DependencyNotFound) as fault:
                stage.materialize(pin)
            self.assertNotIsInstance(fault.exception, auto.DependencyFetchUnavailable)
            self.assertEqual(calls.call_count, 3)
            sleep.assert_not_called()
        self.assertFalse(list(cache.iterdir()))
        self.assertFalse(list(output.iterdir()))

    @patch("sspks.sources.sspks_resources.time.sleep")
    def test_tls_interruption_reconnects_with_verification(self, sleep):
        for error in (auto.ssl.SSLEOFError(), auto.ssl.SSLZeroReturnError()):
            broken = MagicMock()
            broken.request.side_effect = error
            stage = auto.Stage(self.root, self.root / "cached", self.deadline)
            with routes.bind(None), patch.object(auto.http.client, "HTTPSConnection",
                                                side_effect=[broken, client(200, b'{}')]) as calls:
                self.assertEqual(stage.metadata("pypi.org", "/info"), {})
                self.assertEqual(calls.call_count, 2)
                for call in calls.call_args_list:
                    context = call.kwargs["context"]
                    self.assertTrue(context.check_hostname)
                    self.assertEqual(context.verify_mode, auto.ssl.CERT_REQUIRED)
            broken.close.assert_called_once()
            sleep.assert_called_once_with(1)
            sleep.reset_mock()

    @patch("sspks.sources.sspks_resources.time.sleep")
    def test_denied_proxy_or_bad_tls_never_retries_or_uses_another_route(self, sleep):
        for error in (auto.ssl.SSLCertVerificationError("rejected"), auto.ssl.SSLError("negotiation error"),
                      OSError("Tunnel connection failed: 407 denied")):
            session = MagicMock()
            session.request.side_effect = error
            with routes.bind(self.policy), patch.object(auto.http.client, "HTTPSConnection",
                                                        return_value=session) as calls:
                stage = auto.Stage(self.root, self.root / "cached", self.deadline)
                with self.assertRaises(auto.DependencyAccessError):
                    stage.metadata(auto.NPM, "/sample")
                self.assertEqual(calls.call_count, 1)
                sleep.assert_not_called()

    @patch("sspks.sources.sspks_resources.time.sleep")
    def test_missing_mirror_is_not_retried_when_other_source_is_temporarily_unavailable(self, sleep):
        responses = [client(503), client(404), client(404), client(200, b"{}")]
        stage = auto.Stage(self.root, self.root / "cached", self.deadline)
        with routes.bind(self.policy), patch.object(auto.http.client, "HTTPSConnection", side_effect=responses) as calls:
            self.assertEqual(stage.metadata(auto.NPM, "/entry"), {})
        sleep.assert_called_once_with(1)
        self.assertEqual([call.args[0] for call in calls.call_args_list],
                         ["proxy.example", "registry.npmmirror.com", auto.NPM, "proxy.example"])

    @patch("sspks.sources.sspks_resources.time.sleep")
    def test_independent_maven_digest_starts_over_after_a_partial_download(self, sleep):
        responses = [client(200, b"partial", 20), client(200), client(200)]
        stage = auto.Stage(self.root, self.root / "cached", self.deadline)
        with routes.bind(None), patch.object(auto.http.client, "HTTPSConnection", side_effect=responses) as calls:
            self.assertEqual(stage.maven_file("org/example/lib/1.0/lib-1.0.jar").read_bytes(), b"ok")
        sleep.assert_called_once_with(1)
        self.assertEqual([call.args[0] for call in calls.call_args_list],
                         [auto.CENTRAL_MIRROR, auto.CENTRAL_MIRROR, auto.CENTRAL])

    def test_redirect_or_denied_never_retries(self):
        for code in (301, 307, 401, 403):
            with self.subTest(code=code), routes.bind(self.policy), patch.object(
                    auto.http.client, "HTTPSConnection", return_value=client(code)) as calls:
                with self.assertRaises(auto.DependencyArchiveError):
                    auto.fetch(auto.NPM, "/pkg", self.deadline, 16, self.fail)
                self.assertEqual(calls.call_count, 1)

    def test_unknown_or_mismatched_deployment_cannot_be_used(self):
        for policy in (dict(self.policy, catalog="0" * 64), dict(self.policy, groups=[
                {"ecosystem":"npm", "routes":[{"source":"go-cn", "proxy":"@direct"}]}])):
            with self.assertRaises(auto.DependencyArchiveError):
                with routes.bind(policy):
                    self.fail("invalid route")

    def test_private_credentials_are_checked_locally_no_permission_fallback(self):
        self.authorization.chmod(0o644)
        with routes.bind(self.policy), patch.object(auto.http.client, "HTTPSConnection") as calls:
            with self.assertRaises(auto.DependencyArchiveError) as fault:
                auto.fetch(auto.NPM, "/pkg", self.deadline, 16, self.fail)
            self.assertNotIn("private-example", str(fault.exception))
            calls.assert_not_called()

    def test_pinned_tarball_from_private_registry_only_reuses_same_scope(self):
        url = self.record["base"] + "/@team/tool/-/tool-1.0.0.tgz"
        package = b"locked contents"
        sri = "sha512-" + base64.b64encode(hashlib.sha512(package).digest()).decode()
        lock = json.dumps({"lockfileVersion": 3, "packages": {
            "": {}, "node_modules/@team/tool": {"resolved": url, "integrity": sri}}})
        with routes.bind(self.policy):
            with self.assertRaises(auto.DependencyArchiveError):
                auto.npm_tarball(url)
        self.policy["groups"][0]["routes"] = [{"source": "internal", "proxy": "@direct"}]
        output = self.root / "first"
        output.mkdir()
        with routes.bind(self.policy), patch.object(auto.http.client, "HTTPSConnection",
                                                   return_value=client(200, package)) as calls:
            for invalid in (url.replace("team/", "other/"), url.replace("@team", "../other"),
                            url.replace("packages", "attacker"), url.replace("https", "http")):
                with self.assertRaises(auto.DependencyArchiveError):
                    auto.npm_tarball(invalid)
            stage = auto.Stage(output, self.root / "cached", self.deadline)
            auto.npm_lock(stage, lock)
            stage.finish("npm")
            self.assertEqual(calls.call_args.args[0], "packages.example.com")
            self.assertEqual(calls.return_value.request.call_args.args[1], "/team/@team/tool/-/tool-1.0.0.tgz")
            self.assertEqual((output / next(iter(stage.plan))).read_bytes(), package)
            scope = routes.cache_scope()
        self.assertEqual(routes.cache_scope(), "")
        with routes.bind(dict(self.policy, revision=3)):
            self.assertNotEqual(routes.cache_scope(), scope)
        with self.assertRaises(auto.DependencyArchiveError):
            auto.npm_tarball(url)

    def test_checksum_failure_never_switches_or_populates_cache(self):
        cache = self.root / "cached"
        with routes.bind(self.policy), patch.object(auto.http.client, "HTTPSConnection",
                                                   return_value=client(200, b"untrusted")) as calls:
            stage = auto.Stage(self.root, cache, self.deadline)
            with self.assertRaisesRegex(auto.DependencyArchiveError, "checksum"):
                stage.materialize(auto.Blob("tool", auto.NPM, "/tool/-/tool-1.tgz", "0" * 64))
            self.assertEqual(calls.call_count, 1)
            self.assertEqual(list(cache.iterdir()), [])

    def test_size_mismatch_is_terminal_even_when_same_digest_already_cached(self):
        output = self.root / "mount"
        output.mkdir()
        digest = hashlib.sha256(b"ok").hexdigest()
        cache = self.root / "cached"
        stage = auto.Stage(output, cache, self.deadline)
        wrong = auto.Blob("test", auto.NPM, "/tool/-/tool-1.tgz", digest, size=3)
        with routes.bind(self.policy), patch.object(auto.http.client, "HTTPSConnection",
                                                   side_effect=[client(200), client(200)]) as calls:
            with self.assertRaises(auto.DependencyIntegrityError):
                stage.materialize(wrong)
            self.assertFalse(list(cache.iterdir()))
            stage.materialize(auto.Blob("test", auto.NPM, "/tool/-/tool-1.tgz", digest, size=2))
            with self.assertRaises(auto.DependencyIntegrityError):
                stage.materialize(wrong)
            self.assertEqual(calls.call_count, 2)

    def test_maven_strips_prefix_and_requires_independent_hosts(self):
        self.policy["groups"] = [{"ecosystem": "maven", "routes": [{"source": "maven-cn", "proxy": "@direct"}]}]
        with routes.bind(self.policy):
            target = routes.destinations(auto.CENTRAL)[0]
            self.assertEqual(target.address("/maven2/releases/p.jar"),
                             ("maven.aliyun.com", "/repository/central/releases/p.jar"))
            self.assertIsNone(routes.destinations(auto.CENTRAL_MIRROR))
        wrong = dict(self.record, id="shared", ecosystem="maven-check", base="https://maven.aliyun.com/check")
        os.environ["SPK_DEPENDENCY_REPOSITORIES"] = json.dumps([wrong])
        self.policy["catalog"] = routes.catalog_hash()
        self.policy["groups"].append({"ecosystem": "maven-check", "routes": [{"source":"shared","proxy":"@direct"}]})
        with self.assertRaises(auto.DependencyArchiveError):
            with routes.bind(self.policy):
                self.fail("Maven verifier shares the same host")

    def test_default_proxy_inheritance_and_supported_catalog(self):
        catalog = json.loads(routes._CONFIG.read_bytes())
        self.assertEqual({item["origin"] for item in routes.ecosystems_for(catalog).values()}, auto.PUBLIC)
        token = POLICY.set({"network": {"dependency": "relay"}})
        try:
            with routes.bind(self.policy):
                choices = routes.destinations(auto.NPM)
                self.assertEqual([item.proxy_url() for item in choices],
                                 ["http://proxy.example:8888", "", "http://proxy.example:8888"])
        finally:
            POLICY.reset(token)

    def test_certificate_failure_and_encoded_parent_do_not_switch(self):
        broken = MagicMock()
        broken.request.side_effect = auto.ssl.SSLCertVerificationError("rejected")
        with routes.bind(self.policy), patch.object(auto.http.client, "HTTPSConnection", return_value=broken) as calls:
            with self.assertRaises(auto.DependencyArchiveError):
                auto.fetch(auto.NPM, "/@a%2F..%2Fother", self.deadline, 16, self.fail)
            calls.assert_not_called()
            with self.assertRaisesRegex(auto.DependencyArchiveError, "Certificate"):
                auto.fetch(auto.NPM, "/pkg", self.deadline, 16, self.fail)
            self.assertEqual(calls.call_count, 1)

    def test_transient_failure_cools_one_route_and_probes_again_in_same_lease(self):
        sequence = [client(503), client(200), client(200), client(200)]
        with patch.object(auto.http.client, "HTTPSConnection", side_effect=sequence) as calls, \
                patch.object(routes, "_now", return_value=100) as clock, routes.bind(self.policy) as stats:
            for path in ("/one", "/two"):
                auto.fetch(auto.NPM, path, self.deadline, 16, bytearray().extend)
            self.assertEqual([c.args[0] for c in calls.call_args_list],
                             ["proxy.example", "registry.npmmirror.com", "registry.npmmirror.com"])
            clock.return_value = 130
            auto.fetch(auto.NPM, "/probe", self.deadline, 16, bytearray().extend)
            self.assertEqual(calls.call_args.args[0], "proxy.example")
        self.assertEqual(stats, [
            {"origin": auto.NPM, "source": "internal", "proxy": "relay", "requests": 2, "successes": 1,
             "transient": 1, "bytes": 2, "elapsedMillis": 0, "cooling": False},
            {"origin": auto.NPM, "source": "npm-cn", "proxy": "@direct", "requests": 2, "successes": 2,
             "transient": 0, "bytes": 4, "elapsedMillis": 0, "cooling": False}])

    def test_missing_is_per_file_and_another_lease_starts_fresh(self):
        with patch.object(auto.http.client, "HTTPSConnection", side_effect=[
                client(404), client(200), client(429), client(200), client(200)]) as calls:
            with routes.bind(self.policy) as stats:
                for path in ("/one", "/two"):
                    auto.fetch(auto.NPM, path, self.deadline, 16, bytearray().extend)
            self.assertEqual(stats[0]["requests"], 2)
            self.assertEqual(stats[0]["transient"], 1)
            self.assertTrue(stats[0]["cooling"])
            with routes.bind(self.policy):
                auto.fetch(auto.NPM, "/three", self.deadline, 16, bytearray().extend)
            self.assertEqual(calls.call_args.args[0], "proxy.example")

    def test_default_lease_stats_capture_inherited_proxy_even_on_failure(self):
        token = POLICY.set({"network": {"dependency": "relay"}})
        try:
            with self.assertRaises(auto.DependencyArchiveError), routes.bind(None) as stats, \
                    patch.object(auto.http.client, "HTTPSConnection", return_value=client(403)):
                auto.fetch(auto.NPM, "/never-log-this", self.deadline, 16, self.fail)
        finally:
            POLICY.reset(token)
        self.assertEqual(stats[0]["source"], "@official")
        self.assertEqual(stats[0]["proxy"], "relay")
        self.assertEqual(stats[0]["successes"], 0)
        self.assertNotIn("never-log-this", json.dumps(stats))

    def selected_private(self, ecosystem):
        base = "https://packages.example.com:8443/repos/private"
        record = dict(self.record, ecosystem=ecosystem, base=base, credential=False)
        os.environ["SPK_DEPENDENCY_REPOSITORIES"] = json.dumps([record])
        self.policy.update(catalog=routes.catalog_hash(), groups=[{"ecosystem": ecosystem, "routes": [
            {"source": "@official", "proxy": "@direct"}, {"source": "internal", "proxy": "relay"},
            {"source": "internal", "proxy": "@direct"}]}])
        return base

    def test_wheel_link_requires_selected_file_repository_and_only_retries_its_proxies(self):
        base = self.selected_private("python")
        path = "/packages/ab/cd/" + "a" * 60 + "/demo-1.0.0-py3-none-any.whl"
        digest = hashlib.sha256(b"ok").hexdigest()
        stage = auto.Stage(self.root, self.root / "cached", self.deadline)
        first, second = client(503), client(200)
        with routes.bind(self.policy), patch.object(auto.http.client, "HTTPSConnection",
                                                   side_effect=[first, second]) as calls:
            for wrong in (base + "x", base.replace(":8443", ""), base + "/..", "https://other.example"):
                with self.assertRaises(auto.DependencyArchiveError):
                    auto.wheel_blob(stage, "demo", "1.0.0", wrong + path, digest, 2, "x86_64")
            stage.materialize(auto.wheel_blob(stage, "demo", "1.0.0", base + path, digest, 2, "x86_64"))
            self.assertEqual([c.args[0] for c in calls.call_args_list],
                             ["proxy.example", "packages.example.com:8443"])
            first.set_tunnel.assert_called_once_with("packages.example.com", 8443)
            self.assertEqual(second.request.call_args.args[1], "/repos/private" + path)
        with self.assertRaises(auto.DependencyArchiveError):
            auto.wheel_blob(stage, "demo", "1.0.0", base + path, digest, 2, "x86_64")

    def test_nuget_private_catalog_and_package_preserve_path_and_verified_identity(self):
        base = self.selected_private("nuget")
        catalog = "/v3/catalog0/data/2023.11.14.13.49.43/demo.1.0.0.json"
        source = "/v3-flatcontainer/demo/1.0.0/demo.1.0.0.nupkg"
        digest = base64.b64encode(hashlib.sha512(b"ok").digest()).decode()
        lock = json.dumps({"version": 1, "dependencies": {"net8.0": {
            "Demo": {"type": "Direct", "resolved": "1.0.0", "contentHash": digest}}}})
        registration = json.dumps({"catalogEntry": base + catalog, "packageContent": base + source}).encode()
        record = {"@id": base + catalog, "id": "Demo", "version": "1.0.0", "packageHashAlgorithm": "SHA512",
                  "packageHash": digest, "packageSize": 2}
        stage = auto.Stage(self.root, self.root / "cached", self.deadline)
        sessions = [client(404), client(200, registration), client(200, json.dumps(record).encode()), client(200)]
        with routes.bind(self.policy), patch.object(auto.http.client, "HTTPSConnection", side_effect=sessions):
            auto.nuget_lock(stage, lock)
            stage.finish("dotnet")
            for session, path in zip(sessions[-2:], [catalog, source]):
                self.assertEqual(session.request.call_args.args[1], "/repos/private" + path)
            self.assertEqual((self.root / "nuget/demo.1.0.0.nupkg").read_bytes(), b"ok")
        record["@id"] = "https://other.example" + catalog
        with routes.bind(self.policy), patch.object(auto.http.client, "HTTPSConnection", side_effect=[
                client(200, registration), client(200, json.dumps(record).encode())]):
            with self.assertRaisesRegex(auto.DependencyArchiveError, "identity"):
                auto.nuget_lock(stage, lock)

    def test_repeated_probe_failures_back_off_one_proxy_only_and_reset_after_recovery(self):
        self.policy["groups"][0]["routes"] = [{"source": "internal", "proxy": proxy}
                                               for proxy in ("relay", "@direct")]
        sequence = [client(status) for status in [503, 200, 502, 200, 200, 200, 500, 200, 200]]
        with patch.object(auto.http.client, "HTTPSConnection", side_effect=sequence) as calls, \
                patch.object(routes, "_now") as clock, routes.bind(self.policy) as stats:
            for when in (0, 30, 89, 90, 95, 125):
                clock.return_value = when
                auto.fetch(auto.NPM, "/item", self.deadline, 16, bytearray().extend)
        relay, local = "proxy.example", "packages.example.com"
        self.assertEqual([c.args[0] for c in calls.call_args_list],
                         [relay, local, relay, local, local, relay, relay, local, relay])
        self.assertEqual([(entry["proxy"], entry["transient"], entry["successes"]) for entry in stats],
                         [("relay", 3, 2), ("@direct", 0, 4)])

    def test_official_proxy_failure_does_not_cool_other_ecosystems_or_duplicate_effective_routes(self):
        token = POLICY.set({"network": {"dependency": "relay"}})
        self.addCleanup(POLICY.reset, token)
        self.policy["groups"] = [{"ecosystem": key, "routes": [
            {"source": "@official", "proxy": proxy} for proxy in ("@inherit", "relay", "@direct")]}
            for key in ("python", "pypi")]
        with patch.object(auto.http.client, "HTTPSConnection", side_effect=[
                client(504), client(200), client(200), client(200)]) as calls, routes.bind(self.policy) as stats:
            for origin in ("pypi.org", auto.WHEELS, "pypi.org"):
                auto.fetch(origin, "/item", self.deadline, 16, bytearray().extend)
        self.assertEqual([c.args[0] for c in calls.call_args_list],
                         ["proxy.example", "pypi.org", "proxy.example", "pypi.org"])
        self.assertEqual([(e["origin"], e["proxy"], e["cooling"]) for e in stats],
                         [("pypi.org", "relay", True), ("pypi.org", "@direct", False),
                          (auto.WHEELS, "relay", False)])

    def test_no_private_link_is_rerouted_to_another_base_if_all_matching_endpoints_fail(self):
        base = self.selected_private("python")
        path = "/packages/ab/cd/" + "a" * 60 + "/demo-1.0.0-py3-none-any.whl"
        with routes.bind(self.policy), patch.object(auto.http.client, "HTTPSConnection",
                                                   side_effect=[client(503), client(503)]) as calls:
            with self.assertRaises(auto.DependencyFetchUnavailable):
                auto.fetch(auto.WHEELS, path, self.deadline, 16, self.fail, base=base)
            with self.assertRaises(auto.DependencyArchiveError):
                auto.fetch(auto.WHEELS, path, self.deadline, 16, self.fail, base=base + "/unknown")
        self.assertEqual(calls.call_count, 2)

    def test_pypi_metadata_and_wheel_routes_require_separate_authorization(self):
        base = self.selected_private("python")
        metadata = dict(self.record, id="json", ecosystem="pypi", base=base, credential=False)
        os.environ["SPK_DEPENDENCY_REPOSITORIES"] = json.dumps(
            json.loads(os.environ["SPK_DEPENDENCY_REPOSITORIES"]) + [metadata])
        self.policy.update(catalog=routes.catalog_hash())
        self.policy["groups"].append({"ecosystem": "pypi", "routes": [{"source": "json", "proxy": "@direct"}]})
        path = "/packages/ab/cd/" + "a" * 60 + "/demo-1.0.0-py3-none-any.whl"
        digest = hashlib.sha256(b"ok").hexdigest()
        lock = "demo==1.0.0 --hash=sha256:" + digest
        data = json.dumps({"urls": [{"url": base + path, "digests": {"sha256": digest}, "size": 2,
                                     "packagetype": "bdist_wheel"}]}).encode()
        stage = auto.Stage(self.root, self.root / "cached", self.deadline)
        first, second = client(200, data), client(200)
        with routes.bind(self.policy) as stats, patch.object(auto.http.client, "HTTPSConnection",
                                                             side_effect=[first, second]):
            auto.python_lock(stage, "requirements.txt", lock, "x86_64")
            stage.finish("pip")
        self.assertEqual(first.request.call_args.args[1], "/repos/private/pypi/demo/1.0.0/json")
        self.assertEqual(second.request.call_args.args[1], "/repos/private" + path)
        self.assertEqual([entry["source"] for entry in stats], ["json", "internal"])
        self.policy["groups"].pop(0)
        with routes.bind(self.policy), patch.object(auto.http.client, "HTTPSConnection",
                                                   return_value=client(200, data)) as calls:
            with self.assertRaisesRegex(auto.DependencyArchiveError, "PyPI"):
                auto.python_lock(stage, "requirements.txt", lock, "x86_64")
        self.assertEqual(calls.call_count, 1)

    def test_authenticated_bootstrap_must_reauthorize_on_next_attempt(self):
        os.environ["SPK_DEPENDENCY_REPOSITORIES"] = json.dumps([dict(self.record, ecosystem="python")])
        self.policy.update(catalog=routes.catalog_hash(), groups=[{"ecosystem": "python", "routes": [
            {"source": "internal", "proxy": "@direct"}]}])
        path = "/packages/ab/cd/" + "a" * 60 + "/helper-1.0-py3-none-any.whl"
        metadata = json.dumps({"info": {"name": "helper", "version": "1.0"}, "urls": [{
            "packagetype": "bdist_wheel", "url": "https://" + auto.WHEELS + path,
            "size": 2, "digests": {"sha256": hashlib.sha256(b"ok").hexdigest()}}]}).encode()
        workspace = self.root / "attempt"
        workspace.mkdir()
        env = {"SPK_WORKER_CACHE_SCOPE": "project", "SPK_WORKER_TARGET_PLATFORM": "linux/amd64"}

        def prepare(index):
            with routes.bind(self.policy):
                return auto.stage_python_wheels(workspace, index, {"executor": "buildkit-shell"}, "a"*40,
                                                env, self.deadline, workspace / "test.log",
                                                requirements=["helper==1.0"], python_version="3.12")

        requests = [client(200, metadata), client(200), client(200, metadata), client(403)]
        with patch.object(auto.http.client, "HTTPSConnection", side_effect=requests):
            self.assertTrue((prepare(1) / "helper-1.0-py3-none-any.whl").exists())
            with self.assertRaises(auto.DependencyAccessError):
                prepare(2)
        self.assertFalse((workspace / "stage-2-dependencies").exists())
        self.assertNotIn("Authorization", requests[0].request.call_args.kwargs["headers"])
        self.assertNotIn("private-example", (workspace / "test.log").read_text())

    def test_timing_counts_failed_transfers_but_not_bytes_from_incomplete_bodies(self):
        first, second = client(200, b"bad", 4), client(200, b"good")
        with patch.object(routes, "_now", return_value=1) as clock, \
                patch.object(auto.http.client, "HTTPSConnection", side_effect=[first, second]), \
                routes.bind(self.policy) as stats:
            first.request.side_effect = lambda *a, **kw: setattr(clock, "return_value", 1.25)
            second.request.side_effect = lambda *a, **kw: setattr(clock, "return_value", 1.75)
            auto.fetch(auto.NPM, "/pkg", self.deadline, 16, bytearray().extend)
        self.assertEqual([(rec["elapsedMillis"], rec["bytes"]) for rec in stats], [(250, 0), (500, 4)])
        self.assertNotIn("packages.example", json.dumps(stats))
        self.assertNotIn("private-example", json.dumps(stats))
