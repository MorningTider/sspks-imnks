"""Monitor manifests cannot widen the platform's trusted Git origins."""
import json
from pathlib import Path
import runpy
import tempfile
import unittest
from unittest.mock import patch

check = runpy.run_path(str(Path(__file__).resolve().parents[1] / "common" / "check-release.py"))


class MonitorValidationTest(unittest.TestCase):
    def check_item(self, repository, source="RELEASE", prefix=""):
        with tempfile.TemporaryDirectory() as directory:
            path = Path(directory) / "monitors.json"
            path.write_text(json.dumps([dict(name="example", repository=repository, source=source,
                                             prefix=prefix, assetPattern="", minute=2)]), encoding="utf-8")
            check["monitors"](path)

    @patch.dict("os.environ", {"SPK_GIT_ALLOWED_ORIGINS": "https://git.example:9443,https://gitee.com"})
    def test_explicit_origins_and_github_compatibility(self):
        self.check_item("https://github.com/org/proj.git/")
        self.check_item("https://gitee.com/org/proj", "LATEST_TAG", "app-")
        self.check_item("https://git.example:9443/a/b/project", "BRANCH", "feature/build")
        self.check_item("https://git.example:9443/a/b/project", "TAG", "v1.0")
        self.check_item("https://git.example:9443/demo.git", "TAG", "v1.2.3+build.5")
        for url in ("https://github.com/demo", "https://git.example:9443/.git", "https://git.example/org/proj", "https://git.example:9443/foo/../other",
                    "https://user@gitee.com/org/proj", "https://gitee.com/org/proj?key=bad",
                    "https://not.example/org/proj", "http://gitee.com/org/proj"):
            with self.subTest(url=url), self.assertRaises(SystemExit):
                self.check_item(url)
        for source, prefix in (("TAG", ""), ("BRANCH", "../main"), ("LATEST_TAG", "a/b")):
            with self.subTest(source=source), self.assertRaises(SystemExit):
                self.check_item("https://gitee.com/org/proj", source, prefix)


if __name__ == "__main__":
    unittest.main()
