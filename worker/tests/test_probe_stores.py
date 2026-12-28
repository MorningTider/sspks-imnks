"""MoviePilot adapter rejection checks with no external service."""
from pathlib import Path
import tempfile
import unittest
from unittest.mock import patch

from sspks.acceptance.sspks_probe_steps import backup_directory
from sspks.acceptance.sspks_probe_http import Client
from sspks.acceptance.sspks_app_probe import EXTENSIONS


PROFILE = EXTENSIONS["MoviePilot"]


class MovieTest(unittest.TestCase):
    def test_rejects_paths_outside_snapshot_and_linked_config(self):
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory).resolve()
            pointer = root / ".moviepilot-upgrade"
            for unsafe in ("../before-upgrade.12345678", "./before-upgrade.12345678/config", "/tmp/x"):
                pointer.write_text(unsafe)
                with self.assertRaisesRegex(ValueError, "pointer"):
                    backup_directory(root, PROFILE["backup"])
            name = "before-upgrade.12345678"
            pointer.write_text("./" + name)
            (root / name / "plugins").mkdir(parents=True)
            (root / name / "config").symlink_to(root)
            with self.assertRaisesRegex(ValueError, "backup"):
                backup_directory(root, PROFILE["backup"])

    def test_initialized_server_must_still_recognize_account(self):
        client = Client(PROFILE["http"], {"username": "sample", "password": "test"})
        with patch.object(client, "send", side_effect=[(200, b'{"data":{"initialized":true}}'), (200, b"{}")]):
            with self.assertRaisesRegex(ValueError, "login"):
                client.group("verify")

    def test_upgrade_never_reinitializes_an_empty_database(self):
        client = Client(PROFILE["http"], {})
        with patch.object(client, "send", return_value=(200, b'{"data":{"initialized":false}}')) as call:
            with self.assertRaisesRegex(ValueError, "account"):
                client.group("restore")
            self.assertTrue(all("body" not in args.args[0] for args in call.call_args_list))

    def test_fresh_fixture_must_not_overwrite_existing_account(self):
        client = Client(PROFILE["http"], {})
        with patch.object(client, "send", return_value=(200, b'{"data":{"initialized":true}}')):
            with self.assertRaisesRegex(ValueError, "dirty-account"):
                client.group("seed")
