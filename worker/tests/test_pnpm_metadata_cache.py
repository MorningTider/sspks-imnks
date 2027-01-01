"""Use synthetic public package indexes and fresh attempt directories for every build."""
import base64
from concurrent.futures import ThreadPoolExecutor
import hashlib
import json
import os
from pathlib import Path
import tempfile
import time
import unittest
from unittest.mock import patch

from sspks.build import sspks_auto_dependencies as auto, sspks_dependency_routes as routes


def sri(body):
    return "sha512-" + base64.b64encode(hashlib.sha512(body).digest()).decode()


class PnpmMetadataCacheTest(unittest.TestCase):
    def setUp(self):
        temporary = tempfile.TemporaryDirectory()
        self.addCleanup(temporary.cleanup)
        self.root = Path(temporary.name).resolve()
        self.cache = self.root / "auto-dependencies"
        self.requests = []
        self.logs = []
        self.files = {}
        self.register("one", "1.0.0")
        self.register("@team/second", "2.0.0")
        for mock in (patch.object(auto, "fetch", self.fetch), patch.object(auto, "managed", return_value=True),
                     patch.object(auto, "resource_cache_root", return_value=self.root),
                     patch.object(auto, "dependency_log", side_effect=lambda _, line: self.logs.append(line)),
                     patch.object(auto, "read_lock", side_effect=lambda *args: self.lock)):
            mock.start()
            self.addCleanup(mock.stop)

    def register(self, name, version):
        key = "/" + name.replace("/", "%2F")
        tar = f"/{name}/-/{name.split('/')[-1]}-{version}.tgz"
        self.files[tar] = (name + version).encode()
        index = self.files.setdefault(key, {"name": name, "versions": {}, "time": {}, "private": "unused"})
        index["time"][version] = "2023-07-06T22:01:03.000Z"
        index["versions"][version] = {"dist": {"integrity": sri(self.files[tar]), "tarball": "https://not-saved.example/"}}
        self.lock = "lockfileVersion: '9.0'\npackages:\n" + "".join(
            f"  '{doc['name']}@{v}':\n    resolution: {{integrity: {entry['dist']['integrity']}}}\n"
            for doc in self.files.values() if isinstance(doc, dict) for v, entry in doc["versions"].items())

    def fetch(self, host, path, deadline, limit, write, **kwargs):
        self.assertEqual(host, auto.NPM)
        self.requests.append(path)
        data = self.files[path]
        write(data if isinstance(data, bytes) else json.dumps(data).encode())

    def build(self, commit="a", project="web", **overrides):
        workspace = Path(tempfile.mkdtemp(dir=self.root))
        environment = {"SPK_PROJECT_SCOPE": project, "SPK_WORKER_CACHE_SCOPE": project + ":recipe",
                       "SPK_SOURCE_COMMIT": commit * 40, **overrides}
        step = {"autoToolchain": "pnpm", "toolchainLock": "linux/amd64;pnpm=10"}
        return auto.stage_auto_dependencies(workspace, 1, step, commit * 40, environment,
                                            time.monotonic() + 15, workspace / "log")

    def metadata(self):
        return [p for p in self.cache.iterdir() if p.read_bytes() not in (b"one1.0.0", b"@team/second2.0.0")]

    def test_hot_build_rechecks_archives_but_never_fetches_unchanged_packuments(self):
        first = self.build()
        self.assertCountEqual(self.requests, self.files)
        self.assertEqual(len(self.metadata()), 2)
        for entry in self.metadata():
            self.assertEqual(entry.stat().st_mode & 0o077, 0)
            for omitted in (b"not-saved.example", b"unused", b"tarball", b"@team", b"recipe"):
                self.assertNotIn(omitted, entry.read_bytes())
        self.requests.clear()
        second = self.build("b")
        self.assertEqual(self.requests, [])
        self.assertEqual((first / "registry.json").read_bytes(), (second / "registry.json").read_bytes())
        doc = json.loads((second / "registry.json").read_text())["@team/second"]
        self.assertEqual(doc["time"]["2.0.0"], "2023-07-06T22:01:03.000Z")
        self.assertEqual(doc["versions"]["2.0.0"]["dist"]["tarball"], "/@team/second/-/second-2.0.0.tgz")
        for path in self.cache.iterdir():
            if path.read_bytes() == b"one1.0.0":
                path.write_bytes(b"changed")
        self.build("c")
        self.assertEqual(self.requests, ["/one/-/one-1.0.0.tgz"])

    def test_missing_or_corrupt_entry_refetches_only_the_affected_package(self):
        self.build()
        for erase in (True, False):
            entry = next(p for p in self.metadata() if b"1.0.0" in p.read_bytes())
            if erase:
                entry.unlink()
            else:
                entry.write_bytes(entry.read_bytes().replace(b"2023-", b"2012-"))
            self.requests.clear()
            self.build("b")
            self.assertEqual(self.requests, ["/one"])
        self.requests.clear()
        self.register("one", "1.0.1")
        doc = json.loads((self.build("c") / "registry.json").read_text())["one"]
        self.assertEqual(set(doc["time"]), {"1.0.0", "1.0.1"})
        self.assertEqual(self.requests, ["/one", "/one/-/one-1.0.1.tgz"])

    def test_valid_file_checksum_cannot_override_partial_dates_or_lock_integrity(self):
        self.build()
        for field in ("time", "integrity", "checked"):
            entry = next(p for p in self.metadata() if b"1.0.0" in p.read_bytes())
            record = json.loads(entry.read_bytes().partition(b"\n")[2])
            record[field] = {"time": {}, "integrity": {"1.0.0": sri(b"wrong")}, "checked": time.time() + 60}[field]
            raw = json.dumps(record, separators=(",", ":")).encode()
            entry.write_bytes(hashlib.sha256(entry.name.encode() + raw).hexdigest().encode() + b"\n" + raw)
            self.requests.clear()
            self.build("b")
            self.assertEqual(self.requests, ["/one"])

    def test_absolute_expiry_and_clock_rollback_despite_recent_hits(self):
        now = int(time.time())
        with patch.object(auto.time, "time", return_value=now):
            self.build()
        for age, expected in ((23 * 3600, 0), (86401, 2), (0, 2)):
            self.requests.clear()
            for entry in self.metadata():
                os.utime(entry, (now + age, now + age))
            with patch.object(auto.time, "time", return_value=now + age):
                self.build("b")
            self.assertEqual(len(self.requests), expected)

    def test_untrusted_times_and_wrong_digests_never_seed_the_cache(self):
        doc = self.files["/one"]
        for date in ("2024-02-30T00:00:00Z", "2999-01-01T01:00:00Z", "invalid", None):
            doc["time"]["1.0.0"] = date
            with self.assertRaises(auto.DependencyArchiveError):
                self.build()
        doc["time"]["1.0.0"] = "2023-11-03T01:00:00Z"
        doc["versions"]["1.0.0"]["dist"]["integrity"] = sri(b"wrong")
        with self.assertRaises(auto.DependencyArchiveError):
            self.build()
        self.assertFalse(any(b"1.0.0" in p.read_bytes() for p in self.metadata()))

    def test_scope_and_authorized_sources_cannot_leak_across_builds(self):
        self.build()
        self.requests.clear()
        self.build("b", project="desktop")
        self.assertCountEqual(self.requests, self.files)
        self.requests.clear()
        bundle = {"revision": 1, "catalog": routes.catalog_hash(), "groups": [
            {"ecosystem": "npm", "routes": [{"source": "@official", "proxy": "@direct"}]}]}
        with routes.bind(bundle):
            self.build("c")
            self.assertCountEqual(self.requests, self.files)
            self.requests.clear()
            self.build("d")
            self.assertEqual(self.requests, [])

    def test_replay_opt_out_and_private_routes_always_query_live_metadata(self):
        self.build()
        self.requests.clear()
        with auto.POLICY.bind({"cacheEnabled": False}):
            self.build("b")
        token = auto.SOURCE.set({"replay": True})
        try:
            self.build("c")
        finally:
            auto.SOURCE.reset(token)
        self.assertCountEqual(self.requests, list(self.files) * 2)
        self.requests.clear()
        private = routes.Destination("private", "https://private.example", "", "@direct", True)
        with patch.object(routes, "destinations", return_value=[private]):
            self.build("d")
        self.assertCountEqual(self.requests, ["/one", "/@team%2Fsecond"])

    def test_concurrent_attempts_share_only_complete_verified_entries(self):
        with ThreadPoolExecutor(max_workers=2) as pool:
            results = list(pool.map(self.build, ("a", "b")))
        self.assertCountEqual(self.requests, self.files)
        self.assertEqual((results[0] / "registry.json").read_bytes(), (results[1] / "registry.json").read_bytes())
        self.assertFalse(list(self.cache.glob("*.stage")))

    def test_metadata_hits_obey_step_budgets_and_never_follow_links(self):
        self.build()
        self.requests.clear()
        original = auto.Stage.__init__

        def limited(stage, *args, **kwargs):
            original(stage, *args, **kwargs)
            stage.metadata_left = 1

        with patch.object(auto.Stage, "__init__", limited), self.assertRaises(auto.DependencyArchiveError):
            self.build("b")
        self.assertEqual(self.requests, [])
        entry = self.metadata()[0]
        entry.unlink()
        target = self.root / "unrelated"
        target.write_bytes(b"keep")
        entry.symlink_to(target)
        with self.assertRaises(auto.DependencyArchiveError):
            self.build("c")
        self.assertEqual(target.read_bytes(), b"keep")
