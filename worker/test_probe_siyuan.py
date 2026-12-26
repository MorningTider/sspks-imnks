"""Check SiYuan evidence handling without reading an actual workspace."""
import io
import secrets
import tarfile
import tempfile
import unittest
from pathlib import Path
from unittest.mock import patch

import sspks_probe_siyuan as probe


class SiyuanProbeTests(unittest.TestCase):
    def setUp(self):
        tmp = tempfile.TemporaryDirectory()
        self.addCleanup(tmp.cleanup)
        self.state = Path(tmp.name)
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
        probe.restore(self.archive, self.state / "scratch", self.access)
        with self.assertRaisesRegex(ValueError, "restore"):
            probe.restore(self.archive, self.state / "wrong", "not-the-original")
        self.backup(extra=tarfile.TarInfo("foreign"))
        with self.assertRaisesRegex(ValueError, "backup-contents"):
            probe.restore(self.archive, self.state / "unknown", self.access)

    def test_restore_rejects_unsafe_or_duplicate_entries_before_writing(self):
        link = tarfile.TarInfo("workspace/link")
        link.type = tarfile.SYMTYPE
        link.linkname = "data"
        for other in (link, tarfile.TarInfo("../outside"), tarfile.TarInfo("home")):
            self.backup(extra=other)
            dest = self.state / "restored"
            with self.assertRaisesRegex(ValueError, "unsafe-backup"):
                probe.restore(self.archive, dest, self.access)
            self.assertFalse(dest.exists())

    def test_rejects_anonymous_or_bad_code_acceptance(self):
        for replies in ([(200, b'{"code":0}')], [(401, b""), (200, b'{"code":0}')]):
            with patch.object(probe.Kernel, "send", side_effect=replies), self.assertRaises(ValueError):
                probe.Kernel().login(self.access)

    def test_note_content_and_attachment_are_both_required(self):
        client = probe.Kernel()
        record = ("notebook-id", "doc-id", "sample")
        books = {"notebooks": [{"id": record[0]}]}
        note = {"content": "升级验收 sample [测试附件](assets/sample.txt)"}
        with patch.object(client, "post", side_effect=[books, note]), \
                patch.object(client, "send", return_value=(200, b"changed")), \
                self.assertRaisesRegex(ValueError, "attachment"):
            client.read(record)
        with patch.object(client, "post", side_effect=[books, {"content": "changed"}]), \
                self.assertRaisesRegex(ValueError, "note"):
            client.read(record)

    def test_only_known_index_initialization_error_can_retry(self):
        client = probe.Kernel()
        notebook = {"notebook": {"id": "test-book"}}
        uploaded = (200, b'{"code":0}')
        wait = (200, b'{"code":-1,"msg":"document metadata is not ready"}')
        created = (200, b'{"code":0,"data":"doc-id"}')
        with patch.object(client, "post", return_value=notebook), patch.object(probe.time, "sleep"), \
                patch.object(client, "send", side_effect=[uploaded, wait, created]):
            self.assertEqual(client.write("sample"), ("test-book", "doc-id", "sample"))
        with patch.object(client, "post", return_value=notebook), \
                patch.object(client, "send", side_effect=[uploaded, (200, b'{"code":-1}')]), \
                self.assertRaisesRegex(ValueError, "write"):
            client.write("sample")

    def test_unavailable_service_does_not_leave_started_job(self):
        with patch.object(probe, "command") as command, patch.object(probe.Kernel, "login",
                side_effect=ValueError("login")), self.assertRaises(ValueError):
            with probe.service(Path("/target"), self.state, self.access):
                self.fail("must require login first")
        self.assertEqual(command.call_args.args[-1], "stop")

    def test_upgrade_checks_backup_policy_and_replays_old_and_new_notes(self):
        old, new = Path("/previous"), Path("/target")
        with patch.object(probe, "setup"), patch.object(probe, "command"), \
                patch.object(probe, "restore") as restore, patch.object(probe, "service") as service:
            client = service.return_value.__enter__.return_value
            client.write.side_effect = ["before", "after", "before", "before"]
            self.archive.touch()
            with patch.dict(probe.os.environ, SSPKS_CLEANUP="0"):
                probe.run(old, new, self.state)
                restore.assert_called_once_with(self.archive, self.state / "restore",
                                                service.call_args.args[-1])
                self.assertEqual([call.args[0] for call in client.read.call_args_list],
                                 ["before", "before", "after", "before", "after", "before"])
                self.assertEqual(service.call_args.args[:2], (old, self.state / "restore"))
            with patch.dict(probe.os.environ, SSPKS_CLEANUP="1"), self.assertRaisesRegex(ValueError, "cleanup"):
                probe.run(old, new, self.state)
            self.archive.unlink()
            with patch.dict(probe.os.environ, SSPKS_CLEANUP="0"), self.assertRaisesRegex(ValueError, "retention"):
                probe.run(old, new, self.state)


if __name__ == "__main__":
    unittest.main()
