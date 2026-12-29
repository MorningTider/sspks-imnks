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
        self.assertEqual({item["origin"] for item in catalog["ecosystems"]}, auto.PUBLIC)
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
