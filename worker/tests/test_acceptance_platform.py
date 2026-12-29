"""Exercise trusted per-platform runner pins, without running Docker or a project."""
import json
import os
from pathlib import Path
import tempfile
import unittest
from unittest.mock import Mock, patch

from sspks.acceptance import sspks_accept_sandbox as sandbox
from sspks.acceptance import sspks_app_probe as probe


class Missing(Exception):
    pass


IMAGE_ID = "sha256:" + "a" * 64
MANIFEST = "sha256:" + "b" * 64
REFERENCE = "docker.io/library/python@" + MANIFEST


class AcceptancePlatformTest(unittest.TestCase):
    def setUp(self):
        root = tempfile.TemporaryDirectory()
        self.addCleanup(root.cleanup)
        directory = Path(root.name).resolve()
        self.file = directory / "acceptance-runners.json"
        config = patch.dict(os.environ, SPK_ACCEPTANCE_CONFIG=str(directory))
        config.start()
        self.addCleanup(config.stop)
        self.gate = Mock(Refused=Missing)

    def configure(self, **values):
        self.file.write_text(json.dumps({"linux/arm64": values}))

    def image(self, arch="arm64", package="demo"):
        return sandbox.runner_image(self.gate, arch, package)

    def test_arm_cold_pull_binds_repository_manifest_platform_and_actual_config_id(self):
        self.configure(manifest=MANIFEST)
        self.gate.docker.side_effect = [Missing(), "", IMAGE_ID + ' linux/arm64 ["python@' + MANIFEST + '"]']
        self.assertEqual(self.image(), IMAGE_ID)
        first, pull, second = self.gate.docker.call_args_list
        self.assertEqual(first.args[-1], REFERENCE)
        self.assertEqual(pull.args, ("pull", "--platform", "linux/arm64", REFERENCE))
        self.assertEqual(second, first)

    def test_legacy_amd64_cold_pull_accepts_verified_manifest_and_distinct_config_id(self):
        self.gate.docker.side_effect = [Missing(), Missing(), "", IMAGE_ID + ' linux/amd64 ["python@' + probe.RUNNER + '"]']
        self.assertEqual(self.image("amd64"), IMAGE_ID)
        self.assertEqual(self.gate.docker.call_args_list[2].args,
                         ("pull", "--platform", "linux/amd64", "docker.io/library/python@" + probe.RUNNER))

    def test_warm_cache_and_legacy_arm_extension_are_bound_to_the_right_identity(self):
        self.gate.docker.return_value = probe.RUNNER + " linux/amd64"
        self.assertEqual(self.image("amd64"), probe.RUNNER)
        self.gate.docker.return_value = IMAGE_ID + " linux/arm64"
        profile = {"platform": "linux/arm64", "runnerImage": IMAGE_ID}
        with patch.object(probe, "active_extensions", return_value={"addon": profile}):
            self.assertEqual(self.image(package="addon"), IMAGE_ID)
            with self.assertRaises(ValueError):
                self.image(package="another-project")
        self.configure(imageId=IMAGE_ID)
        self.assertEqual(self.image(), IMAGE_ID)
        self.assertEqual(self.gate.docker.call_count, 3)

    def test_wrong_digest_repository_arch_or_config_id_stops_before_running(self):
        self.configure(manifest=MANIFEST, imageId=IMAGE_ID)
        for actual in (IMAGE_ID + ' linux/amd64 ["' + REFERENCE + '"]',
                       IMAGE_ID + ' linux/arm64 ["unknown/python@' + MANIFEST + '"]',
                       IMAGE_ID + ' linux/arm64 ["python@' + IMAGE_ID + '"]',
                       MANIFEST + ' linux/arm64 ["' + REFERENCE + '"]',
                       IMAGE_ID + ' linux/arm64 null'):
            with self.subTest(actual=actual):
                self.gate.docker.side_effect = [Missing(), "", actual]
                with self.assertRaises(ValueError):
                    self.image()
        self.gate.container.assert_not_called()

    def test_operator_file_rejects_ambiguous_or_mutable_pins_before_docker(self):
        for rule in ('{"linux/arm64":{"manifest":"latest"}}', '{"linux/arm64":{}}',
                     '{"linux/arm64":{"imageId":"%s","imageId":"%s"}}' % (IMAGE_ID, MANIFEST),
                     '{"linux/arm64":{"source":"unknown","manifest":"%s"}}' % MANIFEST):
            self.file.write_text(rule)
            with self.assertRaises(ValueError):
                self.image()
        self.file.unlink()
        self.file.symlink_to(self.file.with_name("missing.json"))
        with self.assertRaises(ValueError):
            self.image()
        self.gate.docker.assert_not_called()
