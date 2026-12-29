"""Exercise the user-facing CLI without Docker, launchctl or systemd access."""
import os
from pathlib import Path
import shutil
import subprocess
import tempfile
import unittest


DEPLOY = Path(__file__).resolve().parents[1]
DOCKER = """#!/usr/bin/env bash
set -eu
echo "$*" >> "$CALLS"
case "$*" in
    "compose -f compose.yaml up --help") echo --wait-timeout ;;
    "compose -f compose.yaml config --images") echo test-platform ;;
    "compose -f compose.yaml ps --all --quiet platform") echo "$CONTAINER" ;;
    "inspect --format {{.Image}} previous") echo sha256:old ;;
    "compose -f compose.yaml up --no-build "*)
        if [[ $FAIL == yes && ! -f "$CALLS.failed" ]]; then
            touch "$CALLS.failed"
            exit 1
        fi ;;
    "cp previous:/app/platform.jar -") tar -cf - -T /dev/null ;;
    "compose -f compose.yaml run --rm --no-deps -T platform --previous") cat >/dev/null ;;
    "image save -o "*) echo fixture > "$4" ;;
    "compose -f compose.yaml config --quiet"|"info --format "*|"image tag "*|\
"compose -f compose.yaml stop platform"|"compose -f compose.yaml build platform"|\
"compose -f compose.yaml -f deploy/compose/image.yaml build platform") ;;
    *) exit 33 ;;
esac
"""


class DeployCliTest(unittest.TestCase):
    def setUp(self):
        temp = tempfile.TemporaryDirectory(prefix="deployment cli ")
        self.addCleanup(temp.cleanup)
        self.root = Path(temp.name)
        self.repo = self.root / "repo"
        shutil.copytree(DEPLOY, self.repo / "deploy")
        self.entry = self.repo / "deploy/deploy.sh"
        self.calls = self.root / "calls"
        self.result = self.root / "release dir"
        docker = self.root / "docker"
        docker.write_text(DOCKER)
        docker.chmod(0o700)

    def invoke(self, *args, fail=False, container="previous"):
        return subprocess.run(["bash", self.entry, *args], cwd=self.root, text=True, capture_output=True,
                              timeout=20, env={"PATH": str(self.root) + os.pathsep + os.environ["PATH"],
                                               "CALLS": str(self.calls), "HOME": str(self.root),
                                               "CONTAINER": container, "FAIL": "yes" if fail else "no"})

    def test_help_dry_run_and_invalid_options_do_not_call_docker_or_write(self):
        self.assertIn("--skip-build", self.invoke("--help").stdout)
        for target in ("compose", "systemd", "macos"):
            result = self.invoke(target, "--dry-run", "--package", self.result.name)
            self.assertEqual(0, result.returncode, result.stderr)
            self.assertIn(str(self.result), result.stdout)
        for args in ((), ("compose", "--skip-build"), ("compose", "--check", "--dry-run"),
                     ("macos", "--package"), ("systemd", "--monitors", "sample")):
            self.assertEqual(2, self.invoke(*args).returncode)
        self.assertFalse(self.result.exists())
        self.assertFalse(self.calls.exists())

    def test_compose_check_does_not_build_or_recreate(self):
        result = self.invoke("compose", "--check")
        self.assertEqual(0, result.returncode, result.stderr)
        self.assertIn("config --quiet", self.calls.read_text())
        self.assertNotIn("build platform", self.calls.read_text())
        self.assertNotIn("up --no-build", self.calls.read_text())

    def test_compose_package_exports_only_image_and_checksum(self):
        result = self.invoke("compose", "--package", self.result.name)
        self.assertEqual(0, result.returncode, result.stderr)
        self.assertEqual({"image", "platform.tar", "SHA256SUMS"}, {p.name for p in self.result.iterdir()})
        self.assertNotIn("up --no-build", self.calls.read_text())
        self.assertNotEqual(0, self.invoke("compose", "--package", self.result.name).returncode)

    def test_compose_deploy_preserves_image_and_waits_for_health(self):
        result = self.invoke("compose")
        self.assertEqual(0, result.returncode, result.stderr)
        calls = self.calls.read_text()
        self.assertLess(calls.index("image tag sha256:old"), calls.index("build platform"))
        self.assertLess(calls.index("cp previous:/app/platform.jar"), calls.index("up --no-build"))
        self.assertIn("platform --previous", calls)
        self.assertIn("--wait --wait-timeout 180 platform", calls)
        self.assertNotIn(" down", calls)

    def test_failed_compose_deployment_restores_image_and_returns_failure(self):
        result = self.invoke("compose", fail=True)
        self.assertNotEqual(0, result.returncode)
        calls = self.calls.read_text()
        self.assertIn("image tag sspks-platform-rollback:old test-platform", calls)
        self.assertEqual(2, calls.count("up --no-build"))
        self.assertIn("已恢复旧镜像", result.stderr)
        self.assertFalse((self.repo / "deploy/compose/.upgrade.lock").exists())

    def test_failed_first_install_stops_only_the_service_and_keeps_the_volume(self):
        result = self.invoke("compose", fail=True, container="")
        self.assertNotEqual(0, result.returncode)
        calls = self.calls.read_text()
        self.assertIn("stop platform", calls)
        self.assertNotIn(" down", calls)
        self.assertNotIn("image tag", calls)
        self.assertNotIn("volume", calls)


if __name__ == "__main__":
    unittest.main()
