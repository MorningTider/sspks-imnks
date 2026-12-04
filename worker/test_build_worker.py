import gzip
import importlib.util
import io
import sys
import tarfile
import tempfile
import unittest
from pathlib import Path
from unittest.mock import patch


spec = importlib.util.spec_from_file_location(
    "sspks_build_worker", Path(__file__).with_name("build-worker.py")
)
worker = importlib.util.module_from_spec(spec)
sys.modules[spec.name] = worker
spec.loader.exec_module(worker)


def write_entry(archive, name, content):
    entry = tarfile.TarInfo(name)
    entry.size = len(content)
    archive.addfile(entry, io.BytesIO(content))


class RepositorySpkValidationTest(unittest.TestCase):
    def test_repository_artifact_is_checked_before_upload(self):
        payload = io.BytesIO()
        with tarfile.open(fileobj=payload, mode="w:gz") as archive:
            write_entry(archive, "README", b"application payload")
        valid = payload.getvalue()
        cases = {
            "valid": valid,
            "gzip trailer checksum": valid[:-8] + bytes([valid[-8] ^ 1]) + valid[-7:],
            "invalid deflate block": valid[:10] + b"\x07" + valid[11:],
            "no application file": gzip.compress(bytes(tarfile.RECORDSIZE)),
        }
        task = {
            "id": "validation",
            "repository": "https://github.com/example/spk",
            "commitSha": "a" * 40,
            "image": "example/spk:fixture",
        }
        for case, content in cases.items():
            with self.subTest(case=case), tempfile.TemporaryDirectory() as directory:
                workspace = Path(directory)

                def complete_build(command, environment, lock_fd, log_path):
                    with tarfile.open(command[4], "w") as archive:
                        write_entry(archive, "./INFO", b'package="Example"\n')
                        write_entry(archive, "./package.tgz", content)
                    Path(command[5]).write_text("b" * 64)

                with patch.object(worker.subprocess, "run"), patch.object(
                    worker, "run_build_command", complete_build
                ):
                    artifact, result = worker.execute_attempt(
                        workspace, task, None, None, lambda: None, 0
                    )
                stages = [step.split(":")[0] for step in result["phaseTrace"]]
                if case == "valid":
                    self.assertEqual(artifact, workspace / "package.spk")
                    self.assertEqual(stages[-3:], [
                        "validate-spk", "read-recipe-digest", "upload-spk",
                    ])
                    self.assertEqual(result["recipeSha256"], "b" * 64)
                else:
                    self.assertIsNone(artifact)
                    self.assertEqual(result["failureStage"], "validate-spk")
                    self.assertNotIn("upload-spk", stages)


if __name__ == "__main__":
    unittest.main()
