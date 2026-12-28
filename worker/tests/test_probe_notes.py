"""Check SiYuan evidence handling without reading an actual workspace."""
import io
import secrets
import tarfile
import tempfile
import unittest
from pathlib import Path
from unittest.mock import patch

from sspks.acceptance import sspks_probe_steps as probe
from sspks.acceptance.sspks_app_probe import EXTENSIONS


SPEC = EXTENSIONS["siyuan-native"]


class SiyuanProbeTests(unittest.TestCase):
    def setUp(self):
        tmp = tempfile.TemporaryDirectory()
        self.addCleanup(tmp.cleanup)
        self.state = Path(tmp.name).resolve()
        self.access = secrets.token_hex(16)
        self.archive = self.state / "preupgrade.tar"

    def backup(self, *, extra=None):
        with tarfile.open(self.archive, "w") as archive:
            for folder in ("workspace", "home"):
                member = tarfile.TarInfo(folder)
                member.type = tarfile.DIRTYPE
                archive.addfile(member)
            body = (self.access + "\n").encode()
            member = tarfile.TarInfo("access-code")
            member.size = len(body)
            archive.addfile(member, io.BytesIO(body))
            if extra is not None:
                archive.addfile(extra)

    def test_restore_requires_original_access_code_and_known_entries(self):
        self.backup()
        probe.extract(self.archive, self.state / "scratch", SPEC["backup"], {"code": self.access})
        with self.assertRaisesRegex(ValueError, "restore"):
            probe.extract(self.archive, self.state / "wrong", SPEC["backup"], {"code": "not-the-original"})
        self.backup(extra=tarfile.TarInfo("foreign"))
        with self.assertRaisesRegex(ValueError, "backup-contents"):
            probe.extract(self.archive, self.state / "unknown", SPEC["backup"], {"code": self.access})

    def test_restore_rejects_unsafe_or_duplicate_entries_before_writing(self):
        link = tarfile.TarInfo("workspace/link")
        link.type = tarfile.SYMTYPE
        link.linkname = "data"
        for other in (link, tarfile.TarInfo("../outside"), tarfile.TarInfo("home")):
            self.backup(extra=other)
            dest = self.state / "restored"
            with self.assertRaisesRegex(ValueError, "unsafe-backup"):
                probe.extract(self.archive, dest, SPEC["backup"], {"code": self.access})
            self.assertFalse(dest.exists())

    def test_rejects_anonymous_or_bad_code_acceptance(self):
        for replies in ([(200, b'{"code":0}')], [(401, b""), (200, b'{"code":0}')]):
            with patch.object(probe.Client, "send", side_effect=replies), self.assertRaises(ValueError):
                probe.Client(SPEC["http"], {"code": self.access}).group("login")

    def test_note_content_and_attachment_are_both_required(self):
        client = probe.Client(SPEC["http"], {"book": "notebook-id", "doc": "doc-id", "sample": "sample"})
        books = (200, b'{"code":0,"data":{"notebooks":[{"id":"notebook-id"}]}}')
        note = (200, '{"code":0,"data":{"content":"升级验收 sample [测试附件](assets/sample.txt)"}}')
        with patch.object(client, "send", side_effect=[books, note, (200, b"changed")]), \
                self.assertRaisesRegex(ValueError, "attachment"):
            client.group("read")
        with patch.object(client, "send", side_effect=[books, (200, b'{"code":0,"data":{"content":"changed"}}')]), \
                self.assertRaisesRegex(ValueError, "note"):
            client.group("read")

    def test_only_known_index_initialization_error_can_retry(self):
        client = probe.Client(SPEC["http"], {})
        notebook = (200, b'{"code":0,"data":{"notebook":{"id":"test-book"}}}')
        uploaded = (200, b'{"code":0}')
        wait = (200, b'{"code":-1,"msg":"document metadata is not ready"}')
        created = (200, b'{"code":0,"data":"doc-id"}')
        with patch.object(client, "send", side_effect=[notebook, uploaded, wait, created]):
            client.group("write")
            self.assertEqual((client.variables["book"], client.variables["doc"]), ("test-book", "doc-id"))
        with patch.object(client, "send", side_effect=[notebook, uploaded, (200, b'{"code":-1}')]), \
                self.assertRaisesRegex(ValueError, "write"):
            client.group("write")

    @patch.dict(probe.os.environ, SSPKS_TARGET_VERSION="2-1", SSPKS_CLEANUP="0")
    def test_unavailable_service_does_not_leave_started_job(self):
        exercise = probe.Exercise("test", SPEC, Path("/previous"), Path("/target"), self.state)
        with patch.object(exercise, "hook") as hook, patch.object(probe.Client, "group",
                side_effect=ValueError("login")), self.assertRaises(ValueError):
            exercise.phase("seed")
        self.assertEqual(hook.call_args.args[-1], "stop")

    @patch.dict(probe.os.environ, SSPKS_TARGET_VERSION="2-1", SSPKS_CLEANUP="0")
    def test_upgrade_checks_backup_policy_and_replays_old_and_new_notes(self):
        old, new = Path("/previous"), Path("/target")
        exercise = probe.Exercise("test", SPEC, old, new, self.state)
        with patch.object(exercise, "setup"), patch.object(exercise, "hook"), patch.object(probe, "extract") as restore, \
                patch.object(probe.Client, "execute") as execute:
            self.archive.touch()
            exercise.values.update(book="book", doc="doc")
            exercise.run()
            restore.assert_called_once()
            self.assertEqual(restore.call_args.args[:2], (self.archive, self.state / "restored"))
            items = [call.args[0]["id"] for call in execute.call_args_list]
            self.assertEqual(items.count("create"), 2)
            self.assertEqual(items.count("note"), 6)
            self.assertEqual(items.count("attachment"), 6)
            exercise.cleanup = "1"
            with self.assertRaisesRegex(ValueError, "retention"):
                exercise.run()
            self.archive.unlink()
            exercise.cleanup = "0"
            with self.assertRaisesRegex(ValueError, "retention"):
                exercise.run()
