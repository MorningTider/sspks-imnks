"""The isolated qBittorrent probe must check actual resumes, not just WebUI availability."""
import hashlib
import io
import json
import os
from pathlib import Path
import tarfile
import tempfile
import unittest
from unittest.mock import patch

import sspks_probe_qb as qb


class QueueTests(unittest.TestCase):
    def setUp(self):
        self.folder = Path("/tmp/samples")
        self.jobs = {"old": ("first.txt", 0)}
        self.row = dict(hash="old", name="first.txt", progress=0, save_path=str(self.folder),
                        state="stoppedDL", priority=2)

    def test_trackerless_task_hashes(self):
        data, torrent, identifier = qb.fixture("fixture.txt")
        self.assertTrue(torrent.startswith(b"d4:info"))
        self.assertNotIn(b"announce", torrent)
        self.assertNotIn(b"url-list", torrent)
        self.assertIn(b"7:privatei1e", torrent)
        self.assertIn(hashlib.sha1(data).digest(), torrent)
        self.assertEqual(hashlib.sha1(torrent[7:-1]).hexdigest(), identifier)

    def test_wrong_identity_path_progress_or_running_task_cannot_pass(self):
        self.assertEqual(qb.snapshot([self.row], self.folder, self.jobs), {"old": 2})
        self.assertIsNone(qb.snapshot([], self.folder, self.jobs))
        for key, value in dict(hash="different", name="lost", progress=1, save_path="/tmp",
                               state="downloading").items():
            with self.subTest(key=key):
                self.assertIsNone(qb.snapshot([{**self.row, key: value}], self.folder, self.jobs))

    def test_restored_preferences_and_queue_must_match(self):
        settings = dict(qb.SETTINGS, web_ui_port=qb.PORT)
        with patch.object(qb, "request", side_effect=[json.dumps(settings), json.dumps([self.row])]):
            with self.assertRaisesRegex(ValueError, "qb-queue"):
                qb.verify(self.folder, self.jobs, {"old": 1})
        for key in ("web_ui_port", "max_active_downloads"):
            with patch.object(qb, "request", return_value=json.dumps({**settings, key: 0})):
                with self.assertRaisesRegex(ValueError, "qb-preferences"):
                    qb.verify(self.folder, self.jobs)


class RestoreTests(unittest.TestCase):
    def setUp(self):
        scratch = tempfile.TemporaryDirectory()
        self.addCleanup(scratch.cleanup)
        self.state = Path(scratch.name)
        self.snapshot = self.state / ".sspks-snapshots/qBittorrent-sample.tar"
        self.snapshot.parent.mkdir()
        self.snapshot.with_suffix(".json").write_text(json.dumps(
            dict(package="qBittorrent", version="5.3.2-2", file=self.snapshot.name)))

    def archive(self, *extra):
        with tarfile.open(self.snapshot, "w") as archive:
            for entry in ("config/qBittorrent.conf", "data/BT_backup/task.fastresume", *extra):
                item = tarfile.TarInfo(qb.PROFILE + "/" + entry)
                item.size = 1
                archive.addfile(item, io.BytesIO(b"x"))

    @patch.dict(os.environ, SSPKS_TARGET_VERSION="5.3.2-2")
    def test_actual_resume_is_read_from_snapshot(self):
        self.archive()
        snapshot, profile = qb.restore_fixture(self.state)
        self.assertEqual(snapshot, self.snapshot)
        self.assertEqual((profile / "data/BT_backup/task.fastresume").read_bytes(), b"x")

    @patch.dict(os.environ, SSPKS_TARGET_VERSION="5.3.2-2")
    def test_unexpected_archive_path_is_not_extracted(self):
        self.archive("../../outside")
        with self.assertRaisesRegex(ValueError, "qb-backup-entry"):
            qb.restore_fixture(self.state)
        self.assertFalse((self.state / "outside").exists())

    @patch.dict(os.environ, SSPKS_TARGET_VERSION="5.3.2-3")
    def test_other_revision_is_not_accepted(self):
        self.archive()
        with self.assertRaisesRegex(ValueError, "qb-backup-version"):
            qb.restore_fixture(self.state)
