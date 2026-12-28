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

from sspks.acceptance import sspks_probe_http as qb
from sspks.acceptance.sspks_probe_steps import snapshot, extract
from sspks.acceptance.sspks_app_probe import EXTENSIONS


SPEC = EXTENSIONS["qBittorrent"]
PROFILE = SPEC["backup"]["roots"][0]


class QueueTests(unittest.TestCase):
    def setUp(self):
        self.client = qb.Client(SPEC["http"], {"live": "/tmp", "oldincomplete": 2, "oldcomplete": 1,
                                                "incompleteId": "old", "completeId": "two"})
        self.row = dict(hash="old", name="incomplete.txt", progress=0, save_path="/tmp/samples",
                        state="stoppedDL", priority=2)
        self.job = dict(self.row, hash="two", name="complete.txt", priority=1, progress=1, state="stoppedUP")
        self.settings = SPEC["http"]["groups"]["restore"][0]["expect"]

    def verify(self, records):
        with patch.object(qb.time, "sleep"), patch.object(self.client, "send",
                side_effect=lambda step: (200, json.dumps(self.settings if step["id"] == "preferences" else records))):
            self.client.group("restore")

    def test_trackerless_task_hashes(self):
        data, torrent, identifier = qb.fixture("fixture.txt")
        self.assertTrue(torrent.startswith(b"d4:info"))
        self.assertNotIn(b"announce", torrent)
        self.assertNotIn(b"url-list", torrent)
        self.assertIn(b"7:privatei1e", torrent)
        self.assertIn(hashlib.sha1(data).digest(), torrent)
        self.assertEqual(hashlib.sha1(torrent[7:-1]).hexdigest(), identifier)

    def test_wrong_identity_path_progress_or_running_task_cannot_pass(self):
        self.verify([self.row, self.job])
        with self.assertRaisesRegex(ValueError, "resume"):
            self.verify([])
        for key, value in dict(hash="different", name="lost", progress=1, save_path="/tmp",
                               state="downloading").items():
            with self.subTest(key=key), self.assertRaisesRegex(ValueError, "resume"):
                self.verify([{**self.row, key: value}, self.job])

    def test_restored_preferences_and_queue_must_match(self):
        with self.assertRaisesRegex(ValueError, "resume"):
            self.verify([{**self.row, "priority": 1}, self.job])
        for key in ("web_ui_port", "max_active_downloads"):
            with patch.object(self.client, "send", return_value=(200, json.dumps({**self.settings, key: 0}))):
                with self.assertRaisesRegex(ValueError, "preferences"):
                    self.client.group("restore")


class RestoreTests(unittest.TestCase):
    def setUp(self):
        scratch = tempfile.TemporaryDirectory()
        self.addCleanup(scratch.cleanup)
        self.state = Path(scratch.name).resolve()
        self.snapshot = self.state / ".sspks-snapshots/qBittorrent-sample.tar"
        self.snapshot.parent.mkdir()
        self.snapshot.with_suffix(".json").write_text(json.dumps(
            dict(package="qBittorrent", version="5.3.2-2", file=self.snapshot.name)))

    def restore(self):
        file = snapshot(self.state, "qBittorrent", os.environ["SSPKS_TARGET_VERSION"])
        extract(file, self.state / "restored", SPEC["backup"], {})
        return file, self.state / "restored" / PROFILE

    def archive(self, *extra):
        with tarfile.open(self.snapshot, "w") as archive:
            for entry in ("config/qBittorrent.conf", "data/BT_backup/task.fastresume", *extra):
                item = tarfile.TarInfo(PROFILE + "/" + entry)
                item.size = 1
                archive.addfile(item, io.BytesIO(b"x"))

    @patch.dict(os.environ, SSPKS_TARGET_VERSION="5.3.2-2")
    def test_actual_resume_is_read_from_snapshot(self):
        self.archive()
        snapshot, profile = self.restore()
        self.assertEqual(snapshot, self.snapshot)
        self.assertEqual((profile / "data/BT_backup/task.fastresume").read_bytes(), b"x")

    @patch.dict(os.environ, SSPKS_TARGET_VERSION="5.3.2-2")
    def test_unexpected_archive_path_is_not_extracted(self):
        self.archive("../../outside")
        with self.assertRaisesRegex(ValueError, "unsafe-backup"):
            self.restore()
        self.assertFalse((self.state / "outside").exists())

    @patch.dict(os.environ, SSPKS_TARGET_VERSION="5.3.2-3")
    def test_other_revision_is_not_accepted(self):
        self.archive()
        with self.assertRaisesRegex(ValueError, "backup-version"):
            self.restore()
