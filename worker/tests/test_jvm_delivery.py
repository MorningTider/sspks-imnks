"""Delivery policy tests use unrelated synthetic modules, no repository identities."""
from contextvars import ContextVar
import subprocess
from pathlib import Path
from tempfile import TemporaryDirectory
from threading import Barrier
from types import SimpleNamespace
import unittest

from sspks.build import sspks_auto_dependencies as auto
from sspks.build import sspks_jvm_delivery as jvm
from sspks.runtime.sspks_core import DependencyArchiveError


class JvmDeliveryTest(unittest.TestCase):
    def setUp(self):
        self.scratch = TemporaryDirectory()
        self.addCleanup(self.scratch.cleanup)
        self.root = Path(self.scratch.name)

    def module(self, path, *, web=True):
        source = self.root / path / "src/main/java/org/example"
        source.mkdir(parents=True)
        (self.root / path / "pom.xml").write_text(
            "<project><build><plugins><plugin><groupId>org.springframework.boot</groupId>"
            "<artifactId>spring-boot-maven-plugin</artifactId></plugin></plugins></build></project>")
        (source / "Main.java").write_text(
            "@SpringBootApplication class Main { public static void main(String[] args) {} }")
        if web:
            (source / "Api.java").write_text(
                '@RestController class Api { @GetMapping("/hello") public String api(){ return "hi"; }}')

    def test_prefers_service_with_routes_over_empty_bootstrap(self):
        self.assertIsNone(jvm.plan(self.root))
        self.module("one", web=False)
        self.module("other/production")
        result = jvm.plan(self.root)
        self.assertEqual(result["dir"], "other/production")
        self.assertEqual(result["tool"], "maven")
        self.assertEqual(result["image"], "maven")
        self.assertEqual(result["probe"], "/hello")
        self.assertIn("127.0.0.1:18181/hello", jvm.smoke(SimpleNamespace(plan=result)))
        for unsafe in ("//elsewhere", "/../private", "/x;false", "/x\nexec", "/%0d"):
            with self.subTest(unsafe=unsafe), self.assertRaises(DependencyArchiveError):
                jvm.smoke(SimpleNamespace(plan={"probe": unsafe}))
        for command in [jvm.build, jvm.smoke]:
            script = command(SimpleNamespace(plan=result))
            subprocess.run(["bash", "-n"], input=script, text=True, check=True)

    def test_prefer_primary_artifact_over_nested_app_and_reject_tied_siblings(self):
        self.module("x")
        self.module("sample/y")
        with self.assertRaises(DependencyArchiveError):
            jvm.plan(self.root)
        self.module(".")
        self.assertEqual(jvm.plan(self.root)["dir"], ".")

    def test_one_service_with_source_tests_outranks_untested_alternatives(self):
        self.module("variant")
        self.module("prototype")
        tests = self.root / "variant/src/test/java"
        tests.mkdir(parents=True)
        (tests / "Check.java").write_text("class Check { @Test void acceptsRequests() {} }")
        self.assertEqual(jvm.plan(self.root)["dir"], "variant")

    def test_comments_and_strings_cannot_nominate_a_service_or_a_test(self):
        self.module("library", web=False)
        source = self.root / "library/src/main/java/org/example"
        (source / "Doc.java").write_text('/* @GetMapping("/") */ class Doc { String data = "@GetMapping"; }')
        self.assertIsNone(jvm.plan(self.root))

    def test_refuse_a_checked_in_binary_directory_before_running_maven(self):
        (self.root / "target").mkdir()
        old = self.root / "target/bundled.jar"
        old.write_bytes(b"untrusted")
        result = subprocess.run(["bash", "-euo", "pipefail", "-c", jvm.build(None)],
                                cwd=self.root, capture_output=True, text=True)
        self.assertNotEqual(result.returncode, 0)
        self.assertIn("pre-existing Maven output", result.stderr)
        self.assertEqual(old.read_bytes(), b"untrusted")

    def test_symlinked_modules_and_sources_are_never_followed(self):
        self.module("real", web=False)
        (self.root / "copy").symlink_to("real")
        (self.root / "pom.xml").symlink_to("real/pom.xml")
        with self.assertRaises(DependencyArchiveError):
            jvm.plan(self.root)

    def test_uses_verified_stage_and_refuses_empty_stage(self):
        stage = self.root / "verified"
        stage.mkdir()
        deps = self.root / "mount"
        deps.mkdir()
        ctx = SimpleNamespace(stage=lambda: stage, deps=deps)
        with self.assertRaises(DependencyArchiveError):
            jvm.prepare(ctx)
        (stage / ".sspks-auto-v1").write_text("maven\n")
        (stage / "artifact.pom").write_text("data")
        jvm.prepare(ctx)
        self.assertEqual((deps / "artifact.pom").read_text(), "data")
        with self.assertRaisesRegex(DependencyArchiveError, "empty dependency directory"):
            jvm.prepare(ctx)

    def test_unique_paths_share_futures_and_keep_the_lease_context(self):
        scope = ContextVar("source", default="")
        token = scope.set("private-budget")
        self.addCleanup(scope.reset, token)
        called = []
        ready = Barrier(2, timeout=2)

        def fetch(path):
            self.assertEqual(scope.get(), "private-budget")
            self.assertEqual(auto.CONNECTIONS.get(), {})
            called.append(path)
            ready.wait()
            return path

        with auto.maven_downloads(fetch) as (read, schedule):
            schedule("one.jar")
            schedule("one.jar")
            self.assertEqual(read("another.pom"), "another.pom")
            self.assertEqual(read("one.jar"), "one.jar")
        self.assertCountEqual(called, ["one.jar", "another.pom"])

    def test_background_failures_cannot_be_silently_dropped(self):
        calls = []

        def fail(path):
            calls.append(path)
            raise auto.DependencyIntegrityError("mismatch")

        with self.assertRaises(auto.DependencyIntegrityError):
            with auto.maven_downloads(fail) as (_, schedule):
                schedule("demo.jar").exception(timeout=2)
                schedule("other.jar").exception(timeout=2)
        self.assertEqual(calls, ["demo.jar"])
