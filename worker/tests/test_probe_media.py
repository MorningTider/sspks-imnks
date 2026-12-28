"""Contract checks for the offline Emby probe. No Emby process is started here."""
from contextlib import closing
import io
import json
from pathlib import Path
import sqlite3
import tarfile
import tempfile
import unittest
from unittest.mock import patch

from sspks.acceptance import sspks_probe_http as probe
from sspks.acceptance.sspks_app_probe import EXTENSIONS
from sspks.acceptance.sspks_probe_steps import extract, check_databases


PROFILE = EXTENSIONS["EmbyServerSSPKS"]


class EmbyProbeTest(unittest.TestCase):
    def setUp(self):
        temp = tempfile.TemporaryDirectory()
        self.addCleanup(temp.cleanup)
        self.root = Path(temp.name).resolve()

    def test_playback_position_and_favorite_must_both_survive(self):
        values = {"uid": "user", "item": "test", "token": "session",
                  "state": str(self.root), "position": 900000000}
        client = probe.Client(PROFILE["http"], values)
        record = {"Id": "test", "Path": str(self.root / "media/Upgrade.mp4"),
                  "UserData": {"PlaybackPositionTicks": values["position"], "IsFavorite": True}}
        with patch.object(client, "send", side_effect=lambda step: (200, json.dumps(record))), patch.object(probe.time, "sleep"):
            client.group("check")
            with self.assertRaisesRegex(probe.Failure, "progress"):
                values["position"] *= 2
                client.group("check")
            values["position"] //= 2
            record["UserData"]["IsFavorite"] = False
            with self.assertRaisesRegex(probe.Failure, "progress"):
                client.group("check")
            record["UserData"]["IsFavorite"] = True
            values["item"] = "other"
            with self.assertRaisesRegex(probe.Failure, "progress"):
                client.group("check")

    def test_private_request_and_response_do_not_reach_error(self):
        with patch.object(probe.http.client, "HTTPConnection") as connection:
            response = connection.return_value.getresponse.return_value
            response.status = 403
            response.read.return_value = b"private-error"
            with self.assertRaises(probe.Failure) as failure:
                probe.Client(PROFILE["http"], {"password": "private-password"}).group("login")
            self.assertEqual(str(failure.exception), "probe-login")
            connection.assert_called_once_with("127.0.0.1", 8096, timeout=6)
            connection.return_value.close.assert_called_once()

    def test_requires_restore_of_service_configuration_and_databases(self):
        data = self.root / "data"
        data.mkdir()
        with self.assertRaisesRegex(probe.Failure, "database"):
            check_databases(self.root, PROFILE["databases"])
        for name in ("users.db", "library.db"):
            with closing(sqlite3.connect(data / name)) as db:
                db.execute("CREATE TABLE sample(id INTEGER PRIMARY KEY)")
        with tarfile.open(self.root / "backup.tar", "w") as archive:
            archive.add(data, arcname="data")
            entry = tarfile.TarInfo("config/system.xml")
            entry.size = 4
            archive.addfile(entry, io.BytesIO(b"<a/>"))
        restored = self.root / "restored"
        extract(self.root / "backup.tar", restored, PROFILE["backup"], {})
        check_databases(restored, PROFILE["databases"])
        (restored / "data/users.db").write_bytes(b"corrupt" * 100)
        with self.assertRaises(sqlite3.DatabaseError):
            check_databases(restored, PROFILE["databases"])

    def test_refuses_external_paths_links_and_extra_top_level_data(self):
        for index, (name, kind) in enumerate((("data/../../outside", tarfile.REGTYPE),
                                               ("/data/db", tarfile.REGTYPE),
                                               ("data/db", tarfile.SYMTYPE),
                                               ("logs/test", tarfile.REGTYPE))):
            with tarfile.open(self.root / "backup.tar", "w") as archive:
                entry = tarfile.TarInfo(name)
                entry.type = kind
                archive.addfile(entry)
            with self.assertRaisesRegex(probe.Failure, "backup"):
                extract(self.root / "backup.tar", self.root / str(index), PROFILE["backup"], {})
        self.assertFalse((self.root / "outside").exists())


if __name__ == "__main__":
    unittest.main()
