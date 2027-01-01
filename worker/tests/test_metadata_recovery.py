"""Public mirrors can serve valid HTTP responses with unusable Node metadata."""
import base64
import hashlib
import json
import os
from pathlib import Path
import tempfile
import time
import unittest
from unittest.mock import patch

from sspks.build import sspks_auto_dependencies as auto, sspks_dependency_routes as routes
from sspks.build.sspks_npm import runtime_lock
from sspks.runtime.sspks_core import BuildLeaseRevoked, DependencyArchiveError
from tests.test_dependency_routes import client


VERSION = "1.2.0"
SRI = "sha512-" + base64.b64encode(hashlib.sha512(b"archive").digest()).decode()
PRIMARY = "https://first.example/team/npm"
SECOND = "https://second.example/mirror"
ORIGIN = "https://" + auto.NPM


def record(name, base=ORIGIN, digest=SRI):
    path = f"/{name}/-/{name.split('/')[-1]}-{VERSION}.tgz"
    return dict(name=name, version=VERSION, dist=dict(integrity=digest, tarball=base+path))


def index(name, base=ORIGIN, digest=SRI, dates=True):
    return dict(name=name, versions={VERSION: record(name, base, digest)},
                time={VERSION:"2026-01-01T00:00:00.000Z"} if dates else {})


def response(data):
    return client(200, json.dumps(data).encode())


class MetadataRecoveryTest(unittest.TestCase):
    def setUp(self):
        tmp = tempfile.TemporaryDirectory()
        self.addCleanup(tmp.cleanup)
        self.root = Path(tmp.name)
        self.stage = auto.Stage(self.root, self.root / "cache", time.monotonic()+30)
        self.mirrors = [dict(id=key, kind="DOMESTIC", base=url, ecosystem="npm", credential=False)
                        for key, url in (("a", PRIMARY), ("b", SECOND))]
        self.env = patch.dict(os.environ, SPK_DEPENDENCY_REPOSITORIES=json.dumps(self.mirrors))
        self.env.start()
        self.addCleanup(self.env.stop)

    def policy(self, *ids):
        return dict(revision=1, catalog=routes.catalog_hash(), groups=[
            dict(ecosystem="npm", routes=[dict(source=i, proxy="@direct") for i in ids])])

    def project(self, name, lock=None):
        manifest = dict(name="consumer", version="2.0.0", files=["lib"], dependencies={name:"^1.0.0"})
        return runtime_lock(self.stage, manifest, lock, "")["packages"]["node_modules/"+name]

    def test_runtime_retries_only_metadata_then_keeps_the_original_file_route(self):
        name = "@scope/item"
        samples = [index(name, PRIMARY), index(name, ""), index(name), index("other")]
        replies = [response(doc) for doc in samples] + [client(200, b"archive")]
        with routes.bind(self.policy("a","b","@official")) as stats, patch.object(
                auto, "https_client", side_effect=replies) as connect, patch.object(routes, "record_build_output") as logged:
            self.assertEqual(self.project(name)["resolved"], record(name)["dist"]["tarball"])
            self.assertEqual(self.project("other")["integrity"], SRI)
            self.stage.materialize(auto.Blob("copied", auto.NPM, "/other/-/other-1.2.0.tgz",
                                            hashlib.sha512(b"archive").hexdigest(), "sha512"))
            self.assertEqual([c.args[0] for c in connect.call_args_list],
                             ["first.example","second.example",auto.NPM,auto.NPM,"first.example"])
            self.assertIn("[dependency-repair]", str(logged.call_args_list))
            self.assertIn("[dependency-retry]", str(logged.call_args_list))
            self.assertNotIn("scope", str(logged.call_args_list))
        self.assertEqual([r["successes"] for r in stats], [1,0,2])
        with routes.bind(self.policy("a","b","@official")), patch.object(auto, "https_client", return_value=response(index("fresh"))) as c:
            self.project("fresh")
            self.assertEqual(c.call_args.args[0], "first.example")

    def test_pnpm_recovers_missing_release_and_time_and_checks_all_digests_first(self):
        selected = {VERSION:(SRI, "/unused")}
        replies = [response(dict(name="lib",versions={},time={})),response(index("lib", dates=False)),response(index("lib"))]
        with routes.bind(self.policy("a","b","@official")), patch.object(auto,"https_client",side_effect=replies) as c:
            result = self.stage.pnpm_metadata("lib", selected)
            self.assertEqual(result["versions"][VERSION]["dist"]["integrity"], SRI)
            self.assertEqual(c.call_count, 3)
        bad = index("lib", PRIMARY, "sha512-wrong", dates=False)
        with routes.bind(self.policy("a","@official")), patch.object(auto,"https_client",return_value=response(bad)) as c:
            with self.assertRaises(DependencyArchiveError):
                self.stage.pnpm_metadata("lib", {"0.1.0":(SRI, "/absent"), **selected})
            self.assertEqual(c.call_count, 1)

    def test_untrusted_origin_identity_and_integrity_never_fall_back(self):
        wrong = index("lib",PRIMARY)
        wrong["versions"][VERSION]["name"] = "other"
        for doc in (index("lib","https://unlisted.example"),index("lib",PRIMARY+"/extra"),wrong,
                    index("lib",PRIMARY,"sha512-YWJj")):
            with self.subTest(doc=doc), routes.bind(self.policy("a","@official")), patch.object(
                    auto,"https_client",return_value=response(doc)) as c:
                with self.assertRaises(DependencyArchiveError):
                    self.project("lib")
                self.assertEqual(c.call_count, 1)

    def test_no_hidden_official_fallback_or_anonymous_private_recovery(self):
        with routes.bind(self.policy("a","b")), patch.object(auto,"https_client",side_effect=[
                response(index("lib",PRIMARY)),response(index("lib",SECOND))]) as c:
            with self.assertRaises(DependencyArchiveError):
                self.project("lib")
            self.assertEqual(c.call_count, 2)
        self.mirrors[0]["kind"]="PRIVATE"
        with patch.dict(os.environ,SPK_DEPENDENCY_REPOSITORIES=json.dumps(self.mirrors)), \
                routes.bind(self.policy("a","@official")), patch.object(auto,"https_client",return_value=response(index("lib",PRIMARY))) as c:
            with self.assertRaises(DependencyArchiveError):
                self.project("lib")
            self.assertEqual(c.call_count, 1)


    def test_cancelled_lease_or_exhausted_budget_does_not_contact_backup(self):
        from threading import Event
        from sspks.runtime.sspks_core import BUILD_CANCELLED

        rejected = index("demo", PRIMARY)
        for stop in (False, True):
            event = Event()
            token = BUILD_CANCELLED.set(event)
            self.addCleanup(BUILD_CANCELLED.reset, token)
            self.stage.left = auto.MAX_TOTAL if stop else len(json.dumps(rejected).encode())
            with routes.bind(self.policy("a", "@official")), patch.object(
                    routes, "note_retry", side_effect=lambda *args: event.set() if stop else None), patch.object(
                    auto, "https_client", return_value=response(rejected)) as c:
                with self.assertRaises(BuildLeaseRevoked if stop else DependencyArchiveError):
                    self.project("demo")
                self.assertEqual(c.call_count, 1)

    def test_single_base_multiple_proxies_and_mirror_only_frozen_pnpm(self):
        policy = self.policy("a", "a")
        policy["groups"][0]["routes"][1]["proxy"] = "@inherit"
        with routes.bind(policy), patch.object(auto, "https_client", return_value=response(index("lib", PRIMARY))):
            self.assertEqual(self.project("lib")["resolved"], record("lib", PRIMARY)["dist"]["tarball"])
        with routes.bind(self.policy("a", "b")), patch.object(
                auto, "https_client", return_value=response(index("dep", PRIMARY))) as c:
            auto.pnpm_lock(self.stage, "lockfileVersion: '9.0'\npackages:\n  dep@1.2.0:\n    resolution: {integrity: " + SRI + "}\n")
            self.assertNotIn(PRIMARY, self.stage.generated["registry.json"])
            self.assertEqual(c.call_count, 1)

    def test_frozen_lock_preserves_domestic_priority_without_following_index_urls(self):
        lock = "lockfileVersion: '9.0'\npackages:\n  dep@1.2.0:\n    resolution: {integrity: " + SRI + "}\n"
        for origin, ok in ((PRIMARY, True), ("https://unlisted.example", False)):
            with self.subTest(origin=origin), routes.bind(self.policy("a", "b", "@official")), patch.object(
                    auto, "https_client", return_value=response(index("dep", origin))) as client:
                if ok:
                    auto.pnpm_lock(self.stage, lock)
                    self.assertNotIn(PRIMARY, self.stage.generated["registry.json"])
                    self.assertIn("/dep/-/dep-1.2.0.tgz", self.stage.generated["registry.json"])
                else:
                    with self.assertRaises(DependencyArchiveError):
                        auto.pnpm_lock(self.stage, lock)
                self.assertEqual(client.call_count, 1)

    def test_missing_date_cannot_mask_mismatched_identity(self):
        doc = index("lib", PRIMARY, dates=False)
        doc["versions"][VERSION]["name"] = "wrong"
        project = dict(name="test", version=VERSION, files=["bin"], dependencies={"lib":"^1.0.0"})
        with routes.bind(self.policy("a", "@official")), patch.object(auto, "https_client", return_value=response(doc)) as c:
            with self.assertRaises(DependencyArchiveError):
                runtime_lock(self.stage, project, None, "min-release-age=2")
            self.assertEqual(c.call_count, 1)

    def test_exact_metadata_never_overrides_a_pin_and_lock_is_unchanged(self):
        for digest in (SRI, "sha512-" + base64.b64encode(hashlib.sha512(b"wrong").digest()).decode()):
            item = dict(version=VERSION, integrity=digest)
            lock = dict(lockfileVersion=3, packages={"":{"dependencies":{"leaf":"^1.0.0"}}, "node_modules/leaf":item})
            with routes.bind(self.policy("a", "@official")), patch.object(auto, "https_client", side_effect=[
                    response(record("leaf", PRIMARY)), response(record("leaf"))]) as c:
                if digest == SRI:
                    self.assertEqual(self.project("leaf", lock)["resolved"], record("leaf")["dist"]["tarball"])
                    self.assertEqual(c.call_count, 2)
                else:
                    with self.assertRaises(DependencyArchiveError):
                        self.project("leaf", lock)
                    self.assertEqual(c.call_count, 1)
                self.assertNotIn("resolved", item)

    def test_pnpm_rewrite_rechecks_with_fresh_stream_and_honors_terminal_errors(self):
        selected = {VERSION:(SRI, "/unused")}
        samples = [index("dep", PRIMARY), index("dep", SECOND), index("dep")]
        with routes.bind(self.policy("a", "b", "@official")), patch.object(
                auto, "https_client", side_effect=[response(doc) for doc in samples]) as c:
            result = self.stage.pnpm_metadata("dep", selected)
            self.assertEqual(result["versions"][VERSION]["dist"]["tarball"], record("dep")["dist"]["tarball"])
            self.assertEqual(c.call_count, 3)
            self.assertEqual(len(routes.repair_summary()), 2)
        for status in (301, 401, 403, 407):
            with routes.bind(self.policy("a", "@official")), patch.object(auto, "https_client", return_value=client(status)) as c:
                with self.assertRaises(DependencyArchiveError):
                    self.stage.pnpm_metadata("dep", selected)
                self.assertEqual(c.call_count, 1)
