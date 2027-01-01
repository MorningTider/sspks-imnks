"""The HTTP and local claim paths must advertise the same exact BuildKit opt-ins."""
import io
import os
from pathlib import Path
import tempfile
import unittest
from unittest.mock import patch

from sspks.runtime import worker


class BuildkitPnpmRevisionsTest(unittest.TestCase):
    def test_only_a_bounded_list_of_exact_revisions_is_advertised(self):
        for invalid in ("", "rev,*", "rev,other/branch", "a" * 65, ",".join(map(str, range(33)))):
            with self.subTest(invalid=invalid), patch.dict(os.environ, SPK_BUILDKIT_PNPM_REVISIONS=invalid):
                self.assertEqual(worker.buildkit_pnpm_revisions(), "")
        allowed = ",".join(f"{i:064}" for i in range(32))
        with patch.dict(os.environ, SPK_BUILDKIT_PNPM_REVISIONS=allowed):
            self.assertEqual(worker.buildkit_pnpm_revisions(), allowed)

    def test_http_and_local_exchange_only_list_authorized_revisions(self):
        for schema, configured, expected in ((20, "rev_2, rev-1, rev_2", "rev-1,rev_2"),
                                             (20, "", ""), (20, "rev,*", ""), (19, "rev", "")):
            with self.subTest(schema=schema, configured=configured), tempfile.TemporaryDirectory() as tmp, \
                    patch.dict(os.environ, SPK_BUILDKIT_PNPM_REVISIONS=configured, SPK_CACHE_POOL="test"), \
                    patch.object(worker, "worker_schema_version", return_value=schema), \
                    patch.object(worker, "worker_capacity", return_value={}), \
                    patch.object(worker, "run_image_preparation", return_value=False), \
                    patch.object(worker, "request", return_value=None) as request, patch.object(worker.sys, "stdin") as stdin:
                root = Path(tmp)
                stdin.buffer = io.BytesIO()
                worker.run_task("", root, 0)
                fields = next(call.args[2] for call in request.call_args_list if call.args[1] == "/claim")
                self.assertEqual([value for value in fields if value.startswith("buildkitPnpm")],
                                 ["buildkitPnpmRevisions=" + expected] if expected else [])
                worker.exchange_task(root, root, 0)
                marker = root / "buildkit-pnpm-revisions"
                self.assertEqual(marker.exists(), bool(expected))
                if expected:
                    self.assertEqual(marker.read_text(), expected)
                self.assertFalse((root / "buildkit-pnpm").exists())
