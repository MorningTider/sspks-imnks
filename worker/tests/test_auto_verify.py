"""The ordinary Worker lease must complete a fresh, non-publishable SPK verification."""
import base64
import hashlib
import io
import json
import os
from pathlib import Path
import tarfile
import tempfile
from types import SimpleNamespace
import unittest
from unittest.mock import patch

from sspks.build import sspks_auto_dependencies as dependencies
from sspks.build import sspks_delivery as delivery
from sspks.runtime import worker, sspks_core
from sspks.sources.sspks_resources import POLICY


IMAGE = 'sha256:' + 'a' * 64


class AutoVerifyTest(unittest.TestCase):
    def setUp(self):
        tmp = tempfile.TemporaryDirectory()
        self.addCleanup(tmp.cleanup)
        self.root = Path(tmp.name).resolve()
        self.catalog = self.root / 'catalog.json'
        self.catalog.write_text(json.dumps({'images': {'node': IMAGE}}))
        env = patch.dict(os.environ, {'SPK_AUTO_VERIFY_CATALOG': str(self.catalog),
                                      'SPK_WORKER_TARGET_PLATFORM': 'linux/amd64', 'SPK_BUILDKIT_IMAGE': ''})
        env.start()
        self.addCleanup(env.stop)
        self.task = dict(id='abc', projectId='project-a', repository='https://github.com/group/alternate.git',
                         commitSha='a' * 40, pipelineRevisionId='revision', image='auto-verify', source='BRANCH',
                         resourceFetchSettings={'cacheEnabled': True})
        self.pipeline = dict(id='revision', projectId='project-a', schemaVersion=21, template='auto-verify',
                             image='auto-verify', serviceScript='#!/bin/sh\nexit 1\n', stages=[],
                             packageInfo='package="validation"\nversion="1.0-1"\narch="x86_64"\n'
                                         'sspks_verification_only="yes"\n')

    def test_schema_requires_valid_pins_and_preserves_buildkit_capabilities(self):
        with patch.object(worker, 'supports_pipeline', return_value=True), \
                patch.object(worker.importlib.util, 'find_spec', return_value=True):
            self.assertEqual(worker.worker_schema_version(), 21)
            with patch.dict(os.environ, {'SPK_BUILDKIT_IMAGE': IMAGE}), \
                    patch.object(worker.subprocess, 'run', return_value=SimpleNamespace(returncode=0)):
                self.assertEqual(worker.worker_schema_version(), 22)
                self.assertIn('snapshotter', worker.worker_capacity(22))
            for invalid in ['{}', '{"images":{"node":"tag:latest"}}', 'invalid']:
                self.catalog.write_text(invalid)
                self.assertEqual(worker.worker_schema_version(), 19)
            self.catalog.unlink()
            self.assertEqual(worker.worker_schema_version(), 19)

    def test_unapproved_inputs_never_start_a_checkout(self):
        with patch.object(delivery, 'checkout') as checkout:
            for task, recipe, extra in [({'commitSha': 'HEAD'}, {}, {}), ({'repository': 'https://user@github.com/o/r'}, {}, {}),
                                        ({'replay': True}, {}, {}), ({}, {'id': 'other'}, {}),
                                        ({}, {'serviceScript': 'echo run'}, {}), ({}, {'packageInfo': 'package="foo"'}, {}),
                                        ({}, {'schemaVersion': 20}, {}), ({}, {}, {'application_only': True}),
                                        ({}, {}, {'access': {'id': 'credential'}}), ({}, {}, {'source_archive': 'ref'})]:
                with self.subTest(task=task, recipe=recipe, extra=extra), self.assertRaises(ValueError):
                    worker.build({**self.task, **task}, self.root, lambda _: None, 0,
                                 {**self.pipeline, **recipe}, '1.0-2', **extra)
            checkout.assert_not_called()

    def test_claim_to_spk_and_runtime_proof(self):
        checkpoints = []
        payload = b'fixture'
        integrity = 'sha512-' + base64.b64encode(hashlib.sha512(payload).digest()).decode()
        pinned = json.dumps({'lockfileVersion': 3, 'packages': {
            '': {}, 'node_modules/addon': {'resolved': 'https://registry.npmjs.org/addon/-/addon-1.0.0.tgz',
                                           'integrity': integrity},
        }})

        def download(origin, path, limit, stream, **kw):
            stream.write(payload)

        def checkout(path, repo, commit):
            self.assertFalse(path.exists())
            self.assertEqual(commit, self.task['commitSha'])
            self.assertEqual(repo, self.task['repository'][len('https://github.com/'):].removesuffix('.git'))
            path.mkdir()
            return commit

        def prepare(ctx):
            self.assertFalse(POLICY.get()['cacheEnabled'])
            self.assertTrue(ctx.stage().is_relative_to(ctx.root))
            self.assertIn('0 cache hits', ctx.log.read_text())
            checkpoints.append('prepare')

        def isolated(ctx, script, output, **kwargs):
            checkpoints.append(script)
            if script == 'build':
                with tarfile.open(fileobj=output, mode='w') as archive:
                    info = tarfile.TarInfo('module.js')
                    info.size = 4
                    archive.addfile(info, io.BytesIO(b'test'))
                (ctx.root/'build.log').write_text('ok')
            else:
                with tarfile.open(kwargs['package'], 'r:') as archive:
                    self.assertIn(b'version="1.0-2"', archive.extractfile('INFO').read())
                    self.assertEqual(archive.extractfile('scripts/preinst').read(), b'#!/bin/sh\nexit 1\n')
                (ctx.root/'runtime.log').write_text(ctx.proof + '\n' if successful else 'no evidence')

        driver = SimpleNamespace(prepare=prepare, build=lambda _: 'build', smoke=lambda _: 'verify')
        with patch.object(delivery, 'checkout', side_effect=checkout), patch.object(delivery, 'source_bundle'), \
                patch.object(delivery, 'inspect_image', return_value={'node':'20.0.0'}), \
                patch.object(delivery, 'isolated', side_effect=isolated), \
                patch.dict(os.environ, {'SPK_CACHE_POOL': 'managed-test'}), \
                patch.object(dependencies, 'resource_cache_root', side_effect=AssertionError('shared pool read')), \
                patch.object(dependencies, 'read_lock', return_value=pinned), \
                patch.object(dependencies.Stage, 'download', side_effect=download) as network:
            for i, (repo, directory, successful) in enumerate([('group/alternate.git', '.', True),
                                                             ('test/sample', 'script/lib', True),
                                                             ('test/sample', 'script/lib', False)]):
                workspace = self.root / str(i)
                workspace.mkdir()
                self.task.update(repository='https://github.com/' + repo, projectId='p' + str(i),
                                 source=('BRANCH', 'DEFAULT_BRANCH', 'TAG')[i])
                self.pipeline.update(projectId=self.task['projectId'])
                plan = {'dir':directory, 'image':'node', 'tool':'npm'}
                checkpoints.clear()
                token = sspks_core.EXECUTION_PERMIT.set(lambda: checkpoints.append('fence'))
                try:
                    with patch.object(delivery, 'discover', return_value=(driver,plan)):
                        artifact, result = worker.execute_attempt(workspace, self.task, self.pipeline, '1.0-2', lambda: None, 0)
                finally:
                    sspks_core.EXECUTION_PERMIT.reset(token)
                self.assertEqual(network.call_count, i + 1)
                self.assertEqual(checkpoints, ['prepare','fence','build','verify'])
                self.assertEqual(result['actualImageId'], IMAGE)
                report = json.loads(sspks_core.stage_log_report(workspace,result['phaseTrace']).read_bytes())
                if successful:
                    self.assertEqual(report['validate-spk'].count('SPK_AUTO_VERIFY '), 1)
                    self.assertIn(f"SPK_AUTO_VERIFY {self.task['commitSha']} {delivery.digest(artifact)} SPK-PROBE-",
                                  report['validate-spk'])
                    self.assertIn(directory, report['prepare-toolchain'])
                    self.assertEqual(json.loads(report['prepare-toolchain'])['selection'], {})
                    self.assertIn('cacheScope=attempt', report['prepare-dependencies'])
                else:
                    self.assertIsNone(artifact)
                    self.assertEqual(result['failureStage'], 'validate-spk')
                    self.assertNotIn('SPK_AUTO_VERIFY ', report['validate-spk'])
