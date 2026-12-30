"""The registry and ready images are simulated. No tag or shell text comes from Git."""
from pathlib import Path
import os
import time
import unittest
from unittest.mock import patch

from sspks.build.sspks_catalog import expanded_candidates

BASE, OTHER, ID, DIGEST = ("sha256:" + x*64 for x in "abcd")
REF = "docker.io/library/python@" + DIGEST


class AutomaticCandidates(unittest.TestCase):
    def setUp(self):
        self.plan = dict(enabled=True, baseImage=BASE, candidates=[OTHER],
                         catalog=dict(autoResolve=True, trialBuild=True, allowUpgrade=True,
                                      resolved=[dict(tool="python", version="3.13.2", tag="3.13.2", image=REF)]))
        self.task = dict(environmentPlan=self.plan)
        self.step = dict(image=BASE, autoToolchain="script")
        self.logs = []
        self.fetch = self.enterContext(patch("sspks.build.sspks_catalog.prepare_image",
                                              return_value={"actualImageId": ID}))
        self.enterContext(patch.dict(os.environ, SPK_BUILD_IMAGE_REGISTRIES="docker.io",
                                     SPK_TOOLCHAIN_PUBLIC_ENABLED="true"))

    def choices(self, spec=">=3.13,<3.14"):
        return expanded_candidates([OTHER], self.task, self.step, {"python": [">3.12.16", spec]},
                                   {"python"}, {}, Path("."), time.monotonic()+60, self.logs.append)

    def test_python_upgrade_and_lazy_download(self):
        rows = self.choices()
        self.assertEqual(OTHER, next(rows))
        self.fetch.assert_not_called()
        self.assertEqual([ID], list(rows))
        self.fetch.assert_called_once()
        self.assertEqual(REF, self.fetch.call_args.args[0])
        self.assertIn(f"Environment catalog: {DIGEST} {ID}", self.logs)

    def test_mismatch_replay_wrong_base_and_revoked_source(self):
        self.assertEqual([OTHER], list(self.choices("3.14")))
        self.task["replay"] = True
        self.assertEqual([OTHER], list(self.choices()))
        self.task["replay"] = False
        self.step["image"] = ID
        self.assertEqual([OTHER], list(self.choices()))
        self.step["image"] = BASE
        with patch.dict(os.environ, SPK_BUILD_IMAGE_REGISTRIES="internal.example"):
            self.assertEqual([OTHER], list(self.choices()))
        self.plan["catalog"]["resolved"][0]["image"] = REF.replace("library/python", "example/fake")
        self.assertEqual([OTHER], list(self.choices()))
        self.fetch.assert_not_called()

    def test_second_project_and_wrong_architecture(self):
        self.plan.update(baseImage=ID)
        self.step["image"] = ID
        self.fetch.return_value = {"failure":"WRONG_PLATFORM"}
        self.assertEqual([OTHER], list(self.choices()))
        self.fetch.assert_called_once()
