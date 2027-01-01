"""Allow one tightly bound object download only for the public Go protocol."""
import time
import unittest
from unittest.mock import MagicMock, patch

from sspks.build import sspks_auto_dependencies as auto


class GoStorageTest(unittest.TestCase):
    origin = "/example.org/path/pkg/@v/v2.0.0.zip"
    location = "https://storage.googleapis.com/proxy-golang-org-prod/" + "a"*32 + "-example.org:path:pkg-v2.0.0.zip?key=opaque"

    @staticmethod
    def client(status, location):
        client = MagicMock()
        response = client.getresponse.return_value.__enter__.return_value
        response.status = status
        response.getheader.side_effect = lambda key, default=None: location if key == "Location" else default
        response.read1.side_effect = [b"data", b""]
        return client

    def transfer(self, source, target=None):
        return auto._transfer(auto.GO, source, time.monotonic()+5, 10, lambda data: None, target)

    def test_one_hop_new_connection_preserves_proxy(self):
        first = self.client(302, self.location)
        second = self.client(200, "")
        target = auto.routes.Destination("@official", "https://" + auto.GO, "", "@direct", False)
        with patch.object(auto, "https_client", side_effect=[first, second]) as connect:
            self.assertEqual(self.transfer(self.origin, target), 4)
        self.assertEqual(connect.call_args.args[0], "storage.googleapis.com")
        self.assertEqual(connect.call_args.kwargs["proxy"], connect.call_args_list[0].kwargs["proxy"])
        self.assertEqual(set(second.request.call_args.kwargs["headers"]), {"User-Agent", "Accept-Encoding"})
        first.close.assert_called_once()

    def test_only_exact_public_module_object_is_allowed(self):
        for change in [("https:", "http:"), (".com/", ".com.example/"), ("prod/", "other/"),
                       (".com/", ".com:444/"), ("path:", "other:"), ("v2.", "v1."),
                       ("storage.", "user@storage."), ("?key", "#key"), ("pkg-", "pkg%2f-")]:
            with self.subTest(change=change), patch.object(auto, "https_client",
                    return_value=self.client(302, self.location.replace(*change))) as connect:
                with self.assertRaises(auto.DependencyArchiveError) as error:
                    self.transfer(self.origin)
                self.assertNotIn("opaque", str(error.exception))
                self.assertEqual(connect.call_count, 1)
        mirror = auto.routes.Destination("selected", "https://mirror.example", "", "@direct", False)
        for source, target in ((self.origin, mirror), (self.origin[:-3]+"mod", None)):
            with patch.object(auto, "https_client", return_value=self.client(302, self.location)) as connect:
                with self.assertRaises(auto.DependencyArchiveError):
                    self.transfer(source, target)
                self.assertEqual(connect.call_count, 1)

    def test_second_redirect_rejected(self):
        with patch.object(auto, "https_client", return_value=self.client(302, self.location)) as connect:
            with self.assertRaises(auto.DependencyArchiveError):
                self.transfer(self.origin)
            self.assertEqual(connect.call_count, 2)

    def test_prune_history_only_for_complete_module_graphs(self):
        manifest = """module example.org/app
go 1.22.0
toolchain go1.23.2
require example.org/cache v1.8.1
require (
 example.org/log v1.0.0 // indirect
)
"""
        required = auto._go_requirements(manifest)
        self.assertEqual(required, {("example.org/cache", "v1.8.1"), ("example.org/log", "v1.0.0")})
        body = "".join(f"{line} h1:AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA=\n" for line in
                       ("example.org/cache v1.8.1", "example.org/log v1.0.0",
                        "example.org/log v0.8.0", "example.org/log v0.8.0/go.mod"))
        stage = MagicMock()
        stage.generated = {}
        auto.go_lock(stage, body, required=required)
        self.assertEqual([call.args[0].resource for call in stage.add.call_args_list],
                         ["/example.org/cache/@v/v1.8.1.zip", "/example.org/log/@v/v1.0.0.zip",
                          "/example.org/log/@v/v0.8.0.mod"])
        stage.add.reset_mock()
        auto.go_lock(stage, body)
        self.assertEqual(stage.add.call_count, 4)
        for extra in ("replace example.org/log => ../other", "exclude example.org/log v1.0.0", "require (", "malformed"):
            self.assertIsNone(auto._go_requirements(manifest + extra))
        self.assertIsNone(auto._go_requirements(manifest.replace("1.22.0", "1.16")))
        with self.assertRaises(auto.DependencyArchiveError):
            auto.go_lock(stage, body + "example.org/hidden v1.2.3 not-an-h1\n", required=required)
