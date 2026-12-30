"""Backward-compatible script backup fingerprints and per-scan cost."""
import hashlib
import json
import os
from pathlib import Path
import tempfile
import unittest
from unittest.mock import patch

from sspks.upgrade import sspks_upgrade as upgrade


def prior_signature(folder):
    """Previous helper's encoding for valid files and directories."""
    digest = hashlib.sha256()
    for root, dirs, files in os.walk(folder):
        dirs.sort()
        for name in dirs + sorted(files):
            path = Path(root) / name
            st = path.stat()
            info = [st.st_dev, st.st_ino, st.st_size, st.st_mtime_ns, st.st_ctime_ns]
            digest.update(json.dumps([str(path.relative_to(folder)), info]).encode())
    return digest.hexdigest()


class DirectorySignatureTests(unittest.TestCase):
    def setUp(self):
        temp = tempfile.TemporaryDirectory()
        self.addCleanup(temp.cleanup)
        self.state = Path(temp.name)

    def test_duplicate_preupgrade_preserves_initial_receipts_until_verification(self):
        policy = {'paths': [], 'rules': {'scriptBackup': {'pointer': '.copy', 'requiredEntries': ['files']}}}
        for phase in ('published', 'captured', 'pending'):
            with self.subTest(phase=phase), patch.object(upgrade, 'POLICY', policy):
                state = self.state / phase
                state.mkdir()

                def run(action, version='1.0'):
                    upgrade.lifecycle(state, 'Service', version, True, action, checked=True)

                run('preupgrade')
                (state / 'new/files').mkdir(parents=True)
                pointer = state / '.copy'
                pointer.write_text('new')
                if phase != 'published':
                    run('capture')
                if phase == 'pending':
                    run('postupgrade')
                record = upgrade.script_record(state, '1.0')
                pending = state / upgrade.PENDING
                original = record.read_bytes()
                with self.assertRaisesRegex(ValueError, '待验收'):
                    run('preupgrade')
                self.assertEqual(record.read_bytes(), original)
                self.assertEqual(pointer.read_text(), 'new')
                if phase == 'pending':
                    with self.assertRaisesRegex(ValueError, '待验收'):
                        run('preupgrade', '1.1')
                    self.assertEqual(pending.read_text(), 'Service/1.0')
                else:
                    if phase == 'published':
                        run('capture')
                    run('postupgrade')
                run('check')
                self.assertFalse(any(p.exists() for p in (pending, record, pointer, state / 'new')))

    def test_retry_before_pointer_changed_allows_historical_receipt(self):
        spec = {'pointer': '.copy', 'requiredEntries': ['files']}
        policy = {'paths': [], 'rules': {'scriptBackup': spec}}
        pointer = self.state / '.copy'
        pointer.write_text('previous')
        (self.state / 'previous/files').mkdir(parents=True)
        with patch.object(upgrade, 'POLICY', policy):
            for _ in range(2):
                upgrade.lifecycle(self.state, 'Service', '1.0', True, 'preupgrade')
            (self.state / 'new/files').mkdir(parents=True)
            pointer.write_text('new')
            for action in ('capture', 'postupgrade', 'check'):
                upgrade.lifecycle(self.state, 'Service', '1.0', True, action, checked=True)
        self.assertTrue((self.state / 'previous/files').exists())
        self.assertFalse((self.state / 'new').exists())

    def test_metadata_lookup_budget_and_old_digest(self):
        folder = self.state / 'snapshot'
        folder.mkdir()
        for i in range(64):
            (folder / f'sample-{i}').write_bytes(b'abc')
        expected = prior_signature(folder)
        with patch('os.stat', wraps=os.stat) as stats, patch('os.lstat', wraps=os.lstat) as lstats:
            self.assertEqual(upgrade.directory_signature(folder), expected)
        self.assertLessEqual(stats.call_count + lstats.call_count, 66)

    def test_old_and_new_scripts_share_directory_format_and_log_only_totals(self):
        for project, pointer, entry in [('Stream', '.copy', 'library'), ('Archive', 'current', 'settings')]:
            with self.subTest(project=project):
                state = self.state / project
                state.mkdir()
                spec = {'pointer': pointer, 'requiredEntries': [entry]}

                def phase(action):
                    policy = {'paths': [], 'rules': {'scriptBackup': spec}}
                    with patch.object(upgrade, 'POLICY', policy):
                        upgrade.lifecycle(state, project, '1', True, action, checked=True)

                phase('preupgrade')
                folder = state / 'new'
                for name in ('z', 'a/sub', 'a/empty'):
                    (folder / entry / name).mkdir(parents=True)
                for name in ('z/文档', 'b', 'a/.test', 'a/sub/private-name'):
                    (folder / entry / name).write_bytes(b'abc')
                (state / pointer).write_text('new')
                expected = prior_signature(folder)
                phase('capture')
                record = json.loads(upgrade.script_record(state, '1').read_text())
                self.assertEqual(record['entries'], expected)
                phase('postupgrade')
                phase('check')
                self.assertFalse(folder.exists())
                log = (state / upgrade.MANAGED / 'upgrade.log').read_text()
                self.assertNotIn('private-name', log)
                self.assertNotIn(str(state), log)
                for scan in ('capture-scan', 'check-scan'):
                    self.assertRegex(log, scan + r' entries=9 files=4 bytes=12 elapsed_ms=\d+')

    def test_identical_totals_do_not_allow_cleanup_after_nested_replacement(self):
        spec = {'pointer': '.copy', 'requiredEntries': ['files']}
        upgrade.track_script(self.state, '1', spec, True)
        folder = self.state / 'new'
        (folder / 'files/sub').mkdir(parents=True)
        item = folder / 'files/sub/item'
        item.write_text('abc')
        (self.state / '.copy').write_text('new')
        upgrade.track_script(self.state, '1', spec, False)
        changed = self.state / 'replacement'
        changed.write_text('xyz')
        changed.replace(item)
        with self.assertRaisesRegex(ValueError, '内容已变化'):
            upgrade.retire_script(self.state, '1', spec)
        self.assertEqual(item.read_text(), 'xyz')
        self.assertTrue(upgrade.script_record(self.state, '1').exists())
        self.assertTrue((self.state / '.copy').exists())

    def test_unsupported_entries_and_private_mode_fail_closed(self):
        folder = self.state / 'copy'
        folder.mkdir()
        payload = self.state / 'payload'
        payload.touch()
        item = folder / 'unsafe'
        for create in (lambda: item.symlink_to(payload), lambda: os.link(payload, item),
                       lambda: os.mkfifo(item), lambda: item.symlink_to(self.state)):
            create()
            with self.assertRaises(ValueError):
                upgrade.directory_signature(folder)
            item.unlink()
        item.touch()
        with patch('os.geteuid', return_value=item.stat().st_uid + 1), self.assertRaises(ValueError):
            upgrade.directory_signature(folder, private=True)
        with patch('os.getegid', return_value=item.stat().st_gid + 1), self.assertRaises(ValueError):
            upgrade.directory_signature(folder, private=True)

        with patch('sys.platform', 'linux'), patch('os.listxattr', return_value=['user.test'], create=True), \
                self.assertRaisesRegex(ValueError, '扩展属性'):
            upgrade.directory_signature(folder, private=True)

    def test_cross_device_and_unreadable_entries_are_not_skipped(self):
        item = self.state / 'nested'
        item.mkdir()
        stat = os.stat

        def different_device(path, **kwargs):
            info = stat(path, **kwargs)
            if Path(path) == item:
                values = list(info)
                values[2] += 1
                return os.stat_result(values)
            return info

        with patch('os.stat', side_effect=different_device), self.assertRaisesRegex(ValueError, '挂载点'):
            upgrade.directory_signature(self.state)
        with patch('os.scandir', side_effect=PermissionError()), self.assertRaises(PermissionError):
            upgrade.directory_signature(self.state)
