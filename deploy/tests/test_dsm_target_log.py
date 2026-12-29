"""Cross-target source download evidence must never be reused."""

from datetime import datetime, timezone
from pathlib import Path
import runpy
from tempfile import TemporaryDirectory
from types import SimpleNamespace
import unittest
from urllib.parse import quote


tool = runpy.run_path(str(Path(__file__).resolve().parents[1] / "tools/verify-dsm-source.py"))
legacy = tool["DS920_MODEL"]


def target(unique, arch):
    return SimpleNamespace(unique=unique, arch=arch, dsm_major="7", dsm_minor="2", dsm_build="70001",
                           repository="https://example.org/packages", package="Demo", version="2.0-1",
                           channel="stable", expected_sha256="b" * 64)


class DsmTargetLogTest(unittest.TestCase):
    def test_reference_includes_target_and_preserves_legacy_scope(self):
        old = target(legacy, "geminilake")
        arm = target("synology_rtd1619b_223", "rtd1619b")
        saved = tool["download_reference"](old)
        self.assertTrue(tool["matches_reference"](saved, old))
        self.assertFalse(tool["matches_reference"](saved, arm))
        for key in ("unique", "arch", "dsm_major"):
            del saved[key]
        self.assertTrue(tool["matches_reference"](saved, old))
        self.assertFalse(tool["matches_reference"](saved, arm))
        arm_reference = tool["download_reference"](arm)
        self.assertTrue(tool["matches_reference"](arm_reference, arm))
        self.assertFalse(tool["matches_reference"](arm_reference, target("synology_rtd1619b_423", arm.arch)))

    def test_model_and_arch_must_agree(self):
        for args in (target(legacy, "r1000"), target("synology_noarch_demo", "noarch"),
                     target("synology_mips_demo", "mips"), target("fake", "geminilake")):
            with self.subTest(args=args), self.assertRaises(ValueError):
                tool["check_target"](args)

    def test_log_checks_user_agent_and_request_for_each_target(self):
        with TemporaryDirectory() as dirname:
            log = Path(dirname) / "access.log"
            for args in (target("synology_r1000_923+", "r1000"), target("synology_rtd1619b_223", "rtd1619b")):
                tool["check_target"](args)

                def check(agent, query):
                    log.write_text('[01/Jan/2026:12:34:56 +0000] "GET /demo.spk?major=7&minor=2&build=70001'
                                   f'&mode=install&{query} HTTP/1.1" 200 64 "-" "{agent} DSM"\n', encoding="utf-8")
                    tool["verify_download_log"]([log], {"link": "/demo.spk", "size": 64}, "2", "70001",
                                                datetime(2026, 1, 1, tzinfo=timezone.utc),
                                                unique=args.unique, arch=args.arch)

                query = f"unique={quote(args.unique)}"
                check(args.unique, query)
                check(args.unique, f"unique={args.unique}&arch={args.arch}")
                for agent, params in ((legacy, query), (args.unique, f"unique={legacy}"),
                                      (args.unique, query + "&arch=geminilake"),
                                      (args.unique, query + "&" + query)):
                    with self.subTest(agent=agent, params=params), self.assertRaises(ValueError):
                        check(agent, params)
