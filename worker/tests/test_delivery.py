"""Cold delivery must never use existing output, even on failed attempts."""
import tempfile
import unittest
from pathlib import Path
from unittest.mock import patch

from sspks.build import sspks_delivery as delivery


class DeliveryTest(unittest.TestCase):
    def test_standalone_trial_is_also_marked_verification_only(self):
        import io
        import tarfile
        from types import SimpleNamespace
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp).resolve()
            with tarfile.open(root / 'built.tar', 'w') as bundle:
                member = tarfile.TarInfo('app/main')
                member.size = 4
                bundle.addfile(member, io.BytesIO(b'test'))
            work = root / 'pack'
            work.mkdir()
            delivery.pack(SimpleNamespace(root=root, metadata=None, driver=object()), root/'built.tar', work)
            with tarfile.open(root / 'trial.spk', 'r:') as package:
                self.assertIn(b'sspks_verification_only="yes"', package.extractfile('INFO').read())

    def test_isolated_sources(self):
        with tempfile.TemporaryDirectory() as tmp:
            repo = Path(tmp) / "source"
            repo.mkdir()
            with self.assertRaises(FileExistsError):
                delivery.checkout(repo, "org/repo", "HEAD")

    def test_reject_unsafe_identity_and_mutable_ref(self):
        for repo, ref in [("../repo", "HEAD"), ("org/x?a", "HEAD"), ("org/a", "-f"), ("org/b", "latest")]:
            with self.subTest(repo=repo), self.assertRaises(ValueError):
                delivery.validate_source(repo, ref)
        delivery.validate_source("other-org/module.name", "f"*40)
        delivery.validate_source("org/alternate", "HEAD")

    def test_local_catalog_preserves_order_and_fails_closed(self):
        first, second = 'sha256:' + 'a'*64, 'sha256:' + 'b'*64
        catalog = {'images':{'golang':[first, second]}}
        entry = {'tool':'go','image':'golang','requirements':['>=1.24']}
        with patch.object(delivery, 'inspect_image', side_effect=[{'go':'1.23.5'}, {'go':'1.24.1'}]):
            self.assertEqual(delivery.select_image(entry,catalog,None)[0], second)
        with patch.object(delivery, 'inspect_image', return_value={'go':'1.23.5'}):
            with self.assertRaisesRegex(ValueError,'No approved'):
                delivery.select_image(entry,catalog,None)
        with patch.object(delivery, 'inspect_image', return_value={'go':'1.25.3'}) as inspect:
            self.assertEqual(delivery.select_image(entry,catalog,None)[0], first)
            inspect.assert_called_once()

    def test_manifest_controls_identity_not_owner(self):
        for name, floor in [('gamma-trial','3.10'), ('alternate','3.13')]:
            with tempfile.TemporaryDirectory() as tmp:
                root = Path(tmp).resolve()
                (root/'pyproject.toml').write_text(f'[project]\nname="{name}"\nrequires-python=">={floor}"')
                (root/'package.json').write_text('{"private":true}')
                spec = delivery.discover(root)[1]
                self.assertEqual(spec['name'], name)
                self.assertEqual(spec['requirements'], ['>='+floor])
                (root/'pom.xml').write_text('<project/>')
                with self.assertRaisesRegex(ValueError,'Competing'):
                    delivery.discover(root)

    def test_unknown_inputs_are_not_replaced_with_defaults(self):
        with tempfile.TemporaryDirectory() as tmp:
            folder = Path(tmp).resolve()
            with self.assertRaises(ValueError):
                delivery.discover(folder)
            with self.assertRaises(ValueError):
                delivery.batch([{'repository':'a/name','entry':'custom'}], {}, folder/'out')
            with self.assertRaises(ValueError):
                delivery.batch(['a/name','a/name'], {}, folder/'out')
            with self.assertRaises(FileExistsError):
                delivery.batch(['a/name'],{},folder)
            with self.assertRaises(ValueError):
                delivery.container('tool:latest')
            with self.assertRaises(ValueError):
                delivery.safe_dir(folder,'..')

    def test_symlink_and_traversal_outputs_are_never_extracted(self):
        import io
        import tarfile
        with tempfile.TemporaryDirectory() as tmp:
            for name, kind in [('../alternate',tarfile.REGTYPE),('/bad',tarfile.REGTYPE),
                               ('payload',tarfile.SYMTYPE),('payload',tarfile.LNKTYPE)]:
                buf = io.BytesIO()
                with tarfile.open(fileobj=buf,mode='w') as archive:
                    entry = tarfile.TarInfo(name)
                    entry.type = kind
                    archive.addfile(entry)
                buf.seek(0)
                with tarfile.open(fileobj=buf) as source, self.assertRaises(ValueError):
                    delivery.regular_files(source, Path(tmp))

    def test_source_failure_does_not_skip_following_project_or_pass(self):
        import json
        with tempfile.TemporaryDirectory() as tmp, patch.object(delivery,'checkout',side_effect=ValueError('invalid ref')) as pull:
            root = Path(tmp)/'new'
            self.assertEqual(delivery.batch(['org/one','org/two'],{},root),1)
            self.assertEqual(pull.call_count, 2)
            report = json.loads((root/'result.json').read_text())
            self.assertEqual(report['passed'],0)
            self.assertTrue(all(row['failedAt']=='fetching' for row in report['projects']))

    def test_zip_and_tar_only_include_tracked_source(self):
        import tarfile
        import zipfile
        from types import SimpleNamespace
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp).resolve()
            src = root/'src'
            src.mkdir()
            (src/'main.txt').write_text('tracked')
            (src/'not-in-git.txt').write_text('not part of the source')
            for fmt in ('tar','zip'):
                with patch.object(delivery,'git',side_effect=['f'*40,'','main.txt\0']):
                    task = SimpleNamespace(src=src, commit='f'*40, driver=SimpleNamespace(SOURCE_FORMAT=fmt), submodules={})
                    bundle = root/f'test.{fmt}'
                    delivery.source_bundle(task,bundle)
                    if fmt=='zip':
                        with zipfile.ZipFile(bundle) as files:
                            self.assertEqual(files.namelist(),['main.txt'])
                    else:
                        with tarfile.open(bundle) as files:
                            self.assertEqual(files.getnames(),['main.txt'])

    def test_package_requires_runtime_success_after_reopening(self):
        import json
        from types import SimpleNamespace
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp).resolve()
            driver = SimpleNamespace(build=lambda _: 'build', smoke=lambda _: 'run')
            context = SimpleNamespace(root=root, driver=driver)
            def fail_runtime(ctx, command, stream, **kw):
                if 'bundle' in kw:
                    (ctx.root/'build.log').write_text('built')
                else:
                    raise RuntimeError('No application response')
            states=[]
            with patch.object(delivery,'isolated',side_effect=fail_runtime), patch.object(delivery,'source_bundle'), \
                    patch.object(delivery,'pack',return_value={'sha256':'f'*64}):
                with self.assertRaisesRegex(RuntimeError,'No application response'):
                    delivery.build_verify(context,lambda state,**fields: states.append(state))
            self.assertEqual(states,['building','packaging','verifying'])

    def test_production_credentials_and_cache_are_not_used(self):
        import os
        with patch.dict(os.environ,{'SPK_CACHE_POOL':'existing'}):
            with self.assertRaisesRegex(ValueError,'shared cache'):
                delivery.batch(['org/new'], {}, Path('unused'))
        cmd=delivery.container('sha256:'+'b'*64)
        for flag in ('--network=none','--read-only','--cap-drop=ALL','--user=1000:1000'):
            self.assertIn(flag,cmd)
        self.assertNotIn('/var/run/docker.sock',' '.join(cmd))

    def test_fetch_retries_only_diagnosed_interruptions(self):
        import subprocess
        for failure, attempts in [(b'early EOF',3),(b'curl 92 HTTP/2 stream',3),
                                  (b'LibreSSL SSL_connect: SSL_ERROR_SYSCALL in connection',3),
                                  (b'CONNECT tunnel failed, response 502',3),
                                  (b'CONNECT tunnel failed, response 407; early EOF',1),
                                  (b'curl 60; SSL_read: SSL_ERROR_SYSCALL',1),
                                  (b'unknown certificate error',1),
                                  (b'authentication failed; early EOF',1),
                                  (b'certificate verify failed; early EOF',1),
                                  (b'returned error: 404',1)]:
            with self.subTest(failure=failure), tempfile.TemporaryDirectory() as tmp:
                error = subprocess.CalledProcessError(128, 'git', stderr=failure)
                with patch.object(delivery,'git',side_effect=[None]+[error]*attempts) as git, \
                        patch.object(delivery.time,'sleep') as sleep, self.assertRaises(RuntimeError):
                    delivery.checkout(Path(tmp)/'src','example/test','HEAD')
                self.assertEqual(git.call_count,1+attempts)
                self.assertEqual(sleep.call_count,attempts-1)

    def test_opaque_anonymous_fetch_rechecks_same_origin_and_pins_retry(self):
        import subprocess
        failure = subprocess.CalledProcessError(128, 'git', stderr=b'unknown connection on port 443')
        for ref in ['HEAD', 'b'*40]:
            expected = 'a'*40 if ref == 'HEAD' else ref
            with tempfile.TemporaryDirectory() as tmp, patch.object(delivery.time,'sleep'), \
                    patch.object(delivery,'git',side_effect=['',failure,'a'*40+'\tHEAD','',expected]) as git:
                result = delivery.fetch_revision(Path(tmp)/'src','sample/group',ref)
                self.assertEqual(result,expected)
                before,check,after = [c.args for c in git.call_args_list[1:4]]
                self.assertEqual(check[1], 'ls-remote')
                self.assertEqual(check[-2],before[-2])
                self.assertEqual(check[-2],after[-2])
                self.assertEqual(after[-1], expected)
        for calls in [['',failure,'bad ref'], ['',failure,'a'*40+'\tHEAD',failure],
                      ['',failure,'a'*40+'\tHEAD','','c'*40]]:
            with tempfile.TemporaryDirectory() as tmp, patch.object(delivery.time,'sleep'), \
                    patch.object(delivery,'git',side_effect=calls) as git, self.assertRaises((ValueError,RuntimeError)):
                delivery.fetch_revision(Path(tmp)/'src','sample/second','HEAD')

    def test_revision_change_stops_before_packaging(self):
        from types import SimpleNamespace
        with tempfile.TemporaryDirectory() as tmp:
            task=SimpleNamespace(driver=object(),src=Path(tmp),commit='a'*40)
            with patch.object(delivery, 'git', return_value='c'*40), self.assertRaisesRegex(ValueError,'revision'):
                delivery.source_bundle(task,Path(tmp)/'trial.tar')

    def test_invalid_metadata_is_isolated_to_one_job(self):
        import json
        with tempfile.TemporaryDirectory() as tmp:
            output=Path(tmp)/'batch'
            with patch.object(delivery,'checkout',return_value='a'*40), \
                    patch.object(delivery,'Trial',side_effect=AttributeError('untrusted data')):
                self.assertEqual(delivery.batch(['demo/x','other/y'],{},output),1)
            summary=json.loads((output/'result.json').read_text())
            self.assertEqual([p['reason'] for p in summary['projects']],['AttributeError']*2)

    def test_only_recoverable_images_can_fail_over(self):
        first, other='sha256:'+'a'*64,'sha256:'+'b'*64
        plan={'image':'node', 'engine':'>=20'}
        catalog={'images':{'node':[first,other]}}
        with patch.object(delivery,'inspect_image',side_effect=[delivery.IncompatibleImage(),{'node':'22.1.0'}]):
            self.assertEqual(delivery.select_image(plan,catalog,None)[0],other)
        catalog['images']['node'][0]='registry.example/runtime@'+first
        with patch.object(delivery,'prepare_image',return_value={'failure':'VERIFY_FAILED'}), \
                patch.object(delivery,'inspect_image') as inspect, self.assertRaisesRegex(ValueError,'VERIFY_FAILED'):
            delivery.select_image(plan,catalog,None)
        inspect.assert_not_called()

    def test_clean_exit_without_completed_probe_is_rejected(self):
        from types import SimpleNamespace
        driver = SimpleNamespace(build=lambda _: 'build', smoke=lambda _: 'verify')
        for log in (b'', b'program exited successfully\n', b'SPK-PROBE-previous\n'):
            with self.subTest(log=log), tempfile.TemporaryDirectory() as tmp:
                root = Path(tmp)
                (root/'build.log').write_text('completed')
                (root/'runtime.log').write_bytes(log)
                ctx = SimpleNamespace(root=root, driver=driver)
                with patch.object(delivery, 'isolated'), patch.object(delivery, 'source_bundle'), \
                     patch.object(delivery, 'pack', return_value={'sha256':'f'*64}), \
                     self.assertRaisesRegex(RuntimeError, 'unique completed probe'):
                    delivery.build_verify(ctx, lambda *args, **kw: None)

    def test_git_tree_is_pinned_and_only_regular_files_are_accepted(self):
        rows = ('100644 blob ' + 'a'*40 + '\tlib/one.php\0'
                '100755 blob ' + 'b'*40 + '\tother.php\0'
                '120000 blob ' + 'c'*40 + '\tredirect\0')
        with tempfile.TemporaryDirectory() as tmp:
            for repo in ['demo/utils','another-org/reader']:
                with patch.object(delivery, 'git', side_effect=['','','f'*40,rows]) as cmd:
                    files = delivery.dependency_tree(Path(tmp), repo, 'f'*40)
                    self.assertEqual(files, {'lib/one.php':'a'*40, 'other.php':'b'*40})
                    self.assertIn('--filter=blob:none', cmd.call_args_list[1].args)
                    self.assertEqual(cmd.call_args_list[1].args[-1], 'f'*40)
                    self.assertEqual(cmd.call_args.args[-1], 'f'*40)
                with patch.object(delivery,'git',side_effect=['','','d'*40]),self.assertRaisesRegex(ValueError,'mismatch'):
                    delivery.dependency_tree(Path(tmp),repo,'f'*40)
                with self.assertRaisesRegex(ValueError,'pinned'):
                    delivery.dependency_tree(Path(tmp),repo,'HEAD')
