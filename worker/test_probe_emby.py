"""Contract checks for the offline Emby probe. No Emby process is started here."""
from contextlib import closing
import io
from pathlib import Path
import sqlite3
import tarfile
import tempfile
import unittest
from unittest.mock import patch

import sspks_probe_emby as probe


class EmbyProbeTest(unittest.TestCase):
    def setUp(self):
        temp = tempfile.TemporaryDirectory()
        self.addCleanup(temp.cleanup)
        self.root = Path(temp.name).resolve()

    def test_playback_position_and_favorite_must_both_survive(self):
        client = probe.Client()
        sample = self.root / "video.mp4"
        record = {"Id": "test", "Path": str(sample),
                  "UserData": {"PlaybackPositionTicks": probe.POSITION, "IsFavorite": True}}
        with patch.object(client, "request", return_value=record), patch.object(probe.time, "sleep"):
            client.check("user", "test", sample, probe.POSITION)
            with self.assertRaisesRegex(probe.Failure, "emby-progress"):
                client.check("user", "test", sample, 2 * probe.POSITION)
            record["UserData"]["IsFavorite"] = False
            with self.assertRaisesRegex(probe.Failure, "emby-progress"):
                client.check("user", "test", sample, probe.POSITION)
            with self.assertRaisesRegex(probe.Failure, "emby-item"):
                client.check("user", "other", sample, probe.POSITION)

    def test_private_request_and_response_do_not_reach_error(self):
        with patch.object(probe.http.client, "HTTPConnection") as connection:
            response = connection.return_value.getresponse.return_value
            response.status = 403
            response.read.return_value = b"private-error"
            with self.assertRaises(probe.Failure) as failure:
                probe.Client().login("private-password")
            self.assertEqual(str(failure.exception), "emby-http")
            connection.assert_called_once_with("127.0.0.1", 8096, timeout=6)
            connection.return_value.close.assert_called_once()

    def test_requires_restore_of_service_configuration_and_databases(self):
        data = self.root / "data"
        data.mkdir()
        with self.assertRaisesRegex(probe.Failure, "emby-database"):
            probe.check_databases(self.root)
        for name in ("users.db", "library.db"):
            with closing(sqlite3.connect(data / name)) as db:
                db.execute("CREATE TABLE sample(id INTEGER PRIMARY KEY)")
        with tarfile.open(self.root / "backup.tar", "w") as archive:
            archive.add(data, arcname="data")
            entry = tarfile.TarInfo("config/system.xml")
            entry.size = 4
            archive.addfile(entry, io.BytesIO(b"<a/>"))
        restored = self.root / "restored"
        probe.restore(self.root / "backup.tar", restored)
        (restored / "data/users.db").write_bytes(b"corrupt" * 100)
        with self.assertRaises(sqlite3.DatabaseError):
            probe.check_databases(restored)

    def test_refuses_external_paths_links_and_extra_top_level_data(self):
        for index, (name, kind) in enumerate((("data/../../outside", tarfile.REGTYPE),
                                               ("/data/db", tarfile.REGTYPE),
                                               ("data/db", tarfile.SYMTYPE),
                                               ("logs/test", tarfile.REGTYPE))):
            with tarfile.open(self.root / "backup.tar", "w") as archive:
                entry = tarfile.TarInfo(name)
                entry.type = kind
                archive.addfile(entry)
            with self.assertRaisesRegex(probe.Failure, "emby-archive"):
                probe.restore(self.root / "backup.tar", self.root / str(index))
        self.assertFalse((self.root / "outside").exists())


if __name__ == "__main__":
    unittest.main()
