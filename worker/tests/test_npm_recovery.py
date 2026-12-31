"""Regression cases for frozen Node package recovery."""
import base64
import hashlib
import json
from pathlib import Path
import shutil
import subprocess
import tempfile
import unittest
from unittest.mock import MagicMock

from sspks.build import sspks_auto_dependencies as auto
from sspks.runtime.sspks_core import DependencyArchiveError


def sri(data):
    return 'sha512-' + base64.b64encode(hashlib.sha512(data).digest()).decode()


class NodeRecoveryTests(unittest.TestCase):
    def test_github_npm_tarball_preserves_integrity(self):
        for coordinate in ('acme/editor', 'other/dependency'):
            entry = {'version': '1.0.0', 'resolved': f'https://github.com/{coordinate}/tarball/v1.0.0',
                     'integrity': sri(b'archive')}
            lock = {'lockfileVersion': 3, 'packages': {'': {}, 'node_modules/pkg': entry}}
            stage = MagicMock()
            auto.npm_lock(stage, json.dumps(lock))
            blob = stage.add.call_args.args[0]
            self.assertEqual((blob.origin, blob.resource), (auto.CODELOAD, f'/{coordinate}/legacy.tar.gz/v1.0.0'))
            self.assertEqual(blob.digest, hashlib.sha512(b'archive').hexdigest())
            for path in ('main', 'v1.0.0?secret=private', '../escape', 'v1.0.0#fragment'):
                entry['resolved'] = f'https://github.com/{coordinate}/tarball/{path}'
                with self.assertRaises(DependencyArchiveError):
                    auto.npm_lock(stage, json.dumps(lock))

    def test_runtime_only_lock_uses_strong_metadata_and_keeps_old_record(self):
        from sspks.build.sspks_npm import runtime_lock
        stage = MagicMock()
        stage.generated = {}
        old = 'sha1-' + base64.b64encode(hashlib.sha1(b'one', usedforsecurity=False).digest()).decode()
        data = {'name': 'leaf', 'version': '1.0.0',
                'dist': {'tarball': 'https://registry.npmjs.org/leaf/-/leaf-1.0.0.tgz',
                         'integrity': sri(b'one'), 'shasum': hashlib.sha1(b'one', usedforsecurity=False).hexdigest()}}
        stage.metadata.return_value = data
        project = {'name': 'root', 'version': '2.0.0', 'dependencies': {'leaf': '^1.0.0'}, 'files': ['lib']}
        packages = {'': project, 'node_modules/leaf': {'version': '1.0.0', 'integrity': old}}
        lock = {'lockfileVersion': 2, 'packages': packages}
        result = runtime_lock(stage, project, lock, '')
        self.assertEqual(result['packages']['node_modules/leaf']['integrity'], sri(b'one'))
        self.assertEqual(packages['node_modules/leaf']['integrity'], old)
        data['dist']['shasum'] = 'a' * 40
        with self.assertRaises(DependencyArchiveError):
            runtime_lock(stage, project, lock, '')

    def test_unlocked_runtime_uses_stable_non_deprecated_and_bound_candidates(self):
        from sspks.build.sspks_npm import runtime_lock
        stage = MagicMock()
        stage.generated = {}
        def record(name, v):
            return {'name':name, 'version':v, 'dist':{'integrity':sri(v.encode()),
                    'tarball':f'https://registry.npmjs.org/{name}/-/{name}-{v}.tgz'}}
        for name in ('leaf', 'alternative'):
            records = {v:record(name, v) for v in ('2.0.0', '1.3.5', '1.2.0', '1.5.0-beta.1')}
            records['1.3.5']['deprecated'] = 'obsolete'
            stage.metadata.return_value = {'name':name, 'versions':records}
            project = {'name':'root','version':'1.0.0','files':['lib'], 'dependencies':{name:'^1.1.0'}}
            lock = runtime_lock(stage, project, None, '')
            self.assertEqual(lock['packages']['node_modules/'+name]['version'],'1.2.0')
            with self.assertRaises(DependencyArchiveError):
                runtime_lock(stage, project, None, 'registry=https://untrusted.invalid')
            with self.assertRaises(DependencyArchiveError):
                runtime_lock(stage, project, None, 'min-release-age=30')
            for unsupported in ('latest', 'file:foo', '>=3.0.0', 'github:x/y'):
                project['dependencies'][name] = unsupported
                with self.assertRaises(DependencyArchiveError):
                    runtime_lock(stage, project, None, '')

    def test_registry_stream_keeps_only_locked_releases_and_rejects_invalid_input(self):
        import io
        from sspks.build.sspks_npm import selected_releases
        versions = {'1.0.0': {'description':'discard' * 32000}, '2.0.0':{'dist':{'integrity':sri(b'pkg')}}}
        payload = json.dumps({'other': ['test'], 'versions':versions, 'time':{'1.0.0':'a', '2.0.0':'b'}})
        selected = selected_releases(io.StringIO(payload), {'2.0.0'})
        self.assertEqual(selected, {'versions': {'2.0.0':versions['2.0.0']}, 'time':{'2.0.0':'b'}})
        for bad in (payload[:-2], payload + 'more', '{"time":{},"time":{}}', '{"versions":{"v":1,}}'):
            with self.assertRaises((DependencyArchiveError, ValueError)):
                selected_releases(io.StringIO(bad), {'v'})

    def test_runtime_closure_overrides_stale_dev_flags(self):
        from sspks.build.sspks_npm import runtime_lock
        stage = MagicMock()
        stage.generated = {}
        project = {'name': 'demo', 'version': '1.0.0', 'dependencies': {'root': '1.0.0'}, 'files': ['lib']}
        def package(name):
            return {'version': '1.0.0', 'resolved': f'https://registry.npmjs.org/{name}/-/{name}-1.0.0.tgz',
                    'integrity': sri(name.encode()), 'dev': True}
        lock = {'lockfileVersion': 3, 'packages': {'':project, 'node_modules/root':{**package('root'),
                  'dev':False, 'dependencies':{'child':'^1.0.0'}}, 'node_modules/child':package('child'),
                  'node_modules/tool':package('tool')}}
        result = runtime_lock(stage, project, lock, '')
        self.assertEqual(set(result['packages']), {'','node_modules/root','node_modules/child'})
        self.assertNotIn('dev', result['packages']['node_modules/child'])
        del lock['packages']['node_modules/child']
        with self.assertRaises(DependencyArchiveError):
            runtime_lock(stage, project, lock, '')

    def node_commands(self):
        if not shutil.which("node"):
            self.skipTest("Node is required for runtime packaging checks")
        source = (Path(__file__).resolve().parents[1] / "build-application.sh").read_text()
        return source[source.index("node_operation()"):source.index("build_npm()")]

    def test_application_package_only_includes_runtime_files(self):
        command = self.node_commands()
        with tempfile.TemporaryDirectory() as home:
            root = Path(home)
            for directory in ("dist", "backend", "sql/migrations", "shared"):
                (root / directory).mkdir(parents=True)
            (root / "dist/index.html").write_text("<html>")
            (root / "backend/main.js").write_text(
                'require("../shared/item"); const migration = `./sql/migrations/step${index}.sql`;')
            (root / "backend/.env").write_text("excluded")
            (root / "backend/test.js").write_text("excluded")
            (root / "shared/item.js").write_text("module.exports = 1")
            (root / "shared/other.js").write_text("excluded")
            (root / "sql/migrations/step1.sql").write_text("select 1")
            manifest = {"scripts":{"build":"build frontend","start":"node backend/main.js"}}
            (root / "package.json").write_text(json.dumps(manifest))
            script = command + """
node_script=sspks:app artifact=app automatic_tool=npm template=npm
node_operation
test "$node_operation_mode" = build
node_runtime
"""
            subprocess.run(["bash", "-eu", "-c", script], cwd=root, check=True)
            self.assertEqual({str(p.relative_to(root / "app")) for p in (root / "app").rglob("*") if p.is_file()},
                             {"package.json", "backend/main.js", "sql/migrations/step1.sql",
                              "dist/index.html", "shared/item.js"})
            manifest["scripts"]["sspks:app"] = "previous script"
            (root / "package.json").write_text(json.dumps(manifest))
            subprocess.run(["bash", "-eu", "-c", command +
                            '\nnode_script=sspks:app; node_operation; test -z "$node_operation_mode"'],
                           cwd=root, check=True)

    def check_runtime(self, project, contents, expected_error=None):
        mode = 'build' if 'start' in project.get('scripts', {}) else 'package'
        script = self.node_commands() + f'\nnode_operation_mode={mode}\nnode_runtime'
        with tempfile.TemporaryDirectory() as home:
            root = Path(home)
            (root / 'package.json').write_text(json.dumps(project))
            for name, text in contents.items():
                path = root / name
                path.parent.mkdir(exist_ok=True, parents=True)
                path.write_text(text)
            result = subprocess.run(['bash', '-eu', '-c', script], cwd=root, capture_output=True, text=True)
            if expected_error:
                self.assertNotEqual(result.returncode, 0)
                self.assertIn(expected_error, result.stderr)
            else:
                self.assertEqual(result.returncode, 0, result.stderr)
                self.assertIn('Verified Node runtime entries:', result.stdout)

    def test_runtime_requires_final_entry_main_and_cli_and_checks_without_execution(self):
        project = {'files': ['lib']}
        contents = {'lib/entry.js': "throw Error('must not execute')"}
        self.check_runtime(project, contents, 'index.js')
        self.check_runtime({**project, 'main': 'lib/missing.js'}, contents, 'missing.js')
        project['main'] = './lib/entry'
        self.check_runtime(project, contents)
        self.check_runtime({**project, 'bin': 'bin/missing'}, contents, 'Missing CLI entry')
        self.check_runtime({**project, 'bin': {'tool': 'lib/cli'}}, {**contents, 'lib/cli': 'let = ;'}, 'SyntaxError')
        project['scripts'] = {'start': 'node ./server/entry.js'}
        self.check_runtime(project, {**contents, 'server/entry.js': 'process.exit(1)'}, 'Missing application entry')
        project['scripts'] = {'start': 'node ./lib/entry.js'}
        self.check_runtime(project, contents)
        self.check_runtime(project, {'lib/entry.js': 'function broken('}, 'SyntaxError')

    def test_runtime_requires_local_production_modules_and_resolves_subpath_only_dependencies(self):
        project = {'files': ['index.js'], 'dependencies': {'helpers': '1.0.0'}}
        contents = {'index.js': "const demo = require('helpers/utility');"}
        self.check_runtime(project, contents, 'Missing production dependency')
        contents['node_modules/helpers/package.json'] = '{"name":"helpers","exports":{"./utility":"./tools.js"}}'
        self.check_runtime(project, contents, 'Cannot resolve production dependency')
        contents['node_modules/helpers/tools.js'] = "throw Error('do not load')"
        self.check_runtime(project, contents)
        # A dev checkout can contain a test module filtered out of the runtime projection.
        # Its resolution in the parent directory must never satisfy a runtime dependency.
        contents['node_modules/helpers/package.json'] = '{"name":"helpers","main":"test.js"}'
        contents['index.js'] = "const demo = require('helpers');"
        contents['node_modules/helpers/test.js'] = 'module.exports = 1'
        self.check_runtime(project, contents, 'Cannot resolve production dependency')
