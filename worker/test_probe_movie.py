"""MoviePilot adapter rejection checks with no external service."""
from pathlib import Path
import tempfile
import unittest
from unittest.mock import patch

import sspks_probe_movie as movie


class MovieTest(unittest.TestCase):
    def test_rejects_paths_outside_snapshot_and_linked_config(self):
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            pointer = root / ".moviepilot-upgrade"
            for unsafe in ("../before-upgrade.12345678", "./before-upgrade.12345678/config", "/tmp/x"):
                pointer.write_text(unsafe)
                with self.assertRaisesRegex(ValueError, "movie-pointer"):
                    movie.snapshot(root)
            name = "before-upgrade.12345678"
            pointer.write_text("./" + name)
            (root / name / "plugins").mkdir(parents=True)
            (root / name / "config").symlink_to(root)
            with self.assertRaisesRegex(ValueError, "movie-backup"):
                movie.snapshot(root)

    def test_initialized_server_must_still_recognize_account(self):
        with patch.object(movie, "api", side_effect=[{"data": {"initialized": True}}] * 2 + [{}]):
            with self.assertRaisesRegex(ValueError, "movie-login"):
                movie.authenticate({"username": "sample", "password": "test"}, False)

    def test_upgrade_never_reinitializes_an_empty_database(self):
        with patch.object(movie, "api", return_value={"data": {"initialized": False}}) as call:
            with self.assertRaisesRegex(ValueError, "movie-account"):
                movie.authenticate({}, False)
            self.assertTrue(all(len(args.args) == 1 for args in call.call_args_list))

    def test_fresh_fixture_must_not_overwrite_existing_account(self):
        with patch.object(movie, "api", return_value={"data": {"initialized": True}}):
            with self.assertRaisesRegex(ValueError, "movie-dirty-account"):
                movie.authenticate({}, True)
