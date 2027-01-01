"""Pinned trees and synthetic public registries only. No public network or project scripts."""
from __future__ import annotations

import base64
import hashlib
import importlib.util
import io
import json
import os
from pathlib import Path
import shutil
import signal
import subprocess
import sys
import tarfile
import tempfile
import time
import unittest
from unittest.mock import patch
import zipfile

from sspks.build import sspks_auto_dependencies as auto, sspks_steps as steps
from sspks.build.sspks_steps import prepare_buildkit_pnpm, prepare_wheels
from sspks.runtime.sspks_core import DependencyArchiveError, BuildLeaseRevoked


REAL_FETCH = auto.fetch


def sri(data):
    return "sha512-" + base64.b64encode(hashlib.sha512(data).digest()).decode()


def sha(data):
    return hashlib.sha256(data).hexdigest()


def pack(files):
    stream = io.BytesIO()
    with tarfile.open(fileobj=stream, mode="w:gz") as archive:
        for path, value in files.items():
            info = tarfile.TarInfo(path)
            info.size = len(value)
            archive.addfile(info, io.BytesIO(value))
    return stream.getvalue()


def h1(file, data):
    digest = hashlib.sha256(f"{sha(data)}  {file}\n".encode()).digest()
    return "h1:" + base64.b64encode(digest).decode()


class AutoDependenciesTest(unittest.TestCase):
    def setUp(self):
        tmp = tempfile.TemporaryDirectory()
        self.addCleanup(tmp.cleanup)
        self.home = Path(tmp.name).resolve()
        self.workspace = self.home / "attempt"
        self.workspace.mkdir()
        self.env = {"PATH": os.environ["PATH"], "HOME": str(self.home),
                    "GIT_CONFIG_NOSYSTEM": "1", "GIT_CONFIG_GLOBAL": "/dev/null",
                    "SPK_WORKER_TARGET_PLATFORM": "linux/amd64"}
        self.git("init", "--template=", "-q")
        self.content = {}
        self.requests = []
        self.index = 0
        fetcher = patch.object(auto, "fetch", self.fetch)
        fetcher.start()
        self.addCleanup(fetcher.stop)
        self.tarball = pack({"package/package.json": b'{"name":"example","version":"1.0.0"}'})
        self.resource = "/example/-/example-1.0.0.tgz"
        self.content[(auto.NPM, self.resource)] = self.tarball
        self.package = {"name": "sample", "version": "1.0.0", "dependencies": {"example": "1.0.0"}}

    def git(self, *args, data=None):
        return subprocess.check_output(["git", *args], input=data, cwd=self.workspace, env=self.env, stderr=subprocess.DEVNULL).decode().strip()

    def add(self, path, contents, mode="100644"):
        blob = self.git("hash-object", "-w", "--stdin", data=contents.encode())
        self.git("update-index", "--add", "--cacheinfo", f"{mode},{blob},src/{path}")
        self.tree = self.git("write-tree")

    def fetch(self, host, resource, deadline, limit, write, *, base=None):
        auto.public_path(host, resource)
        self.requests.append((host, resource))
        content = self.content[(host, resource)]
        self.assertLessEqual(len(content), limit)
        write(content)

    def stage(self, tool, *, composer_tree=None, **options):
        self.index += 1
        step = {"workDirectory": "src", "autoToolchain": tool, **options}
        return auto.stage_auto_dependencies(self.workspace, self.index, step, "0" * 40,
                                            {**self.env, "SPK_WORKER_VERIFIED_TREE": self.tree},
                                            time.monotonic() + 20, self.workspace / "log", composer_tree=composer_tree)

    def npm(self, url=None, digest=None, mode="100644"):
        spec = {"version": "1.0.0", "resolved": url or "https://" + auto.NPM + self.resource,
                "integrity": digest or sri(self.tarball)}
        lock = {"lockfileVersion": 3, "packages": {"": self.package, "node_modules/example": spec}}
        self.add("package-lock.json", json.dumps(lock), mode)
        return lock

    def test_generated_npm_runtime_lock_is_scoped_and_conflicting_managers_stop(self):
        project = {**self.package, "files": ["lib"]}
        self.add("package.json", json.dumps(project))
        self.add(".npmrc", "package-lock=false\nmin-release-age=7")
        with self.assertRaisesRegex(DependencyArchiveError, "package-lock"):
            self.stage("npm")
        self.assertEqual(self.requests, [])
        record = {"name": "example", "version": "1.0.0", "dist": {
            "integrity": sri(self.tarball), "tarball": "https://" + auto.NPM + self.resource}}
        self.content[(auto.NPM, "/example")] = json.dumps({
            "name": "example", "versions": {"1.0.0": record}, "time": {"1.0.0": "2020-01-01T00:00:00Z"}
        }).encode()
        cache = self.stage("npm", command="sspks:package")
        lock = json.loads((cache / "npm-runtime/package-lock.json").read_text())
        self.assertEqual(lock["packages"]["node_modules/example"]["integrity"], sri(self.tarball))
        self.assertEqual(self.requests, [(auto.NPM, "/example"), (auto.NPM, self.resource)])
        self.add("package.json", json.dumps({**project, "scripts": {"sspks:package": "echo original"}}))
        with self.assertRaisesRegex(DependencyArchiveError, "package-lock"):
            self.stage("npm", command="sspks:package")
        self.add("package.json", json.dumps(project))
        self.add("package-lock.json", "null")
        with self.assertRaisesRegex(DependencyArchiveError, "Invalid npm lock"):
            self.stage("npm", command="sspks:package")
        self.add("yarn.lock", "")
        with self.assertRaisesRegex(DependencyArchiveError, "Conflicting"):
            self.stage("npm", command="sspks:package")
        self.assertEqual(len(self.requests), 2)

    def test_npm_uses_pinned_tree_and_rechecks_cache(self):
        lock = self.npm()
        (self.workspace / "src").mkdir()
        (self.workspace / "src/package-lock.json").write_text("bad mutable copy")
        cache = self.stage("npm")
        path = next((cache / "_cacache").rglob("?" * 124))
        self.assertEqual(path.read_bytes(), self.tarball)
        self.stage("npm")
        self.assertEqual(len(self.requests), 1)
        next((self.home / "auto-dependencies").iterdir()).write_bytes(b"changed")
        self.stage("npm")
        self.assertEqual(len(self.requests), 2)
        if shutil.which("npm"):
            (self.home / "package.json").write_text(json.dumps(self.package))
            (self.home / "package-lock.json").write_text(json.dumps(lock))
            subprocess.run(["npm", "ci", "--offline", "--ignore-scripts", "--no-audit", "--no-fund", "--cache", str(cache)],
                           cwd=self.home, env=self.env, check=True, timeout=15, stdout=subprocess.DEVNULL)
            self.assertTrue((self.home / "node_modules/example/package.json").exists())

    def test_disk_reserve_checks_policy_once_and_never_bypasses_the_minimum(self):
        stage = auto.Stage(self.workspace, self.home / "auto-dependencies", time.monotonic() + 15, shared=True)
        low = shutil.disk_usage(self.workspace)._replace(free=10)
        restored = low._replace(free=100)
        with patch.object(auto, "minimum_workspace_bytes", return_value=20), \
                patch.object(auto.shutil, "disk_usage", side_effect=[low, restored, low]), \
                patch.object(stage, "prune") as prune:
            self.assertEqual(stage.budget(), 80)
            with self.assertRaises(auto.DependencySpaceError):
                stage.budget()
            prune.assert_called_once_with()
        self.assertEqual(self.requests, [])

    def test_corrupt_cache_with_locked_size_repairs_once_but_still_verifies_download(self):
        stage = auto.Stage(self.workspace, self.home / "cache", time.monotonic() + 10)
        payload = b"trusted"
        blob = auto.Blob("pkg.tgz", auto.NPM, "/pkg/-/pkg.tgz", sha(payload), size=len(payload))
        key = sha(f"{stage.namespace}:sha256:{blob.digest}".encode())
        entry = stage.cache / key
        entry.write_bytes(payload * 4)
        self.content[(blob.origin, blob.resource)] = payload
        with patch.object(stage, "budget", return_value=len(payload)):
            stage.materialize(blob)
        self.assertEqual(entry.read_bytes(), payload)
        self.assertEqual(len(self.requests), 1)
        entry.write_bytes(b"bad")
        self.content[(blob.origin, blob.resource)] = b"altered"
        with self.assertRaises(auto.DependencyIntegrityError):
            stage.materialize(blob)
        self.assertFalse(entry.exists())

    def test_cache_is_isolated_by_project_and_target(self):
        self.npm()
        for project, target in (("first", "linux/amd64"), ("second", "linux/amd64"),
                                ("first", "linux/arm64"), ("first", "linux/amd64")):
            self.env.update(SPK_PROJECT_SCOPE=project, SPK_WORKER_TARGET_PLATFORM=target)
            self.stage("npm")
        self.assertEqual(len(self.requests), 3)

    def test_unsafe_urls_symlinks_and_noncanonical_paths_are_rejected_before_fetch(self):
        for url in ["http://registry.npmjs.org" + self.resource, "https://registry.npmjs.org@localhost" + self.resource,
                    "https://registry.npmjs.org/../secret", "https://127.0.0.1" + self.resource,
                    "https://registry.npmjs.org" + self.resource + "?key=PRIVATE"]:
            self.npm(url)
            with self.assertRaises(DependencyArchiveError) as error:
                self.stage("npm")
            self.assertNotIn("PRIVATE", str(error.exception))
        self.npm(mode="120000")
        with self.assertRaises(DependencyArchiveError):
            self.stage("npm")
        self.npm()
        with self.assertRaises(DependencyArchiveError):
            self.stage("npm", workDirectory="../src")
        self.assertEqual(self.requests, [])

    def test_corruption_budget_cancellation_and_retry_do_not_publish_partial_cache(self):
        self.npm(digest=sri(b"different"))
        with self.assertRaisesRegex(DependencyArchiveError, "checksum mismatch"):
            self.stage("npm")
        self.assertFalse(list((self.home / "auto-dependencies").iterdir()))
        self.assertFalse(list(self.workspace.glob("stage-*-dependencies")))
        self.npm()
        with patch.object(auto, "minimum_workspace_bytes", return_value=10**20), self.assertRaises(DependencyArchiveError):
            self.stage("npm")
        with patch.object(auto, "require_active_attempt", side_effect=BuildLeaseRevoked), self.assertRaises(BuildLeaseRevoked):
            self.stage("npm")
        with patch.object(auto, "fetch", side_effect=auto.DependencyFetchUnavailable), self.assertRaises(auto.DependencyFetchUnavailable):
            self.stage("npm")
        self.assertFalse(list(self.workspace.glob("auto-deps-*")))

    def test_missing_lock_and_ineligible_tools(self):
        self.add("package.json", "{}")
        for tool in ("npm", "pnpm", "gradle", "python", "cargo", "dotnet", "maven", "untrusted"):
            with self.assertRaises(DependencyArchiveError):
                self.stage(tool)
        self.add("composer.lock", '{"packages":[{"dist":{"type":"zip","url":"https://localhost"}}]}')
        with self.assertRaisesRegex(DependencyArchiveError, "SHA-256"):
            self.stage("composer")
        self.add("CMakeLists.txt", "project(example)")
        self.assertIsNone(self.stage("cmake"))
        self.add("CMakeLists.txt", "include(FetchContent)")
        with self.assertRaises(DependencyArchiveError):
            self.stage("cmake")
        self.assertEqual(self.requests, [])

    def test_dotnet_single_project_without_packages_accepts_only_offline_restore(self):
        self.add("demo.csproj", '<Project Sdk="Microsoft.NET.Sdk"><PropertyGroup><TargetFramework>net8.0</TargetFramework></PropertyGroup></Project>')
        self.assertIsNone(self.stage("dotnet"))
        self.add("demo.csproj", '<Project><ItemGroup><PackageReference Include="Example"/></ItemGroup></Project>')
        with self.assertRaisesRegex(DependencyArchiveError,"packages.lock.json"):
            self.stage("dotnet")
        self.assertEqual([], self.requests)

    def zip_archive(self, files, commit=""):
        binary = io.BytesIO()
        with zipfile.ZipFile(binary, "w", compression=zipfile.ZIP_DEFLATED) as output:
            output.comment = commit.encode()
            for path, data in files.items():
                output.writestr(path, data)
        return binary.getvalue()

    def test_manifest_only_composer_uses_verified_production_tree_and_rejects_metadata_drift(self):
        commit = "4" * 40
        body = b'{"name":"sample/demo","autoload":{"psr-4":{"Lib":"src"}}}'
        meta = (auto.PACKAGIST, "/p2/sample/demo.json")
        github = (auto.GITHUB, f"/repos/example/demo/git/trees/{commit}?recursive=1")
        source = (auto.CODELOAD, f"/example/demo/zip/{commit}")
        package = {"name": "sample/demo", "version": "1.1.0", "source": {"reference": commit},
                   "dist": {"type": "zip", "reference": commit,
                            "url": f"https://api.github.com/repos/example/demo/zipball/{commit}"},
                   "autoload": {"files": ["ignored.php"]}, "scripts": {"install": "ignored"}}
        self.add("composer.json", json.dumps({"require": {"sample/demo": "^1"},
                                             "require-dev": {"ignored/dev": "*"}}))
        self.content[meta] = json.dumps({"packages": {"sample/demo": [package]}}).encode()
        obj = hashlib.sha1(f"blob {len(body)}\0".encode() + body, usedforsecurity=False).hexdigest()
        self.content[github] = json.dumps({"sha": commit, "truncated": False, "tree": [
            {"path": "composer.json", "sha": obj, "type": "blob", "mode": "100644"}]}).encode()
        self.content[source] = self.zip_archive({"root/composer.json": body}, commit)
        self.content[(auto.COMPOSER, "/download/2.9.0/composer.phar")] = b"test phar"
        lock = "linux/amd64;composer=2.9.0;php=8.3.7;sha256=" + sha(b"test phar")
        directory = self.stage("composer", toolchainLock=lock)
        local = json.loads((directory / ".sspks-composer.json").read_text())
        self.assertNotIn("require-dev", local)
        self.assertEqual({"packagist.org": False}, local["repositories"][-1])
        installed, = local["repositories"][0]["package"]
        self.assertEqual(installed["autoload"], json.loads(body)["autoload"])
        self.assertNotIn("scripts", installed)
        self.assertEqual("/dependency-cache/composer/sample/demo", installed["dist"]["url"])
        package["require"] = {"php": "^8"}
        self.content[meta] = json.dumps({"packages": {"sample/demo": [package]}}).encode()
        with self.assertRaisesRegex(DependencyArchiveError, "differs"):
            self.stage("composer", toolchainLock=lock)

    def test_composer_checks_git_objects_and_uses_read_only_path_install(self):
        commit = "4" * 40
        body = b'{"name":"sample/demo"}'
        github = (auto.GITHUB, f"/repos/example/demo/git/trees/{commit}?recursive=1")
        source = (auto.CODELOAD, f"/example/demo/zip/{commit}")
        package = {"name":"sample/demo", "source":{"reference":commit}, "dist":{"type":"zip","reference":commit,
            "url":f"https://api.github.com/repos/example/demo/zipball/{commit}"}}
        self.add("composer.lock",json.dumps({"packages":[package],"packages-dev":[{"name":"omit/this"}]}))
        obj = hashlib.sha1(f"blob {len(body)}\0".encode() + body, usedforsecurity=False).hexdigest()
        self.content[github] = json.dumps({"sha":commit, "truncated":False, "tree":[
            {"path":"composer.json", "sha":obj, "type":"blob", "mode":"100644"}]}).encode()
        self.content[source] = self.zip_archive({"root/composer.json":body}, commit)
        self.content[(auto.COMPOSER,"/download/2.9.0/composer.phar")] = b"test phar"
        lock = "linux/amd64;composer=2.9.0;php=8.3.7;sha256=" + sha(b"test phar")
        directory = self.stage("composer", toolchainLock=lock)
        self.assertTrue(os.access(directory / "tools/composer",os.X_OK))
        self.assertEqual((directory/"composer/sample/demo/composer.json").read_bytes(), body)
        installed = json.loads((directory/"composer.lock").read_text())["packages"][0]
        self.assertEqual("/dependency-cache/composer/sample/demo", installed["dist"]["url"])
        self.assertFalse(installed["transport-options"]["symlink"])
        self.assertNotIn("source", installed)
        for path, text in (("composer.json",body+b"x"),("../attack",body),("extra.php",body)):
            self.content[source] = self.zip_archive({"root/"+path:text},commit)
            with self.assertRaises(DependencyArchiveError):
                self.stage("composer", toolchainLock=lock)

    def test_pinned_composer_tree_verification_without_api_or_implicit_fallback(self):
        from unittest.mock import Mock
        for repo in ("example/demo", "other/upstream-library"):
            commit = "8"*40
            package = {"name":"vendor/lib", "source":{"reference":commit},
                       "dist":{"type":"zip", "reference":commit,
                               "url":f"https://api.github.com/repos/{repo}/zipball/{commit}"}}
            self.add("composer.lock", json.dumps({"packages":[package]}))
            body = b'{"name":"vendor/lib"}'
            checksum = hashlib.sha1(f"blob {len(body)}\0".encode() + body, usedforsecurity=False).hexdigest()
            self.content[(auto.CODELOAD, f"/{repo}/zip/{commit}")] = self.zip_archive({"pkg/composer.json":body}, commit)
            self.content[(auto.COMPOSER,"/download/2.9.0/composer.phar")] = b"test phar"
            lock = "linux/amd64;composer=2.9.0;php=8.3.7;sha256=" + sha(b"test phar")
            resolver = Mock(return_value={"composer.json":checksum})
            root = self.stage("composer", toolchainLock=lock, composer_tree=resolver)
            resolver.assert_called_once_with(repo, commit)
            self.assertEqual((root/"composer/vendor/lib/composer.json").read_bytes(), body)
            for invalid in ({}, {"composer.json":"a"*40}, None):
                with self.assertRaises(DependencyArchiveError):
                    self.stage("composer", toolchainLock=lock, composer_tree=Mock(return_value=invalid))
            self.assertFalse(any(host == auto.GITHUB for host, _ in self.requests))

    def test_cmake_compiler_wheel_and_hashed_fetchcontent(self):
        name = "cmake-3.31.5-py3-none-manylinux2014_x86_64.manylinux_2_17_x86_64.whl"
        resource = "/packages/ab/cd/"+"e"*60+"/"+name
        zipped = self.zip_archive({"cmake/data/bin/cmake":b"binary","cmake/data/share/info":b"data"})
        self.content[auto.WHEELS,resource] = zipped
        self.content["pypi.org","/pypi/cmake/3.31.5/json"] = json.dumps({"urls":[
            {"url":"https://"+auto.WHEELS+resource, "digests":{"sha256":sha(zipped)}}]}).encode()
        dependency = self.zip_archive({"abc-1.0/CMakeLists.txt":b"project(abc)"})
        self.content[auto.CODELOAD,"/example/abc/zip/v1.0"] = dependency
        self.add("CMakeLists.txt",'include(FetchContent)\nFetchContent_Declare(abc URL "https://github.com/example/abc/archive/refs/tags/v1.0.zip"\n URL_HASH SHA256='+sha(dependency)+')')
        lock = "linux/amd64;gcc=14.3.0;cmake=3.31.5;sha256=" + sha(zipped)
        directory = self.stage("cmake", toolchainLock=lock)
        self.assertTrue(os.access(directory/"cmake/bin/cmake",os.X_OK))
        self.assertEqual(b"project(abc)",(directory/"sources/ABC/CMakeLists.txt").read_bytes())
        self.assertFalse((directory/name).exists())
        with self.assertRaisesRegex(DependencyArchiveError,"locked SHA-256"):
            self.stage("cmake",toolchainLock=lock.replace(sha(zipped),"0"*64))
        self.env["SPK_WORKER_TARGET_PLATFORM"]="linux/arm64"
        with self.assertRaisesRegex(DependencyArchiveError,"locked SHA-256"):
            self.stage("cmake",toolchainLock=lock)

    def test_pnpm_v6_scoped_keys_and_peer_variants_use_the_same_integrity(self):
        resolution = "    resolution: {integrity: " + sri(self.tarball) + "}\n"
        lock = "lockfileVersion: '6.0'\npackages:\n"
        for key in ("/example@1.0.0", "/example@1.0.0(@scope/peer@1.2.3)(other@2.0.0-rc.1)"):
            lock += "  " + key + ":\n" + resolution
        self.pnpm()
        self.add("pnpm-lock.yaml", lock)
        root = self.stage("pnpm")
        self.assertEqual((root / ("registry" + self.resource)).read_bytes(), self.tarball)
        scoped = lock.replace("/example@", "/@org/other@")
        self.assertEqual(list(auto.pnpm_packages(scoped)), [("@org/other", "1.0.0")])
        for invalid in [lock.replace("6.0", "9.0"), lock.replace("6.0", "8.0"),
                        lock.replace("packages:", "lockfileVersion: '9.0'\npackages:"),
                        lock.replace("(@scope/peer@1.2.3)", "(file:local)"),
                        lock.replace("(@scope/peer@1.2.3)", "(@scope/peer@latest)"),
                        lock.replace(sri(self.tarball), sri(b"changed"), 1),
                        lock.replace("integrity:", "tarball: elsewhere, integrity:", 1),
                        lock.removesuffix(resolution)]:
            with self.subTest(invalid=invalid), self.assertRaises(DependencyArchiveError):
                auto.pnpm_packages(invalid)

    def test_pnpm_prettier_flow_and_block_integrity_resolution(self):
        lock = self.pnpm()
        checksum = sri(self.tarball)
        inline = "resolution: {integrity: " + checksum + "}"
        for resolution in ("resolution: { integrity: " + checksum + " }",
                           "resolution:\n      {\n        integrity: " + checksum + ",\n      }",
                           "resolution:\n      integrity: " + checksum):
            with self.subTest(resolution=resolution):
                self.add("pnpm-lock.yaml", lock.replace(inline, resolution))
                root = self.stage("pnpm")
                self.assertEqual((root / ("registry" + self.resource)).read_bytes(), self.tarball)

    def test_pnpm_rejects_ambiguous_resolution_and_alternate_sources(self):
        lock = self.pnpm()
        checksum = sri(self.tarball)
        inline = "resolution: {integrity: " + checksum + "}"
        for resolution in ("resolution:\n      integrity: " + checksum + "\n      tarball: https://example.invalid/x",
                           "resolution:\n      integrity: " + checksum + "\n\n      # extra field\n      tarball: other",
                           "resolution:\n      integrity: " + checksum + "\n     tarball: other",
                           "resolution:\n      {\n        integrity: " + checksum + ",\n        tarball: other,\n      }",
                           "resolution:\n      {\n        integrity: " + checksum + ",",
                           "resolution: { integrity: sha1-bad }",
                           inline + "\n    " + inline):
            with self.subTest(resolution=resolution):
                self.add("pnpm-lock.yaml", lock.replace(inline, resolution))
                with self.assertRaises(DependencyArchiveError):
                    self.stage("pnpm")
        self.assertEqual(self.requests, [])

    def test_incomplete_npm_lock_explains_required_evidence_without_guessing_url(self):
        for field in ("resolved", "integrity"):
            lock = self.npm()
            del lock["packages"]["node_modules/example"][field]
            self.add("package-lock.json", json.dumps(lock))
            with self.assertRaisesRegex(DependencyArchiveError, field):
                self.stage("npm")
        self.assertEqual(self.requests, [])

    def test_pnpm_metadata_and_yarn_mirror(self):
        self.pnpm()
        root = self.stage("pnpm")
        self.assertEqual((root / ("registry" + self.resource)).read_bytes(), self.tarball)
        doc = json.loads((root / "registry.json").read_text())
        self.assertEqual(doc["example"]["versions"]["1.0.0"]["dist"]["integrity"], sri(self.tarball))
        self.add("yarn.lock", '# yarn lockfile v1\nexample@1.0.0:\n  version "1.0.0"\n'
                 f'  resolved "https://registry.yarnpkg.com{self.resource}#{"a" * 40}"\n  integrity {sri(self.tarball)}\n')
        self.assertEqual((self.stage("yarn") / "mirror/example-1.0.0.tgz").read_bytes(), self.tarball)
        self.content[(auto.NPM, "/example")] = b'{"versions":{"1.0.0":{"dist":{"integrity":"bad"}}},"time":{"1.0.0":"invalid"}}'
        with self.assertRaises(DependencyArchiveError):
            self.stage("pnpm")

    def pnpm(self):
        lock = f"""lockfileVersion: '9.0'
settings:
  autoInstallPeers: true
  excludeLinksFromLockfile: false

importers:
  .:
    dependencies:
      example:
        specifier: 1.0.0
        version: 1.0.0

packages:

  example@1.0.0:
    resolution: {{integrity: {sri(self.tarball)}}}

snapshots:
  example@1.0.0: {{}}
"""
        self.add("pnpm-lock.yaml", lock)
        self.content[(auto.NPM, "/example")] = json.dumps({
            "versions": {"1.0.0": {"dist": {"integrity": sri(self.tarball)}}},
            "time": {"1.0.0": "2022-03-01T00:00:00.000Z"},
        }).encode()
        return lock

    @unittest.skipUnless(os.environ.get("SSPKS_TEST_PNPM"), "Set SSPKS_TEST_PNPM to a local pnpm binary for loopback test")
    def test_install_on_container_loopback(self):
        lock = self.pnpm()
        directory = self.stage("pnpm")
        (self.home / "package.json").write_text(json.dumps(self.package))
        (self.home / "pnpm-lock.yaml").write_text(lock)
        (self.home / "pnpm").symlink_to(Path(os.environ["SSPKS_TEST_PNPM"]).resolve())
        script = (Path(__file__).resolve().parents[1] / "build-application.sh").read_text()
        block = script[script.index("install_locked_pnpm()"):script.index("build_maven()")]
        block = block.replace("/dependency-cache", str(directory)).replace("/output/", str(self.home) + "/")
        env = {**self.env, "CI": "true", "COREPACK_ENABLE_NETWORK": "0", "PATH": str(self.home) + ":" + self.env["PATH"],
               "HTTPS_PROXY":"http://127.0.0.1:1", "NO_PROXY":"127.0.0.1"}
        with subprocess.Popen(["bash", "-eu", "-c", block + "\ninstall_locked_pnpm"], env=env, cwd=self.home,
                              start_new_session=True) as process:
            try:
                self.assertEqual(process.wait(timeout=12), 0)
            finally:
                if process.poll() is None:
                    os.killpg(process.pid, signal.SIGTERM)
        self.assertTrue((self.home / "node_modules/example/package.json").exists())

    def buildkit_input(self, project, revision, *, allowed="rev1, rev2", policy=True, routes=True,
                       replay=False, directory="src", replacement=None, **options):
        step = dict(executor="buildkit-shell", image="approved", workDirectory=directory, autoToolchain="buildkit",
                    toolchainLock="linux/amd64;python=3.12.16", **options)
        task = dict(projectId=project, pipelineRevisionId=revision, replay=replay,
                    environmentPlan=dict(enabled=policy, baseImage=step["image"]))
        if replacement:
            step.update(image=replacement, _preflightBaseImage=step["image"])
        env = dict(self.env, SPK_WORKER_CACHE_SCOPE=revision, SPK_PROJECT_SCOPE=project,
                   SPK_WORKER_VERIFIED_TREE=self.tree, SPK_WORKER_STAGE_DEPENDENCIES="wheels")
        self.index += 1
        token = auto.SOURCE.set(task)
        try:
            target = auto.routes.Destination("@official", "https://" + auto.NPM, "", "@direct", False)
            with patch.dict(os.environ, SPK_BUILDKIT_PNPM_REVISIONS=allowed), patch.object(
                    auto.routes, "destinations", return_value=[target] if routes else None):
                prepare_buildkit_pnpm(step, self.workspace, self.index, "0" * 40, env, time.monotonic()+15,
                                      self.workspace / "install.log")
        finally:
            auto.SOURCE.reset(token)
        self.assertEqual(env["SPK_WORKER_STAGE_DEPENDENCIES"], "wheels")
        return Path(env["SPK_WORKER_PNPM_INPUT"]) if "SPK_WORKER_PNPM_INPUT" in env else None

    def test_buildkit_pnpm_requires_a_frozen_plan_route_and_explicit_revision(self):
        self.pnpm()
        for options in (dict(allowed="rev10"), dict(allowed="rev1,*"), dict(_preflightBaseImage="other"),
                        dict(policy=False), dict(routes=False), dict(replay=True),
                        dict(dependencyArchiveSha256="a"*64), dict(dependencyInput="archive"), dict(directory="other")):
            with self.subTest(options=options):
                self.assertIsNone(self.buildkit_input("application", "rev1", **options))
        self.add(".npmrc", "@internal:registry=https://private.example\n")
        self.assertIsNone(self.buildkit_input("application", "rev1"))
        self.assertFalse(self.requests)

    def test_buildkit_archive_and_pnpm_have_independent_verified_inputs(self):
        lock = self.pnpm()
        self.add("nested/pnpm-lock.yaml", lock)
        image = "sha256:" + "1" * 64
        destination = auto.routes.Destination("@official", "https://" + auto.NPM, "", "@direct", False)
        archives = self.home / "archives"
        archives.mkdir()
        for index, (revision, work) in enumerate((("alpha", "src"), ("beta", "src/nested")), 1):
            content = pack({"tools/data": revision.encode()})
            digest = sha(content)
            stored = archives / (digest + ".tar.gz")
            step = dict(executor="buildkit-shell", autoToolchain="buildkit", workDirectory=work,
                        image=image, artifactPath="out", command="docker buildx build .",
                        toolchainLock="linux/amd64;bash=5;docker=28;buildx=0.21",
                        dependencyArchiveSha256=digest)
            task = dict(projectId=revision, pipelineRevisionId=revision,
                        environmentPlan=dict(enabled=True, baseImage=image))
            env = dict(self.env, SPK_BUILD_DEPENDENCY_ARCHIVES=str(archives), SPK_WORKER_CACHE_SCOPE=revision,
                       SPK_PROJECT_SCOPE=revision, SPK_WORKER_VERIFIED_TREE=self.tree)

            def execute(number):
                return steps.execute_step(steps.STEP_EXECUTORS["buildkit-shell"], step, self.workspace,
                                          "0" * 40, self.home, env, None, lambda _: None,
                                          time.monotonic() + 20, number, {})

            def build(args, actual, fd, log_path):
                fixed = Path(actual["SPK_WORKER_STAGE_DEPENDENCIES"])
                registry = Path(actual["SPK_WORKER_PNPM_INPUT"])
                self.assertNotEqual(fixed, registry)
                self.assertEqual((fixed / "tools/data").read_bytes(), revision.encode())
                self.assertEqual((registry / "lock.sha256").read_text(), sha(lock.encode()))
                self.assertEqual((registry / ("registry" + self.resource)).read_bytes(), self.tarball)
                with tarfile.open(args[4], "w"):
                    pass

            token = auto.SOURCE.set(task)
            try:
                with self.subTest(revision=revision), patch.dict(os.environ, SPK_BUILDKIT_PNPM_REVISIONS=revision), \
                        patch.object(auto.routes, "destinations", return_value=[destination]), \
                        patch.object(steps, "run_build_command", side_effect=build) as run:
                    stored.write_bytes(b"broken")
                    self.requests.clear()
                    with self.assertRaisesRegex(DependencyArchiveError, "SHA-256 mismatch"):
                        execute(index)
                    self.assertFalse(self.requests)
                    run.assert_not_called()
                    stored.write_bytes(content)
                    execute(index)
                    self.assertIn((auto.NPM, self.resource), self.requests)
                    self.requests.clear()
                    execute(index + 2)
                    self.assertNotIn((auto.NPM, self.resource), self.requests)
                    self.assertEqual(run.call_count, 2)
                    self.assertEqual(step["dependencyArchiveSha256"], digest)
            finally:
                auto.SOURCE.reset(token)

    def test_buildkit_pnpm_survives_an_approved_preflight_replacement(self):
        self.pnpm()
        root = self.buildkit_input("lib", "rev1", replacement="selected")
        self.assertTrue((root / "runner.cjs").is_file())

    def test_buildkit_pnpm_uses_pinned_work_directory_and_preserves_wheels(self):
        lock = self.pnpm()
        self.add("client/pnpm-lock.yaml", lock)
        for project, revision, path in (("lib", "rev1", "src"), ("service", "rev2", "src/client")):
            root = self.buildkit_input(project, revision, directory=path)
            self.assertEqual((root / "lock.sha256").read_text(), sha(lock.encode()))
            self.assertEqual((root / ("registry" + self.resource)).read_bytes(), self.tarball)
            self.assertTrue((root / "runner.cjs").is_file())
        self.assertEqual(self.requests.count((auto.NPM, self.resource)), 2)

    @unittest.skipUnless(os.environ.get("SSPKS_TEST_PNPM"), "Requires local pnpm for frozen BuildKit install")
    def test_buildkit_loopback_rejects_changed_tree_then_installs_verified_inputs(self):
        lock = self.pnpm()
        root = self.buildkit_input("library", "rev1")
        (self.home / "package.json").write_text(json.dumps(self.package))
        (self.home / "pnpm").symlink_to(Path(os.environ["SSPKS_TEST_PNPM"]).resolve())
        env = {**self.env, "CI": "true", "COREPACK_ENABLE_NETWORK": "0", "PATH": str(self.home)+":"+self.env["PATH"],
               "HTTPS_PROXY": "http://127.0.0.1:1", "HTTP_PROXY": "http://127.0.0.1:1"}
        cmd = ["node", root / "runner.cjs", base64.b64encode(b"pnpm install --frozen-lockfile").decode()]
        for content in (lock + "\n", lock):
            (self.home / "pnpm-lock.yaml").write_text(content)
            proc = subprocess.run(cmd, cwd=self.home, env=env, capture_output=True, text=True, timeout=15)
            if content != lock:
                self.assertNotEqual(proc.returncode, 0)
                self.assertIn("differs from the approved source", proc.stderr)
            else:
                self.assertEqual(proc.returncode, 0, proc.stdout + proc.stderr)
            self.assertEqual((self.home / "node_modules/example/package.json").is_file(), content == lock)

    def test_uv_and_hashed_requirements_select_linux_wheels(self):
        filename = "demo-1.0-py3-none-any.whl"
        path = "/packages/aa/bb/" + "c" * 60 + "/" + filename
        wheel = b"wheel"
        url = "https://" + auto.WHEELS + path
        self.content[(auto.WHEELS, path)] = wheel
        self.add("uv.lock", f'''version=1
[[package]]
name="demo"
version="1.0"
source={{registry="https://pypi.org/simple"}}
wheels=[{{url="{url}",hash="sha256:{sha(wheel)}",size={len(wheel)}}}]
''')
        self.assertEqual((self.stage("python") / filename).read_bytes(), wheel)
        self.add("requirements.txt", f"demo==1.0 --hash=sha256:{sha(wheel)}\n")
        self.content[("pypi.org", "/pypi/demo/1.0/json")] = json.dumps({"urls": [
            {"url": url, "digests": {"sha256": sha(wheel)}, "packagetype": "bdist_wheel"}]}).encode()
        self.assertEqual((self.stage("pip") / filename).read_bytes(), wheel)
        self.add("requirements.txt", "demo>=1.0")
        with self.assertRaisesRegex(DependencyArchiveError, "exact requirements"):
            self.stage("pip")

    def test_python_requirements_lock_precedes_stale_text_and_does_not_silently_fall_back(self):
        filename = "demo-1.0-py3-none-any.whl"
        path = "/packages/aa/bb/" + "c" * 60 + "/" + filename
        wheel = b"fixed"
        self.content[(auto.WHEELS, path)] = wheel
        self.content[("pypi.org", "/pypi/demo/1.0/json")] = json.dumps({"urls": [{
            "url": "https://" + auto.WHEELS + path, "digests": {"sha256": sha(wheel)}, "packagetype": "bdist_wheel",
        }]}).encode()
        self.add("requirements.txt", "obsolete==1.0")
        self.add("requirements.lock", f"demo==1.0 --hash=sha256:{sha(wheel)}")
        for template in ("pip", "python"):
            self.assertEqual((self.stage(template) / filename).read_bytes(), wheel)
        self.add("requirements.txt", f"demo==1.0 --hash=sha256:{sha(wheel)}")
        self.add("requirements.lock", "obsolete>=1.0")
        for template in ("pip", "python"):
            with self.assertRaisesRegex(DependencyArchiveError, "exact requirements"):
                self.stage(template)

    def test_jvm_and_nuget_layouts(self):
        jar = "org/example/demo/1.0/demo-1.0.jar"
        self.content[(auto.CENTRAL, "/maven2/" + jar)] = b"demo"
        self.add(".mvn/dependencies.sha256", sha(b"demo") + "  " + jar)
        self.assertEqual((self.stage("maven") / jar).read_bytes(), b"demo")
        self.add("gradle/verification-metadata.xml",
                 '<verification-metadata><components><component group="org.example" name="demo" version="1.0">'
                 f'<artifact name="demo-1.0.jar"><sha256 value="{sha(b"demo")}"/></artifact>'
                 '</component></components></verification-metadata>')
        self.assertEqual((self.stage("gradle") / jar).read_bytes(), b"demo")
        self.add("packages.lock.json", "\ufeff" + json.dumps({"version": 1, "dependencies": {"net8.0": {
            "Demo": {"type": "Direct", "resolved": "1.0.0", "contentHash": sri(b"nuget")[7:]}}}}))
        self.nuget_registry(b"nuget")
        folder = self.stage("dotnet")
        self.assertEqual((folder / "nuget/demo.1.0.0.nupkg").read_bytes(), b"nuget")
        self.assertFalse((folder / ".sspks-nuget-content").exists())

    def nuget_registry(self, data):
        host = "api.nuget.org"
        source = "/v3-flatcontainer/demo/1.0.0/demo.1.0.0.nupkg"
        catalog = "/v3/catalog0/data/2023.11.14.13.49.43/demo.1.0.0.json"
        registration = (host, "/v3/registration5-gz-semver2/demo/1.0.0.json")
        entry = "https://" + host + catalog
        self.content[registration] = json.dumps({
            "catalogEntry": entry, "packageContent": "https://" + host + source}).encode()
        self.content[(host, catalog)] = json.dumps({
            "@id": entry, "id": "Demo", "version": "1.0.0", "packageHashAlgorithm": "SHA512",
            "packageHash": sri(data)[7:], "packageSize": len(data)}).encode()
        self.content[(host, source)] = data
        return registration, (host, source)

    def test_signed_nuget_pins_download_separately_and_requires_sdk_content_check(self):
        expected = sri(b"content")[7:]
        group = {"Demo": {"type": "Direct", "resolved": "1.0.0", "contentHash": expected}}
        self.add("packages.lock.json", json.dumps({"version": 1, "dependencies": {"net8.0": group, "net9.0": group}}))
        registration, package = self.nuget_registry(b"signed")
        folder = self.stage("dotnet")
        self.assertEqual((folder / ".sspks-nuget-content").read_text(), "demo.1.0.0.nupkg " + expected + "\n")
        self.assertEqual(self.requests.count(registration), 1)
        self.assertEqual(self.requests.count(package), 1)
        self.content[registration] = self.content[registration].replace(b"https://api.nuget.org/v3/", b"https://example.org/v3/")
        with self.assertRaisesRegex(DependencyArchiveError, "Untrusted NuGet"):
            self.stage("dotnet")
        _, package = self.nuget_registry(b"different")
        self.content[package] = b"corrupted"
        with self.assertRaisesRegex(DependencyArchiveError, "checksum mismatch"):
            self.stage("dotnet")

    def test_cargo_vendor_and_traversal(self):
        for file in ("demo-1.0.0/Cargo.toml", "demo-1.0.0/../bad"):
            archive = pack({file: b"example"})
            self.add("Cargo.lock", f'''version=4
[[package]]
name="demo"
version="1.0.0"
source="registry+https://github.com/rust-lang/crates.io-index"
checksum="{sha(archive)}"
''')
            self.content[("static.crates.io", "/crates/demo/demo-1.0.0.crate")] = archive
            if ".." in file:
                with self.assertRaisesRegex(DependencyArchiveError, "Unsafe crate"):
                    self.stage("cargo")
            else:
                root = self.stage("cargo") / "vendor/demo-1.0.0"
                self.assertEqual(json.loads((root / ".cargo-checksum.json").read_text())["files"]["Cargo.toml"], sha(b"example"))

    def test_go_hash_and_module_proxy(self):
        stream = io.BytesIO()
        name = "example.org/Demo@v1.0.0/demo.go"
        with zipfile.ZipFile(stream, mode="w") as archive:
            archive.writestr(name, b"example")
        self.content[(auto.GO, "/example.org/!demo/@v/v1.0.0.zip")] = stream.getvalue()
        self.content[(auto.GO, "/example.org/!demo/@v/v1.0.0.mod")] = b"module"
        self.add("go.sum", f"example.org/Demo v1.0.0 {h1(name, b'example')}\n"
                 f"example.org/Demo v1.0.0/go.mod {h1('go.mod', b'module')}\n")
        root = self.stage("go") / "go/example.org/!demo/@v"
        self.assertEqual((root / "v1.0.0.zip").read_bytes(), stream.getvalue())
        self.assertEqual(json.loads((root / "v1.0.0.info").read_text())["Version"], "v1.0.0")

    def central(self, path, value):
        for origin in (auto.CENTRAL, auto.CENTRAL_MIRROR):
            self.content[origin, "/maven2/" + path] = value

    def artifact(self, name, version="1.0", body=""):
        prefix = f"org/example/{name}/{version}/{name}-{version}"
        pom = (f'<project xmlns="http://maven.apache.org/POM/4.0.0"><groupId>org.example</groupId>'
               f"<artifactId>{name}</artifactId><version>{version}</version>{body}</project>")
        self.central(prefix + ".pom", pom.encode())
        self.central(prefix + ".jar", name.encode())
        return prefix

    def test_maven_overridden_bom_and_plugin_classpaths_are_independent(self):
        from sspks.build.sspks_maven import MavenResolver, Model, xml
        resolver = MavenResolver(lambda path: None)
        prerequisite = resolver.model(xml("<project><prerequisites><maven>3.0</maven></prerequisites></project>"))
        self.assertEqual(prerequisite.properties["project.prerequisites.maven"], "3.0")
        key = ("org.example", "api")
        for version in ("1", "2"):
            resolver.models[("org.example", "bom", version)] = Model(versions={key: version})
            resolver.models[(*key, version)] = Model()
        resolver.models[("org.example", "base", "1")] = resolver.model(xml("""
          <project><groupId>org.example</groupId><artifactId>base</artifactId><version>1</version>
          <properties><lib.version>1</lib.version></properties>
          <dependencyManagement><dependencies><dependency><groupId>org.example</groupId>
          <artifactId>bom</artifactId><version>${lib.version}</version><type>pom</type><scope>import</scope>
          </dependency></dependencies></dependencyManagement></project>"""))
        for version in ("2", "1"):
            model = resolver.model(xml(f"""<project><parent><groupId>org.example</groupId>
                <artifactId>base</artifactId><version>1</version></parent><artifactId>child</artifactId>
                <properties><lib.version>{version}</lib.version></properties></project>"""))
            self.assertEqual(model.versions[key], version)
        common = ("org.example", "common", "1")
        def dependency(name):
            return xml(f"<dependency><groupId>org.example</groupId><artifactId>{name}</artifactId><version>1</version></dependency>")
        resolver.models[common] = Model(dependencies=[dependency("api")])
        for version in ("1", "2"):
            plugin = ("org.example", "compiler", version)
            direct = dependency("common")
            import xml.etree.ElementTree as ET
            ET.SubElement(direct, "optional").text = "true"
            resolver.models[plugin] = Model(versions={key: version}, dependencies=[direct])
            resolver.artifact(plugin, "maven-plugin", "", {}, set(), 1)
        self.assertEqual({gav[2] for gav, *_ in resolver.resolved if gav[:2] == key}, {"1", "2"})

    def test_maven_stages_exact_provider_and_launcher_for_platform_tests(self):
        from sspks.build.sspks_maven import MavenResolver, Model
        resolver = MavenResolver(lambda path: None)
        resolver.defaults = lambda packaging, version: {("org.apache.maven.plugins", "maven-surefire-plugin"): "3.5.6"}
        resolver.load = lambda gav: Model()
        resolver.project("""<project><groupId>org.example</groupId><artifactId>app</artifactId><version>1</version>
            <dependencies><dependency><groupId>org.junit.platform</groupId><artifactId>junit-platform-engine</artifactId>
            <version>1.11.4</version><scope>test</scope></dependency></dependencies></project>""", "3.9.11")
        resolved = {gav for gav, *_ in resolver.resolved}
        self.assertIn(("org.apache.maven.surefire", "surefire-junit-platform", "3.5.6"), resolved)
        self.assertIn(("org.junit.platform", "junit-platform-launcher", "1.11.4"), resolved)

    def test_maven_static_pom_includes_parent_bom_transitive_and_default_plugins(self):
        bindings = b"""<component-set><components><component>
        <role-hint>jar</role-hint>
        <configuration><lifecycles><lifecycle><phases>
        <compile>org.example:compiler:1.0:compile</compile>
        <deploy>org.example:unused:1.0:deploy</deploy>
        </phases></lifecycle></lifecycles></configuration>
        </component></components></component-set>"""
        archive = io.BytesIO()
        with zipfile.ZipFile(archive, "w") as jar:
            jar.writestr("META-INF/plexus/default-bindings.xml", bindings)
        self.central("org/apache/maven/maven-core/3.9.9/maven-core-3.9.9.jar", archive.getvalue())
        parent = self.artifact("parent", body="""<packaging>pom</packaging><properties>
            <bom.version>1.0</bom.version></properties>""")
        bom = self.artifact("bom", body="""<packaging>pom</packaging>
            <dependencyManagement><dependencies><dependency>
            <groupId>org.example</groupId><artifactId>main</artifactId><version>2.0</version>
            </dependency></dependencies></dependencyManagement>""")
        main = self.artifact("main", "2.0", body="""<dependencies><dependency>
            <groupId>org.example</groupId><artifactId>child</artifactId><version>1.0</version>
            </dependency><dependency>
            <groupId>org.example</groupId><artifactId>testlib</artifactId><version>1.0</version><scope>test</scope>
            </dependency></dependencies>""")
        child = self.artifact("child")
        compiler = self.artifact("compiler", body="""<dependencyManagement><dependencies><dependency>
            <groupId>org.example</groupId><artifactId>testlib</artifactId><version>1.0</version><scope>test</scope>
            </dependency></dependencies></dependencyManagement><dependencies><dependency>
            <groupId>org.example</groupId><artifactId>testlib</artifactId>
            </dependency></dependencies>""")
        self.add("pom.xml", """<project>
            <parent><groupId>org.example</groupId><artifactId>parent</artifactId><version>1.0</version></parent>
            <repositories><repository><url>https://localhost/ignored/</url></repository></repositories>
            <dependencyManagement><dependencies><dependency>
            <groupId>org.example</groupId><artifactId>bom</artifactId><version>${bom.version}</version>
            <type>pom</type><scope>import</scope>
            </dependency></dependencies></dependencyManagement>
            <dependencies><dependency><groupId>org.example</groupId><artifactId>main</artifactId>
            </dependency></dependencies></project>""")
        cache = self.stage("maven", toolchainLock="linux/amd64;maven=3.9.9;jdk=21")
        for path in (main, child, compiler):
            self.assertTrue((cache / (path + ".jar")).is_file())
        for path in (bom, parent):
            self.assertTrue((cache / (path + ".pom")).is_file())
            self.assertFalse((cache / (path + ".jar")).exists())
        checksums = (cache / ".sspks-central.sha256").read_text()
        self.assertIn(sha(b"main") + "  " + main + ".jar", checksums)
        self.assertEqual({request[0] for request in self.requests}, {auto.CENTRAL, auto.CENTRAL_MIRROR})

    def test_gradle_locks_verify_against_both_origins_before_mount(self):
        item = self.artifact("demo")
        self.add("gradle.lockfile", "# Gradle dependency locks\norg.example:demo:1.0=compile,runtime\nempty=tests\n")
        self.content[auto.CENTRAL_MIRROR, "/maven2/" + item + ".jar"] = b"different"
        with self.assertRaisesRegex(DependencyArchiveError, "checksum mismatch"):
            self.stage("gradle")
        self.assertFalse(list(self.workspace.glob("stage-*-dependencies")))
        self.central(item + ".jar", b"demo")
        self.assertEqual((self.stage("gradle") / (item + ".jar")).read_bytes(), b"demo")

    def test_maven_transitive_range_materializes_index_after_dual_verification(self):
        self.add("pom.xml", """<project><packaging>pom</packaging>
            <dependencies><dependency><groupId>org.example</groupId><artifactId>bridge</artifactId>
            <version>1.0</version></dependency></dependencies></project>""")
        self.artifact("bridge", body="""<profiles><profile>
            <activation><jdk>[17,)</jdk></activation>
            <dependencies><dependency><groupId>org.example</groupId><artifactId>library</artifactId>
            <version>[2.5,2.6)</version></dependency></dependencies></profile></profiles>""")
        path = self.artifact("library", "2.5") + ".jar"
        self.content[auto.CENTRAL_MIRROR, "/maven2/" + path] = b"mismatch"
        lock = "linux/amd64;maven=3.10.3;jdk=21.0.1"
        with self.assertRaisesRegex(DependencyArchiveError, "checksum mismatch"):
            self.stage("maven", toolchainLock=lock)
        self.assertFalse(list(self.workspace.glob("stage-*-dependencies")))
        self.central(path, b"library")
        cache = self.stage("maven", toolchainLock=lock)
        index = cache / "org/example/library/maven-metadata-local.xml"
        self.assertIn("<version>2.5</version>", index.read_text())
        self.assertIn(sha(b"library") + "  " + path, (cache / ".sspks-central.sha256").read_text())
        self.assertFalse(any("metadata" in resource for _, resource in self.requests))

    def test_maven_dynamic_versions_extensions_and_dtd_fail_closed(self):
        for document in ("<!DOCTYPE foo><project/>", "<project><build><extensions/></build></project>",
                         """<project><dependencies><dependency><groupId>org.example</groupId>
                            <artifactId>demo</artifactId><version>1-SNAPSHOT</version></dependency>
                            </dependencies></project>"""):
            self.add("pom.xml", document)
            with self.assertRaises(DependencyArchiveError):
                self.stage("maven")
        self.assertEqual(self.requests, [])

    def test_limit_redirect_and_transient_errors(self):
        with patch.object(auto.http.client, "HTTPSConnection") as client:
            response = client.return_value.getresponse.return_value.__enter__.return_value
            deadline = time.monotonic() + 5
            for status in (301, 302, 403, 404, 429, 503):
                response.status = status
                with self.assertRaises(DependencyArchiveError) as raised:
                    REAL_FETCH(auto.NPM, self.resource, deadline, 1024, self.fail)
                self.assertEqual(isinstance(raised.exception, auto.DependencyFetchUnavailable), status in (429, 503))
            response.status = 200
            response.getheader.side_effect = ["identity", "1025"]
            with self.assertRaisesRegex(DependencyArchiveError, "size exceeds"):
                REAL_FETCH(auto.NPM, self.resource, deadline, 1024, self.fail)
            response.getheader.side_effect = ["identity", "4"]
            response.read1.side_effect = [b"body", b""]
            with self.assertRaisesRegex(DependencyArchiveError, "temporary dependency") as error:
                REAL_FETCH(auto.NPM, self.resource, deadline, 1024, unittest.mock.Mock(side_effect=OSError))
            self.assertNotIsInstance(error.exception, auto.DependencyFetchUnavailable)

    @unittest.skipUnless(os.environ.get("SSPKS_TEST_GRADLE"), "Set SSPKS_TEST_GRADLE to a local Gradle binary")
    def test_gradle_resolves_synthetic_dependency_offline(self):
        self.artifact("demo", body="<modelVersion>4.0.0</modelVersion>")
        self.add("gradle.lockfile", "org.example:demo:1.0=demo\n")
        directory = self.stage("gradle")
        script = (Path(__file__).resolve().parents[1] / "build-application.sh").read_text()
        block = script[script.index("automatic_cache()"):script.index("install_locked_pnpm()")]
        block = block.replace("/dependency-cache", str(directory)).replace("/output/", str(self.home) + "/")
        (self.home / "settings.gradle").write_text("rootProject.name = 'sample'\n")
        (self.home / "build.gradle").write_text("""
configurations { demo }
dependencies { demo "org.example:demo:1.0" }
tasks.register("verify") {
    def files = configurations.demo
    doLast { assert files.singleFile.text == "demo" }
}""")
        env = {**self.env, "SPK_TOOLCHAIN_LOCK": "linux/amd64;gradle=9;jdk=21"}
        if os.environ.get("JAVA_HOME"):
            env["JAVA_HOME"] = os.environ["JAVA_HOME"]
        subprocess.run(["bash", "-eu", "-c", block + '\nautomatic_cache\nexec "$1" --offline --no-daemon verify',
                        "test", os.environ["SSPKS_TEST_GRADLE"]], env=env, cwd=self.home, timeout=75, check=True)

    def test_pnpm_all_documents_filtered_by_target_and_conflicts_blocked(self):
        app = self.pnpm()
        manager = ("---\nlockfileVersion: '9.0'\npackages:\n  'tool@1.0':\n"
                   f"    resolution: {{integrity: {sri(b'tool')}}}\n    cpu: [arm64]\n    os: [linux]\n")
        lock = manager + "---\n" + app
        self.assertEqual(len(auto.pnpm_packages(lock)), 2)
        self.add("pnpm-lock.yaml", lock)
        self.content[auto.NPM, "/tool"] = json.dumps({
            "versions": {"1.0": {"dist": {"integrity": sri(b"tool")}}},
            "time": {"1.0": "2022-03-01T00:00:00.000Z"}}).encode()
        root = self.stage("pnpm")
        doc = json.loads((root / "registry.json").read_text())
        self.assertEqual(set(doc), {"tool", "example"})
        self.assertEqual(doc["tool"]["time"]["1.0"], "2022-03-01T00:00:00.000Z")
        self.assertFalse((root / "registry/tool/-/tool-1.0.tgz").exists())
        self.content[auto.NPM, "/tool/-/tool-1.0.tgz"] = b"tool"
        self.env["SPK_WORKER_TARGET_PLATFORM"] = "linux/arm64"
        root = self.stage("pnpm")
        self.assertEqual(set(json.loads((root / "registry.json").read_text())), {"tool", "example"})
        self.assertEqual((root / "registry/tool/-/tool-1.0.tgz").read_bytes(), b"tool")
        self.add("pnpm-lock.yaml", lock + manager.replace(sri(b"tool"), sri(b"other")))
        self.requests.clear()
        with self.assertRaisesRegex(DependencyArchiveError, "Conflicting pnpm"):
            self.stage("pnpm")
        self.assertFalse(self.requests)

    def test_http_connect_proxy_keeps_tls_origin_and_reuses_connections_within_stage(self):
        deadline = time.monotonic() + 10
        with patch.dict(os.environ, {"SPK_TOOLCHAIN_HTTPS_PROXY": "http://127.0.0.1:7890"}), \
                patch.object(auto.http.client, "HTTPSConnection") as client:
            response = client.return_value.getresponse.return_value.__enter__.return_value
            encoded = auto.gzip.compress(b'{"data":1}')
            response.status = 200
            response.getheader.side_effect = ["gzip", str(len(encoded)), "identity", "3"]
            response.read1.side_effect = [encoded, b"", b"abc", b""]
            result = bytearray()
            with auto.registry_connections():
                self.assertEqual(REAL_FETCH(auto.NPM, "/demo", deadline, 100, result.extend), len(encoded))
                REAL_FETCH(auto.NPM, self.resource, deadline, 100, result.extend)
                client.return_value.close.assert_not_called()
            self.assertEqual(result, b'{"data":1}abc')
            self.assertEqual(client.call_count, 1)
            self.assertEqual(client.call_args.args, ("127.0.0.1", 7890))
            self.assertTrue(client.call_args.kwargs["context"].check_hostname)
            client.return_value.set_tunnel.assert_called_once_with(auto.NPM, 443)
            client.return_value.close.assert_called_once()
            with self.assertRaises(DependencyArchiveError):
                REAL_FETCH("private.invalid", self.resource, deadline, 100, self.fail)
            self.assertEqual(client.call_count, 1)

    def test_invalid_or_authenticated_proxy_does_not_open_a_connection(self):
        with patch.object(auto.http.client, "HTTPSConnection") as client:
            for url in ("http://user:PRIVATE@proxy.test", "https://proxy.test", "http://proxy.test:65536",
                        "http://proxy.test:0", "http://proxy.test/path", "http://proxy.test?PRIVATE",
                        "http://proxy.test\n", "http://[no-address]", "http://proxy..invalid"):
                with patch.dict(os.environ, {"SPK_TOOLCHAIN_HTTPS_PROXY": url}):
                    with self.assertRaises(DependencyArchiveError) as raised:
                        REAL_FETCH(auto.NPM, self.resource, time.monotonic() + 5, 10, self.fail)
                    self.assertNotIn("PRIVATE", str(raised.exception))
            client.assert_not_called()

    def test_npm_compressed_metadata_cannot_exceed_expansion_limit(self):
        with patch.object(auto, "MAX_METADATA", 100), patch.object(auto.http.client, "HTTPSConnection") as client:
            response = client.return_value.getresponse.return_value.__enter__.return_value
            encoded = auto.gzip.compress(b"a" * 1024)
            response.status = 200
            response.getheader.side_effect = ["gzip", str(len(encoded))]
            response.read1.side_effect = [encoded, b""]
            with self.assertRaisesRegex(DependencyArchiveError, "Oversized"):
                REAL_FETCH(auto.NPM, "/demo", time.monotonic() + 5, 100, self.fail)

    def test_pnpm_stream_has_bounded_expansion_and_leaves_regular_metadata_limit_intact(self):
        stage = auto.Stage(self.workspace, self.home / "cache", time.monotonic() + 10)
        pinned = {"versions": {"1.0.0": {"dist": {"integrity": sri(self.tarball)}}}}
        with patch.object(auto, "fetch", REAL_FETCH), patch.object(auto, "MAX_METADATA", 300_000), \
                patch.object(auto.http.client, "HTTPSConnection") as client:
            response = client.return_value.getresponse.return_value.__enter__.return_value
            response.status = 200

            def serve(size):
                encoded = auto.gzip.compress(json.dumps({**pinned, "other": "x" * size}).encode())
                response.getheader.side_effect = ["gzip", str(len(encoded))]
                response.read1.side_effect = [encoded, b""]

            serve(550_000)
            self.assertEqual(stage.pnpm_metadata("demo", {"1.0.0"}), pinned)
            serve(550_000)
            with self.assertRaisesRegex(DependencyArchiveError, "Oversized"):
                stage.metadata(auto.NPM, "/demo")
            serve(950_000)
            self.assertEqual(stage.pnpm_metadata("demo", {"1.0.0"}), pinned)
            serve(1_250_000)
            with self.assertRaisesRegex(DependencyArchiveError, "Oversized"):
                stage.pnpm_metadata("demo", {"1.0.0"})
            self.assertFalse(auto.STREAMING_INDEX.get())

    def test_pypi_json_compression_is_bounded_and_does_not_apply_to_wheels(self):
        data = b'{"releases":{}}' + b' ' * 120
        encoded = auto.gzip.compress(data)
        with patch.object(auto.http.client, "HTTPSConnection") as client:
            response = client.return_value.getresponse.return_value.__enter__.return_value
            response.status = 200
            response.getheader.side_effect = ["gzip", str(len(encoded))] * 3
            response.read1.side_effect = [encoded, b"", encoded, b""]
            result = bytearray()
            deadline = time.monotonic() + 5
            REAL_FETCH("pypi.org", "/pypi/example/json", deadline, len(encoded), result.extend)
            self.assertEqual(result, data)
            with patch.object(auto, "MAX_METADATA", len(data) - 1), self.assertRaisesRegex(DependencyArchiveError, "Oversized"):
                REAL_FETCH("pypi.org", "/pypi/example/1.1/json", deadline, len(encoded), self.fail)
            with self.assertRaisesRegex(DependencyArchiveError, "rejected"):
                REAL_FETCH(auto.WHEELS, "/packages/demo.whl", deadline, len(encoded), self.fail)

    def test_python_wheels_match_abi_and_target_architecture(self):
        filenames = [
            "demo-1.0-cp311-cp311-manylinux_2_17_x86_64.whl",
            "demo-1.0-cp312-cp312-manylinux_2_17_x86_64.whl",
            "demo-1.0-cp311-abi3-manylinux_2_17_aarch64.whl",
            "demo-1.0-cp312-cp312-win_amd64.whl",
        ]
        wheels = []
        for name in filenames:
            path = "/packages/aa/bb/" + "c" * 60 + "/" + name
            self.content[(auto.WHEELS, path)] = name.encode()
            wheels.append('{url="https://' + auto.WHEELS + path + '",hash="sha256:' + sha(name.encode()) + '"}')
        self.add("uv.lock", 'version=1\n[[package]]\nname="demo"\nversion="1.0"\n'
                 'source={registry="https://pypi.org/simple"}\nwheels=[' + ",".join(wheels) + ']')
        for target, selected in (("linux/amd64", 1), ("linux/arm64", 2)):
            self.env["SPK_WORKER_TARGET_PLATFORM"] = target
            directory = self.stage("python", toolchainLock=target + ";python=3.12.1")
            self.assertEqual([p.name for p in directory.glob("*.whl")], [filenames[selected]])

    def test_cache_cannot_be_a_symlink_or_overwrite_existing_legacy_inputs(self):
        self.npm()
        (self.home / "auto-dependencies").symlink_to(self.workspace, target_is_directory=True)
        with self.assertRaisesRegex(DependencyArchiveError, "private Worker"):
            self.stage("npm")
        with self.assertRaisesRegex(DependencyArchiveError, "fixed archive"):
            self.stage("npm", dependencyArchiveSha256="a" * 64)
        with self.assertRaisesRegex(DependencyArchiveError, "BuildKit"):
            self.stage("npm", executor="buildkit-shell")
        self.assertEqual(self.requests, [])

    def pypi(self, name, version, payload, dependencies=(), requires_python=">=3.9", yanked=False):
        filename = f"{name.replace('-', '_')}-{version}-py3-none-any.whl"
        path = "/packages/aa/bb/" + "c" * 60 + "/" + filename
        self.content[auto.WHEELS, path] = payload
        item = {"packagetype": "bdist_wheel", "url": "https://" + auto.WHEELS + path,
                "size": len(payload), "digests": {"sha256": sha(payload)},
                "requires_python": requires_python, "yanked": yanked}
        project = "pypi.org", f"/pypi/{name}/json"
        releases = json.loads(self.content.get(project, b'{"releases":{}}'))
        releases["releases"][version] = [item]
        self.content[project] = json.dumps(releases).encode()
        self.content["pypi.org", f"/pypi/{name}/{version}/json"] = json.dumps({
            "info": {"name": name, "version": version, "requires_dist": dependencies,
                     "yanked": yanked, "requires_python": requires_python}, "urls": [item]}).encode()
        return filename

    def python_stage(self):
        return self.stage("python", toolchainLock="linux/amd64;python=3.12.10")

    def wheelhouse(self, requirements, *, version="3.12", **overrides):
        self.index += 1
        self.env.setdefault("SPK_WORKER_CACHE_SCOPE", "approved-revision")
        step = {"executor": "buildkit-shell", "toolchainLock": "linux/amd64;python=3.11.1", **overrides}
        return auto.stage_python_wheels(self.workspace, self.index, step, "a" * 40, self.env,
                                        time.monotonic() + 30, self.workspace / "log",
                                        requirements=requirements, python_version=version)

    @unittest.skipUnless(importlib.util.find_spec("pip"), "pip is required for the offline wheel integration")
    def test_buildkit_bootstrap_installs_with_offline_pip_after_registry_disappears(self):
        dist = "worker_fixture-1.0.dist-info/"
        wheel = self.zip_archive({
            "worker_fixture.py": b"answer = 123\n",
            dist + "METADATA": b"Metadata-Version: 2.1\nName: worker-fixture\nVersion: 1.0\n",
            dist + "WHEEL": b"Wheel-Version: 1.0\nRoot-Is-Purelib: true\nTag: py3-none-any\n",
            dist + "RECORD": b"",
        })
        name = self.pypi("worker-fixture", "1.0", wheel)
        pins = ["Worker_Fixture==1.0"]

        def prepare(index):
            step = {"executor": "buildkit-shell", "command": "# spk:python-wheels 3.12 " + pins[0] + "\nexit 0"}
            env = {**self.env, "SPK_WORKER_CACHE_SCOPE": "approved-project-revision"}
            prepare_wheels(step, self.workspace, index, "b" * 40, env, time.monotonic() + 30, self.workspace / "log")
            return Path(env["SPK_WORKER_STAGE_DEPENDENCIES"])

        first = prepare(1)
        self.assertEqual((first / name).read_bytes(), wheel)
        self.assertIn(sha(wheel), (first / ".sspks-python.sha256").read_text())
        with patch.object(auto, "fetch", side_effect=AssertionError("must be offline")):
            second = prepare(2)
        self.assertEqual(second, self.workspace / "stage-2-dependencies")
        self.assertEqual((second / name).read_bytes(), wheel)
        target = self.home / "isolated"
        subprocess.run([sys.executable, "-I", "-m", "pip", "--disable-pip-version-check", "--no-cache-dir",
                        "install", "--no-index", "--no-deps", "--ignore-installed", "--no-compile",
                        "--find-links", str(second), "--target", str(target), *pins],
                       check=True, stdout=subprocess.DEVNULL, timeout=15,
                       env={**self.env, "PIP_CONFIG_FILE": os.devnull})
        self.assertEqual((target / "worker_fixture.py").read_text(), "answer = 123\n")

    def test_buildkit_wheel_cache_isolates_revision_python_proxy_expiry_and_disabled_reuse(self):
        self.pypi("runtime", "1.0", b"wheel")
        pins = ["runtime==1.0"]
        self.wheelhouse(pins)
        metadata = ("pypi.org", "/pypi/runtime/1.0/json")
        self.wheelhouse(pins, version="3.13")
        self.env["SPK_WORKER_CACHE_SCOPE"] = "another-revision"
        self.wheelhouse(pins)
        with patch.dict(os.environ, SPK_TOOLCHAIN_HTTPS_PROXY="http://proxy.example:8080"):
            self.wheelhouse(pins)
        self.assertEqual(self.requests.count(metadata), 4)
        self.wheelhouse(pins)
        self.assertEqual(self.requests.count(metadata), 4)
        stale = time.time() - 3601
        for item in (self.home / "auto-dependencies").iterdir():
            os.utime(item, (stale, stale))
        with patch.object(auto, "fetch", side_effect=auto.DependencyAccessError("denied")) as fetch:
            with self.assertRaises(auto.DependencyAccessError):
                self.wheelhouse(pins)
            fetch.assert_called_once()
        self.wheelhouse(pins)
        token = auto.POLICY.set({"cacheEnabled": False})
        try:
            self.wheelhouse(pins)
            self.wheelhouse(pins)
        finally:
            auto.POLICY.reset(token)
        self.assertEqual(self.requests.count(metadata), 7)
        self.assertEqual([host for host, _ in self.requests[-4:]], ["pypi.org", auto.WHEELS] * 2)

    def test_buildkit_wheels_cache_repairs_corrupted_blob_and_metadata_separately(self):
        name = self.pypi("cli", "1.0", b"real")
        pins = ["cli==1.0"]
        self.wheelhouse(pins)
        blob, snapshot = sorted((self.home / "auto-dependencies").iterdir(), key=lambda p: p.stat().st_size)
        self.requests.clear()
        blob.write_bytes(b"fake")
        self.assertEqual((self.wheelhouse(pins) / name).read_bytes(), b"real")
        self.assertEqual([host for host, _ in self.requests], [auto.WHEELS])
        snapshot.write_bytes(b"bogus")
        self.assertEqual((self.wheelhouse(pins) / name).read_bytes(), b"real")
        self.assertEqual([host for host, _ in self.requests], [auto.WHEELS, "pypi.org"])

    def test_buildkit_bootstrap_requires_pinned_closure_and_rejects_wrong_target(self):
        self.pypi("bootstrap", "2.0", b"setup", ["helper>=1; python_version >= '3.12'"])
        self.pypi("helper", "1.2", b"helper")
        with self.assertRaisesRegex(DependencyArchiveError, "helper"):
            self.wheelhouse(["bootstrap==2.0"])
        self.assertNotIn(("pypi.org", "/pypi/helper/json"), self.requests)
        pins = ["bootstrap==2.0", "helper==1.2"]
        path = self.wheelhouse(pins)
        self.assertEqual(len(list(path.glob("*.whl"))), 2)
        failed = self.workspace / "stage-3-dependencies"
        self.env["SPK_WORKER_TARGET_PLATFORM"] = "linux/arm64"
        wheel = next(k for k in self.content if k[0] == auto.WHEELS)
        self.content[wheel] = b"bogus"
        with self.assertRaises(auto.DependencyIntegrityError):
            self.wheelhouse(pins)
        self.assertFalse(failed.exists())

    def test_buildkit_bootstrap_binary_wheels_use_declaration_instead_of_client_python(self):
        self.pypi("example-tool", "2.0", b"not-selected")
        key = "pypi.org", "/pypi/example-tool/2.0/json"
        data = json.loads(self.content[key])
        universal = data["urls"].pop()
        filenames = []
        for tags in ("cp312-cp312-manylinux_2_17_x86_64", "cp39-abi3-manylinux2014_x86_64",
                     "py3-none-musllinux_1_1_x86_64", "cp311-cp311-linux_x86_64", "py3-none-manylinux2014_aarch64"):
            filename = f"example_tool-2.0-{tags}.whl"
            filenames.append(filename)
            path = "/packages/aa/bb/" + "c" * 60 + "/" + filename
            payload = tags.encode()
            self.content[auto.WHEELS, path] = payload
            data["urls"].append(dict(universal, url="https://" + auto.WHEELS + path,
                                     size=len(payload), digests={"sha256": sha(payload)}))
        self.content[key] = json.dumps(data).encode()
        pins = ["example-tool==2.0"]
        for expected in (filenames[:3], filenames[:3], filenames[-1:]):
            if len(expected) == 1:
                self.env["SPK_WORKER_TARGET_PLATFORM"] = "linux/arm64"
            directory = self.wheelhouse(pins)
            self.assertEqual({p.name for p in directory.glob("*.whl")}, set(expected))
        self.assertEqual(len(self.requests), 6)

    def test_buildkit_bootstrap_refuses_unpinned_inputs_archive_overwrite_and_replay(self):
        for pins in ([], ["bootstrap"], [None], ["./test"], ["tool>=1"], ["tool==1.*"], ["-x==1"],
                     ["tool==1", "Tool==1"], ["https://example.org/pkg.whl"], ["tool==1; extra"]):
            with self.assertRaises(DependencyArchiveError):
                self.wheelhouse(pins)
        for override in ({"version": "latest"}, {"dependencyArchiveSha256": "f"*64}, {"executor": "shell"},
                         {"dependencyArchiveSha256": ""}, {"dependencyInput": ""}):
            with self.assertRaises(DependencyArchiveError):
                self.wheelhouse(["bootstrap==1.0"], **override)
        with patch.dict(os.environ, SPK_TOOLCHAIN_PUBLIC_ENABLED="false"), self.assertRaises(DependencyArchiveError):
            self.wheelhouse(["bootstrap==1.0"])
        token = auto.SOURCE.set({"replay": True})
        try:
            with self.assertRaises(DependencyArchiveError):
                self.wheelhouse(["bootstrap==1.0"])
        finally:
            auto.SOURCE.reset(token)
        self.assertFalse(self.requests)

    def test_pyproject_resolves_backend_runtime_and_transitive_for_locked_python(self):
        self.add("pyproject.toml", """[build-system]
requires = ["setuptools>=70.1,<80", "wheel"]
build-backend = "setuptools.build_meta"
[project]
name = "sample"
version = "1"
dependencies = ["demo[client]==2.1", "unused==2; sys_platform == 'win32'"]
""")
        expected = {
            self.pypi("setuptools", "75.1", b"build"),
            self.pypi("wheel", "1.0", b"wheel"),
            self.pypi("demo", "2.1", b"demo", ["lib>=2,<3; extra == 'client'", "docs; extra == 'docs'"]),
            self.pypi("lib", "2.1", b"lib"),
        }
        self.pypi("setuptools", "79.1", b"withdrawn", yanked=True)
        self.pypi("setuptools", "78.2", b"newer", requires_python=">=3.13")
        self.pypi("setuptools", "76.0rc1", b"preview")
        self.pypi("setuptools", "80.0", b"too new")
        directory = self.python_stage()
        self.assertEqual({p.name for p in directory.glob("*.whl")}, expected)
        self.assertNotIn(("pypi.org", "/pypi/demo/json"), self.requests)
        self.assertIn(sha(b"build"), (directory / ".sspks-python.sha256").read_text())

    def test_pyproject_locks_bare_runtime_names_and_keeps_transitive_constraints(self):
        self.add("pyproject.toml", """[build-system]
requires = ["builder"]
build-backend = "builder"
[project]
name = "application"
dynamic = ["version"]
dependencies = ["builder", "library", "unused; python_version < '3.10'"]
""")
        backend = self.pypi("builder", "4.0", b"backend", ["library<3"])
        library = self.pypi("library", "2.9", b"stable")
        self.pypi("library", "2.10", b"withdrawn", yanked=True)
        self.pypi("library", "3.0", b"conflict")
        cache = self.python_stage()
        self.assertEqual({p.name for p in cache.glob("*.whl")}, {backend, library})
        self.assertIn(f"{sha(b'stable')}  {library}", (cache / ".sspks-python.sha256").read_text())
        self.assertFalse(any("/pypi/unused" in path for _, path in self.requests))

    def test_pyproject_bare_runtime_keeps_explicit_locks_authoritative(self):
        self.add("pyproject.toml", '[project]\nname="another"\nversion="1"\ndependencies=["other"]')
        self.add("uv.lock", 'version=1\npackage=[]')
        with self.assertRaisesRegex(DependencyArchiveError, "lock does not satisfy"):
            self.python_stage()
        self.assertFalse(self.requests)

    def test_pyproject_bare_name_waits_for_constraints_from_pinned_consumers(self):
        self.add("pyproject.toml", """[build-system]
requires = ["backend"]
[project]
name = "sample-lib"
version = "2.0"
dependencies = ["common", "client==3.0"]
""")
        self.pypi("backend", "1.0", b"backend")
        self.pypi("client", "3.0", b"client", ["common<2"])
        wheel = self.pypi("common", "1.2", b"compatible")
        self.pypi("common", "2.0", b"incompatible")
        self.assertEqual((self.python_stage() / wheel).read_bytes(), b"compatible")
        self.assertNotIn(("pypi.org", "/pypi/common/2.0/json"), self.requests)

    def test_pyproject_keeps_existing_uv_runtime_and_prepares_unlocked_build_backend(self):
        self.add("pyproject.toml", """[build-system]
requires = ["backend==2.0"]
build-backend = "backend"
[project]
name = "sample"
dependencies = ["demo>=1.0"]
""")
        self.pypi("backend", "2.0", b"backend")
        filename = self.pypi("demo", "1.0", b"demo")
        url = json.loads(self.content["pypi.org", "/pypi/demo/1.0/json"])["urls"][0]["url"]
        self.add("uv.lock", f'''version=1
[[package]]
name="demo"
version="1.0"
source={{registry="https://pypi.org/simple"}}
wheels=[{{url="{url}",hash="sha256:{sha(b'demo')}"}}]
''')
        directory = self.python_stage()
        self.assertEqual((directory / filename).read_bytes(), b"demo")
        self.assertTrue((directory / "backend-2.0-py3-none-any.whl").exists())
        self.assertFalse(any("/pypi/demo" in path for _, path in self.requests))
        self.add("pyproject.toml", '[project]\ndependencies=["demo==2.0"]\n')
        with self.assertRaisesRegex(DependencyArchiveError, "lock does not satisfy"):
            self.python_stage()

    def test_pyproject_blocks_unverified_links_dynamic_inputs_and_wrong_digest(self):
        for document in ('[build-system]\nrequires=["tool @ https://private.invalid/tool.whl"]',
                         '[build-system]\nrequires=["demo"]\nbackend-path=["."]',
                         '[project]\ndynamic=["dependencies"]',
                         '[project]\nrequires-python=">=3.13"',
                         '[project]\ndependencies=["unlocked"]'):
            self.add("pyproject.toml", document)
            with self.assertRaises(DependencyArchiveError) as raised:
                self.python_stage()
            self.assertNotIn("private.invalid", str(raised.exception))
        self.assertFalse(self.requests)
        self.pypi("backend", "1.0", b"good")
        path = next(key for key in self.content if key[0] == auto.WHEELS)
        self.content[path] = b"evil"
        self.add("pyproject.toml", '[build-system]\nrequires=["backend==1.0"]')
        with self.assertRaisesRegex(DependencyArchiveError, "checksum mismatch"):
            self.python_stage()
        self.assertFalse(list(self.workspace.glob("stage-*-dependencies")))

    def test_gradle_accepts_only_simple_dependency_free_build_scripts_without_a_lock(self):
        self.add("settings.gradle", 'rootProject.name = "example"')
        for script in ("plugins { id 'java' }\ngroup = 'org.example'\nversion = '1.0'\nrepositories { mavenCentral() }",
                       'plugins { id("java-library") }\n dependencies { }', 'apply plugin: "java"'):
            self.add("build.gradle", script)
            self.assertIsNone(self.stage("gradle"))
        for script in ('plugins { id("third.party") version "1" }', 'dependencies { implementation("example:lib:1") }',
                       'apply from: "external.gradle"', 'def variable = "unknown"'):
            self.add("build.gradle", script)
            with self.assertRaisesRegex(DependencyArchiveError, "dependency lock"):
                self.stage("gradle")
        self.add("build.gradle", "plugins { java }")
        self.add("settings.gradle", 'include(":module")')
        with self.assertRaisesRegex(DependencyArchiveError, "dependency lock"):
            self.stage("gradle")
        self.assertFalse(self.requests)

    def synthetic_python_build(self, omit_runtime=False):
        if not importlib.util.find_spec("pip"):
            self.skipTest("pip is required for the offline build integration")
        # Only the test's own backend runs here. There is no checkout or package downloaded from a registry.
        backend = r'''
import pathlib
import zipfile

def build_wheel(wheel_directory, config_settings=None, metadata_directory=None):
    target = pathlib.Path(wheel_directory) / "sample-1.0-py3-none-any.whl"
    with zipfile.ZipFile(target, "w") as output:
        output.writestr("sample-1.0.dist-info/WHEEL", "Wheel-Version: 1.0\nRoot-Is-Purelib: true\nTag: py3-none-any\n")
        output.writestr("sample-1.0.dist-info/METADATA", "Metadata-Version: 2.1\nName: sample\nVersion: 1.0\nRequires-Dist: sample-runtime\n")
        output.writestr("sample.py", "from sample_runtime import answer\n")
        output.writestr("sample-1.0.dist-info/RECORD", "\n".join(path + ",," for path in output.namelist()))
    return target.name
'''
        if omit_runtime:
            backend = backend.replace("Requires-Dist: sample-runtime", r"Requires-Dist: sample-runtime\nRequires-Dist: pip")
        archive = io.BytesIO()
        directory = "sample_backend-1.0.dist-info/"
        with zipfile.ZipFile(archive, "w") as wheel:
            wheel.writestr("sample_backend.py", backend)
            wheel.writestr(directory + "METADATA", "Metadata-Version: 2.1\nName: sample-backend\nVersion: 1.0\n")
            wheel.writestr(directory + "WHEEL", "Wheel-Version: 1.0\nRoot-Is-Purelib: true\nTag: py3-none-any\n")
            wheel.writestr(directory + "RECORD", "\n".join(path + ",," for path in wheel.namelist()))
        self.pypi("sample-backend", "1.0", archive.getvalue())
        runtime = "sample_runtime-2.0.dist-info/"
        self.pypi("sample-runtime", "2.0", self.zip_archive({
            "sample_runtime.py": b"answer = 123\n",
            runtime + "METADATA": b"Metadata-Version: 2.1\nName: sample-runtime\nVersion: 2.0\n",
            runtime + "WHEEL": b"Wheel-Version: 1.0\nRoot-Is-Purelib: true\nTag: py3-none-any\n",
            runtime + "RECORD": b"sample_runtime.py,,\n",
        }))
        project = '[build-system]\nrequires=["sample-backend==1.0"]\nbuild-backend="sample_backend"\n'
        project += '[project]\nname="sample"\nversion="1.0"\ndependencies=["sample-runtime"]\n'
        self.add("pyproject.toml", project)
        cache = self.python_stage()
        (self.home / "pyproject.toml").write_text(project)
        (self.home / "pip.py").write_text('raise RuntimeError("unexpected source import")\n')
        script = (Path(__file__).resolve().parents[1] / "build-application.sh").read_text().replace("/dependency-cache", str(cache))
        env = {**self.env, "SPK_TOOLCHAIN_LOCK": "linux/amd64;python=3.12.10", "PYTHONNOUSERSITE": "1",
               "PATH": str(Path(sys.executable).parent) + ":" + self.env["PATH"]}
        if omit_runtime:
            # Simulate an incomplete build despite a populated mount and pip in the image.
            env["PIP_NO_DEPS"] = "1"
        return subprocess.run(["bash", "-eu", "-c", script, "test", "python", "dist", "payload"], env=env,
                              cwd=self.home, timeout=45, stdout=subprocess.PIPE, stderr=subprocess.STDOUT, text=True)

    def test_python_omitted_wheels_fail_before_copy_even_when_cached_or_installed(self):
        result = self.synthetic_python_build(omit_runtime=True)
        self.assertNotEqual(result.returncode, 0, result.stdout)
        self.assertIn("requires sample-runtime, which is not installed", result.stdout)
        self.assertIn("requires pip, which is not installed", result.stdout)
        self.assertNotIn("unbound variable", result.stdout)
        self.assertFalse((self.home / "payload").exists())

    def test_python_explicit_archive_and_custom_stage_keep_original_artifact_contract(self):
        cache = self.home / "dependencies"
        cache.mkdir()
        archive = self.home / "python3"
        archive.write_text("""#!/bin/bash
set -eu
[[ "$*" == "-m pip wheel --no-index --no-build-isolation --find-links "* ]] || exit 9
mkdir dist
echo archive > dist/result
""")
        archive.chmod(0o700)
        command = self.home / "command"
        command.write_text("mkdir output; echo custom > output/result\n")
        script = (Path(__file__).resolve().parents[1] / "build-application.sh").read_text()
        script = script.replace("/dependency-cache", str(cache)).replace("/stage-command", str(command))
        env = {**self.env, "PATH": f"{self.home}:{self.env['PATH']}", "SPK_TOOLCHAIN_LOCK": "linux/amd64;python=3.12"}
        for template, path, expected in (("python", "dist", "archive"), ("custom", "output", "custom")):
            if template == "custom":
                (cache / ".sspks-auto-v1").write_text("python\n")
                (cache / ".sspks-python.sha256").touch()
            subprocess.run(["bash", "-eu", "-c", script, "test", template, path, "payload"], env=env,
                           cwd=self.home, timeout=10, check=True)
            self.assertEqual((self.home / "payload" / path / "result").read_text().strip(), expected)

    def test_pip_build_isolation_installs_a_synthetic_backend_from_the_mount(self):
        result = self.synthetic_python_build()
        self.assertEqual(result.returncode, 0, result.stdout)
        self.assertIn("No broken requirements found", result.stdout)
        self.assertTrue((self.home / "payload/dist/sample-1.0-py3-none-any.whl").exists())
        self.assertFalse(any(p.name.startswith("sample_backend") for p in (self.home / "payload/dist").iterdir()))
        subprocess.run([sys.executable, "-IB", "-m", "pip", "--disable-pip-version-check", "install", "--no-index",
                        "--ignore-installed", "--no-cache-dir", "--target", "runtime", "--find-links", "payload/dist",
                        "sample==1.0"], env={**self.env, "PIP_CONFIG_FILE": os.devnull}, cwd=self.home, timeout=30,
                       check=True, stdout=subprocess.DEVNULL)
        subprocess.run([sys.executable, "-IBS", "-c", 'import sys; sys.path.insert(0, "runtime"); import sample; '
                        'assert sample.answer == 123'], cwd=self.home, check=True, timeout=10)


class ParallelLocksTest(unittest.TestCase):
    def test_parallel_context_budget_and_integrity_stop(self):
        import threading
        from contextvars import ContextVar
        route = ContextVar("sample_route", default="")
        route.set("private")
        for fail in (True, False):
            with tempfile.TemporaryDirectory() as tmp:
                root = Path(tmp)
                directory = root / "mount"
                directory.mkdir()
                stage = auto.Stage(directory, root / "objects", time.monotonic() + 30)
                gate = threading.Barrier(4, timeout=5)
                connections = set()
                bodies = [str(i).encode() for i in range(16)]
                for index, body in enumerate(bodies):
                    stage.add(auto.Blob(str(index), auto.NPM, "/a/-/a-" + str(index) + ".tgz", sha(body)))

                def download(host, key, deadline, limit, write, **options):
                    self.assertEqual(route.get(), "private")
                    connections.add(id(auto.CONNECTIONS.get()))
                    gate.wait()
                    value = int(key.split("-")[-1].split(".")[0])
                    write(b"wrong" if fail and not value else bodies[value])

                with patch.object(auto, "fetch", download):
                    if fail:
                        with self.assertRaises(auto.DependencyIntegrityError):
                            stage.finish("npm")
                        self.assertFalse((directory / "4").exists())
                        self.assertFalse((directory / ".sspks-auto-v1").exists())
                    else:
                        stage.finish("npm")
                        self.assertEqual(auto.MAX_TOTAL - sum(map(len, bodies)), stage.left)
                        self.assertEqual([p.read_bytes() for p in (directory / str(i) for i in range(16))], bodies)
                self.assertEqual(4, len(connections))
