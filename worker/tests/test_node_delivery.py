"""Node delivery is driven by package conventions, independent of repository identity."""
import json
from pathlib import Path
import shutil
import subprocess
import tempfile
from types import SimpleNamespace
import unittest
from unittest.mock import patch

from sspks.build import sspks_node_delivery as delivery
from sspks.runtime.sspks_core import DependencyArchiveError


class NodeDeliveryTest(unittest.TestCase):
    def setUp(self):
        tmp = tempfile.TemporaryDirectory()
        self.addCleanup(tmp.cleanup)
        self.root = Path(tmp.name)

    def test_native_variants_require_matching_linux_binary_in_same_group(self):
        prefix = b'\x7fELF\x02\x01\x01' + bytes(11)
        for variant, machine in (('linux-x64', 62), ('linux-arm64', 183), ('darwin-x64', 0),
                                 ('win32-x64', 0)):
            (self.root / f'plugin-1.0-{variant}.node').write_bytes(prefix + machine.to_bytes(2, 'little'))
        (self.root / 'unrelated.node').write_text('other')
        self.assertEqual(delivery.select_payload(self.root, 'linux/amd64'), 3)
        self.assertEqual(sorted(p.name for p in self.root.iterdir()), ['plugin-1.0-linux-x64.node', 'unrelated.node'])
        (self.root / 'plugin-2.0-linux-arm64.node').write_bytes(prefix + bytes([183, 0]))
        with self.assertRaisesRegex(ValueError, 'native variant'):
            delivery.select_payload(self.root, 'linux/amd64')
        (self.root / 'plugin-2.0-linux-x64.node').write_bytes(prefix + bytes([183, 0]))
        with self.assertRaisesRegex(ValueError, 'native variant'):
            delivery.select_payload(self.root, 'linux/amd64')

    def manifest(self, data, folder=".", *, lock=None):
        path = self.root / folder
        path.mkdir(parents=True, exist_ok=True)
        (path / "package.json").write_text(json.dumps(data))
        if lock:
            (path / lock).touch()
        return delivery.plan(self.root)

    def test_production_closure_and_static_node_cli(self):
        result = self.manifest({"name":"first", "files":["lib"], "main":"lib/index.js"})
        self.assertEqual((result["tool"], result["command"], result["mode"]),
                         ("npm", "sspks:package", "module"))
        result = self.manifest({"name":"second", "files":["bin"], "bin":"./bin/run",
                                "scripts":{"start":"node ./bin/run"}}, lock="package-lock.json")
        self.assertEqual((result["entry"], result["mode"]), ("bin/run", "bin"))

    def test_nested_service_and_compiled_module(self):
        result = self.manifest({"scripts":{"start":"node --run serve", "serve":"node --import=tsx svc/a.ts",
                                          "compile":"tsc"}, "packageManager":"pnpm@10.1.1"},
                               "apps/web", lock="pnpm-lock.yaml")
        self.assertEqual((result["dir"], result["entry"], result["preload"], result["command"]),
                         ("apps/web", "svc/a.ts", "tsx", "sspks:app"))
        (self.root / "apps/web/pnpm-lock.yaml").unlink()
        result = self.manifest({"scripts":{"build":"tsc"}, "main":"./generated/library.mjs"},
                               "apps/web", lock="package-lock.json")
        self.assertEqual((result["artifact"], result["entry"]), ("generated", "generated/library.mjs"))

    def test_reject_ambiguous_or_unsafe_targets(self):
        self.assertIsNone(delivery.plan(self.root))
        for start in ("node ../a.js", "node /bin/run", "node ./a.js && node b", "node --inspect server.js"):
            with self.subTest(start=start), self.assertRaises(DependencyArchiveError):
                self.manifest({"scripts":{"start":start, "compile":"tsc"}}, lock="package-lock.json")
        with self.assertRaises(DependencyArchiveError):
            self.manifest({"scripts":{"build":"a","compile":"b"},"main":"lib/main.js"})
        with self.assertRaises(DependencyArchiveError):
            self.manifest({"name":"clash", "files":["lib"]}, lock="pnpm-lock.yaml")

    def test_engine_mismatch_is_terminal_before_download(self):
        target = self.manifest({"files":["dist"],"engines":{"node":">= 24.1.0"}})
        with self.assertRaises(DependencyArchiveError):
            delivery.prepare(SimpleNamespace(versions={"node":"22.1.0"}, plan=target))

    def test_empty_compiled_lock_still_uses_offline_install(self):
        target = self.manifest({"scripts":{"build":"tsc"}, "main":"app/index.js"}, lock="package-lock.json")
        ctx = SimpleNamespace(versions={"node":"22.1.0"}, plan=target, deps=self.root, stage=lambda:None)
        delivery.prepare(ctx)
        self.assertEqual((self.root / ".sspks-auto-v1").read_text(), "npm\n")
        self.assertFalse(delivery.smoke(ctx).startswith("cd app"))

    def test_manager_is_pinned_and_does_not_take_arbitrary_urls(self):
        manifest = {"scripts":{"compile":"tsc"}, "main":"dist/main.js"}
        for pin in ("pnpm@latest", "npm@1.0.0", "pnpm@https://invalid.example/tools.tgz"):
            with self.subTest(pin=pin), self.assertRaises(DependencyArchiveError):
                self.manifest({**manifest, "packageManager":pin}, lock="pnpm-lock.yaml")
        target = self.manifest({**manifest, "packageManager":"pnpm@10.1.1+sha512."+"a"*128})
        ctx = SimpleNamespace(versions={"node":"24.5.0"}, plan=target, deps=self.root, stage=lambda:None,
                              root=self.root, commit="a"*40, deadline=0, log=self.root / "test.log")
        with patch.object(delivery, "Stage") as registry:
            delivery.prepare(ctx)
            blob = registry.return_value.materialize.call_args.args[0]
            self.assertEqual((blob.resource, blob.algorithm, blob.digest),
                             ("/pnpm/-/pnpm-10.1.1.tgz", "sha512", "a"*128))

    @unittest.skipUnless(shutil.which("node"), "Node is required to test module execution")
    def test_http_redirects_stay_on_the_isolated_listener(self):
        probe = delivery._LOOPBACK + r"""
const env = {HOST:'127.0.0.1', PORT:'18080'};
const responses = {"/":"/app", "/app":"index.html"};
let count = 0;
async function fetch(url) {
    count++;
    if (url.origin !== 'http://127.0.0.1:18080' || url.username || url.password)
        throw Error("unexpected outbound request");
    const location = responses[url.pathname];
    return location ? new Response('', {status:302, headers:{location}}) : new Response('OK');
}
if (await (await homepage()).text() !== 'OK' || count !== 3) throw Error('local redirects failed');
for (const dest of ['//elsewhere.invalid/app','http://127.0.0.1:18081/','http://user@127.0.0.1:18080/']) {
    responses['/'] = dest;
    count = 0;
    await homepage().then(() => {throw Error('unexpected success')}, () => {});
    if (count !== 1) throw Error('unexpected cross-origin request');
}
"""
        subprocess.run(["node", "--input-type=module", "-e", probe], check=True, timeout=10)

    @unittest.skipUnless(shutil.which("node"), "Node is required to test module execution")
    def test_packaged_parser_called_twice_and_noop_cannot_pass(self):
        for directory in ("bundle", "generated"):
            module = self.root / directory / "api.mjs"
            module.parent.mkdir()
            target = self.manifest({"scripts":{"compile":"tsc"}, "main":f"./{directory}/api.mjs"},
                                   lock="package-lock.json")
            script = delivery.smoke(SimpleNamespace(plan=target))
            def execute(body):
                module.write_text(body)
                return subprocess.run(["bash", "-euo", "pipefail", "-c", script], cwd=self.root,
                                      text=True, capture_output=True, timeout=15)
            good = execute("export const parse = text => text.replaceAll('*', '');")
            self.assertEqual(good.returncode, 0, good.stderr)
            self.assertEqual(good.stdout.count("Node verified text parser"), 2)
            for body in ("export const parse = text => text;", "process.exit(0);"):
                self.assertNotEqual(execute(body).returncode, 0)
