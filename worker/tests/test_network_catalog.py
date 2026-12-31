"""Exercise private platform snapshots without a registry, proxy, or Docker daemon."""
from concurrent.futures import ThreadPoolExecutor
import hashlib
import json
import os
from pathlib import Path
import subprocess
import tempfile
from threading import Barrier
import time
import unittest
from unittest.mock import patch

from tests.test_build_worker import worker
from sspks.build.sspks_dependency_routes import Destination
from sspks.runtime.sspks_core import DependencyArchiveError
from sspks.sources import sspks_images as images
from sspks.sources.sspks_resources import POLICY, approved_proxy

PIN = "docker.io/library/compiler@sha256:" + "a" * 64


class NetworkCatalogTest(unittest.TestCase):
    def setUp(self):
        tmp = tempfile.TemporaryDirectory()
        self.addCleanup(tmp.cleanup)
        self.root = Path(tmp.name).resolve()
        self.directory = self.root / "catalog"
        self.directory.mkdir(mode=0o700)
        env = patch.dict(os.environ, SPK_NETWORK_CATALOG_DIR=str(self.directory),
                         SPK_APPROVED_PROXIES="relay=http://legacy.example:8123",
                         SPK_GIT_HTTPS_PROXY="http://system.example:8080",
                         SPK_TOOLCHAIN_MIRRORS="entry=https://legacy.example",
                         SPK_TOOLCHAIN_MIRROR_FALLBACKS="", SPK_BUILD_IMAGE_REGISTRIES="legacy.example")
        env.start()
        self.addCleanup(env.stop)
        self.data = dict(revision=7, managed=True, registries=["docker.io", "east.example", "west.example"],
                         proxies=[dict(id="relay", url="http://localhost:7890"),
                                  dict(id="extra", url="http://[::1]:8080")],
                         mirrors=[dict(id="entry", host="east.example", authHost=None, cdnHost="cdn.example",
                                       fallbacks=["middle", "other"]),
                                  dict(id="middle", host="middle.example", fallbacks=[]),
                                  dict(id="other", host="west.example", fallbacks=["entry"])])

    def store(self, raw=None, **overrides):
        if raw is None:
            raw = json.dumps({**self.data, **overrides}).encode()
        digest = hashlib.sha256(raw).hexdigest()
        path = self.directory / (digest + ".json")
        path.write_bytes(raw)
        path.chmod(0o600)
        return {"network": {"catalog": digest, "imageMirror": "entry", "dependency": "relay"}}, path

    def test_settings_are_private_per_lease_even_for_overrides_and_legacy_claims(self):
        settings, path = self.store()
        original = dict(os.environ)
        token = POLICY.set(settings)
        try:
            path.unlink()  # A running lease keeps only the verified snapshot.
            self.assertEqual("http://system.example:8080", approved_proxy("git", "SPK_GIT_HTTPS_PROXY"))
            self.assertEqual("http://localhost:7890", approved_proxy("dependency", None))
            self.assertEqual("http://[::1]:8080", Destination("test", "", "", "extra", False).proxy_url())
            self.assertEqual("http://localhost:7890", approved_proxy("dependency", None))
            east, west = (PIN.replace("docker.io", host + ".example") for host in ("east", "west"))
            middle = PIN.replace("docker.io", "middle.example")
            self.assertEqual((east, middle, west), images._mirror_references(PIN))
            self.assertEqual((east, west), images._mirror_references(east))
            self.assertEqual((west, east), images._mirror_references(west))
            self.assertNotIn("example", json.dumps(POLICY.get()))
            self.assertEqual(original, dict(os.environ))
        finally:
            POLICY.reset(token)
        self.assertEqual("http://system.example:8080", approved_proxy("git", "SPK_GIT_HTTPS_PROXY"))
        self.assertEqual("http://legacy.example:8123", Destination("test", "", "", "relay", False).proxy_url())
        self.assertEqual({"failure": "MIRROR_UNAVAILABLE"}, worker.prewarm_image(PIN, self.root, settings))

    def test_parallel_revisions_do_not_change_each_other(self):
        barrier = Barrier(2)
        settings = [self.store(proxies=[dict(id="relay", url=f"http://127.0.0.1:{port}")], revision=port)[0]
                    for port in (8111, 8112)]

        def fetch(policy):
            token = POLICY.set(policy)
            try:
                barrier.wait(timeout=3)
                return approved_proxy("dependency", None)
            finally:
                POLICY.reset(token)

        with ThreadPoolExecutor(max_workers=2) as pool:
            self.assertEqual(["http://127.0.0.1:8111", "http://127.0.0.1:8112"], list(pool.map(fetch, settings)))

    def test_prewarm_and_buildkit_visit_the_approved_order_once(self):
        settings, _ = self.store()
        manifest = b'{"schemaVersion":2}'
        image = "docker.io/library/tool@sha256:" + hashlib.sha256(manifest).hexdigest()
        identifier = "sha256:" + "b" * 64
        refs = [image.replace("docker.io", name + ".example") for name in ("east", "middle", "west")]
        pulls, probes = [], []

        def docker(args, **options):
            if args[1] == "image":
                cached = len(pulls) == 3 and args[-1] == refs[-1]
                return subprocess.CompletedProcess(args, int(not cached), identifier + " linux/amd64")
            if args[1] == "pull":
                pulls.append((args[-1], options["timeout"]))
                return subprocess.CompletedProcess(args, int(args[-1] != refs[-1]), stderr="HTTP 503")
            probes.append(args[-1])
            return subprocess.CompletedProcess(args, int(args[-1] != refs[-1]), stdout=manifest, stderr=b"HTTP 429")

        with patch.dict(os.environ, SPK_WORKER_TARGET_PLATFORM="linux/amd64"), \
                patch.object(images.subprocess, "run", side_effect=docker), patch.object(worker, "remember_origin"):
            self.assertEqual({"actualImageId": identifier}, worker.prewarm_image(image, self.root, settings))
            self.assertEqual(refs, [name for name, _ in pulls])
            self.assertLessEqual(pulls[0][1], 80)
            self.assertLess(pulls[0][1], pulls[1][1])
            with POLICY.bind(settings):
                self.assertEqual(refs[-1], images.image_reference(image, {}))
                self.assertEqual(refs[-1], images.buildkit_reference(image, time.monotonic() + 35))
                self.assertEqual(refs, probes)

    def test_unauthorized_registry_or_site_cannot_be_replaced_by_legacy_settings(self):
        settings, _ = self.store(registries=["docker.io", "private.example:8081"])
        with POLICY.bind(settings):
            with self.assertRaises(DependencyArchiveError):
                Destination("test", "", "", "unknown", False).proxy_url()
            manual = PIN.replace("docker.io", "east.example")
            with patch.object(images.subprocess, "run") as docker:
                self.assertEqual({"failure": "MIRROR_UNAVAILABLE"}, images.prepare_image(manual))
                docker.assert_not_called()
            self.assertEqual((manual, PIN.replace("docker.io", "middle.example"),
                              PIN.replace("docker.io", "west.example")), images._mirror_references(PIN))

    def test_rejects_missing_bad_or_unapproved_sources_before_docker(self):
        settings, path = self.store()
        with patch.object(images.subprocess, "run") as docker:
            with patch.dict(os.environ, SPK_NETWORK_CATALOG_DIR=""):
                self.assertEqual({"failure": "MIRROR_UNAVAILABLE"}, worker.prewarm_image(PIN, self.root, settings))
            for name, value in (("git", "unknown"), ("imageMirror", "unlisted"), ("catalog", "../x"),
                                ("catalog", None), ("catalog", "f" * 64)):
                with self.subTest(name=name, value=value):
                    bad = {"network": {**settings["network"], name: value}}
                    self.assertEqual({"failure": "MIRROR_UNAVAILABLE"}, worker.prewarm_image(PIN, self.root, bad))
            self.assertEqual({"failure": "MIRROR_UNAVAILABLE"},
                             worker.prewarm_image(PIN.replace("docker.io", "legacy.example"), self.root, settings))
            path.write_bytes(path.read_bytes() + b" ")
            self.assertEqual({"failure": "MIRROR_UNAVAILABLE"}, worker.prewarm_image(PIN, self.root, settings))
            docker.assert_not_called()

    def test_private_directory_and_file_must_be_real_private_and_bounded(self):
        settings, path = self.store()
        path.chmod(0o644)
        with self.assertRaises(DependencyArchiveError):
            POLICY.set(settings)
        path.chmod(0o600)
        self.directory.chmod(0o755)
        with self.assertRaises(DependencyArchiveError):
            POLICY.set(settings)
        self.directory.chmod(0o700)
        link = self.root / "linked"
        link.symlink_to(self.directory)
        with patch.dict(os.environ, SPK_NETWORK_CATALOG_DIR=str(link)), self.assertRaises(DependencyArchiveError):
            POLICY.set(settings)
        target = self.root / "external"
        path.rename(target)
        path.symlink_to(target)
        with self.assertRaises(DependencyArchiveError):
            POLICY.set(settings)
        oversized, _ = self.store(json.dumps(self.data).encode() + b" " * 65536)
        with self.assertRaises(DependencyArchiveError):
            POLICY.set(oversized)

    def test_invalid_snapshots_reject_untrusted_endpoints_without_details(self):
        for overrides in (
                dict(proxies=[dict(id="relay", url="http://private:secret@relay.example:1234")]),
                dict(proxies=[dict(id="relay", url="http://host:65536")]),
                dict(proxies=[dict(id="relay", url="https://host:1234")]),
                dict(proxies=[dict(id="relay", url="http://[::FFFF:1234]:1234")]),
                dict(mirrors=[dict(id="entry", host="east.example", fallbacks=["entry"])]),
                dict(mirrors=[dict(id="entry", host="east.example", fallbacks=["invalid"])]),
                dict(mirrors=[dict(id="entry", host="east.example", fallbacks=["other", "other"]),
                              dict(id="other", host="other.example", fallbacks=[])]),
                dict(mirrors=[dict(id="entry", host="east.example", fallbacks=[str(n) for n in range(9)])]
                             + [dict(id=str(n), host=f"mirror{n}.example", fallbacks=[]) for n in range(9)]),
                dict(mirrors=[dict(id="entry", host="east.example", authHost="localhost", fallbacks=[])]),
                dict(mirrors=[dict(id="entry", host="east.example", cdnHost="bad.local", fallbacks=[])]),
                dict(mirrors=self.data["mirrors"] * 2), dict(registries=[]), dict(registries=["east.example:0123"]),
                dict(revision=True), dict(managed=False), dict(raw=b'{"revision":1,"revision":2}')):
            with self.subTest(overrides.keys()), self.assertRaises(DependencyArchiveError) as rejected:
                POLICY.set(self.store(**overrides)[0])
            self.assertNotIn("secret", str(rejected.exception))

    def test_invalid_snapshot_finishes_attempt_before_any_credentials_or_script(self):
        task = dict(id="test", resourceFetchSettings={"network": {"catalog": "0" * 64}})
        with patch.object(worker, "build") as build:
            artifact, outcome = worker.execute_attempt(self.root, task, None, None, self.fail, -1)
            self.assertIsNone(artifact)
            self.assertEqual("prepare-workspace", outcome["failureStage"])
            self.assertIn("[worker-cause] network-policy", (self.root / "prepare-workspace.log").read_text())
            build.assert_not_called()
