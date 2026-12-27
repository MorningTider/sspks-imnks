"""Check pool installation without touching system services or an existing account."""
import os
from pathlib import Path
import subprocess
import sys
import tempfile
import unittest

ROOT = Path(__file__).resolve().parents[1]


class WorkerLaunchTest(unittest.TestCase):
    def test_macos_launchers_preserve_other_workers_and_reject_credential_drift(self):
        script = (ROOT / "deploy/upgrade-macos.sh").read_text()
        setup = script[script.index("prepare_pool() {"):script.index("\nidle\nif [[ -n")]
        with tempfile.TemporaryDirectory(prefix="Worker test ") as directory:
            app = Path(directory)
            (app / "venv/bin").mkdir(parents=True)
            (app / "venv/bin/python").symlink_to(sys.executable)
            (app / "runtime").symlink_to(ROOT / "worker")
            pool = app / "pool"
            subprocess.run([sys.executable, "-B", str(app / "runtime/build-worker.py"),
                            "--init-pool", str(pool), "--count", "3", "--prefix", "east"], check=True)
            for name, value in {"platform": "SPK_WORKER_REGISTRATIONS", "worker": "SPK_WORKER_POOL"}.items():
                (app / f"run-{name}.sh").write_text('#!/bin/bash\nset -eu\napp="$1"\nexec /bin/echo "$' + value + '"\n')
            env = {"PATH": os.environ["PATH"], "SPK_WORKER_REGISTRATIONS": "other=" + "a" * 64}

            def stage(index):
                folder = app / str(index)
                folder.mkdir()
                command = "set -eu; app=$1; stage=$1; SSPKS_POOL_NAME=pool\n" + setup + '\nprepare_pool "$2"\n'
                return subprocess.run(["bash", "-c", command, "prepare", app, folder],
                                      env=env, capture_output=True, text=True)

            for index in range(2):
                result = stage(index)
                self.assertEqual(0, result.returncode, result.stderr)
                for name in ("platform", "worker"):
                    path = app / str(index) / f"run-{name}.sh"
                    output = subprocess.check_output(["bash", path, app], env=env, text=True).strip()
                    if name == "platform":
                        self.assertEqual(["other", "east-1", "east-2", "east-3"],
                                         [key.split("=")[0] for key in output.split(",")])
                    else:
                        self.assertEqual(str(pool), output)
                    path.replace(app / path.name)
            (pool / "registrations.env").write_text("export SPK_WORKER_REGISTRATIONS=bad\n")
            self.assertNotEqual(0, stage(3).returncode)

    def test_macos_pool_removes_private_launchers_on_preflight_error_and_rollback(self):
        script = (ROOT / "deploy/upgrade-macos.sh").read_text()
        # Use only the launcher preparation and rollback code. Never stop real services.
        preflight = script[script.index("prepare_pool() {"):script.index("\nsudo -v")]
        rollback = script[script.index("previous=$(mktemp"):script.index("\nstop_service worker\n")]
        with tempfile.TemporaryDirectory(prefix="Worker upgrade ") as directory:
            app, stage = Path(directory) / "app", Path(directory) / "release"
            stage.mkdir()
            (stage / "runtime").symlink_to(ROOT / "worker")
            (app / "venv/bin").mkdir(parents=True)
            (app / "venv/bin/python").symlink_to(sys.executable)
            subprocess.run([sys.executable, "-B", str(stage / "runtime/build-worker.py"),
                            "--init-pool", str(app / "pool"), "--count", "2"], check=True)
            for name in ("platform", "worker"):
                (app / f"run-{name}.sh").write_text('app="$1"\nexec /bin/true\n')

            def run(check_only):
                command = (
                    'set -euo pipefail; umask 077; app=$1; stage=$2; CHECK_ONLY=$3; SSPKS_POOL_NAME=pool\n'
                    'idle() { :; }\n' + preflight + '\n' + rollback +
                    '\n[[ "$launch" == "$app"/.pool-launch.* && -f "$launch/run-platform.sh" ]]\nexit 42\n'
                )
                result = subprocess.run(["bash", "-c", command, "preflight", app, stage, str(check_only)],
                                        env={"PATH": os.environ["PATH"]}, capture_output=True, text=True)
                self.assertEqual(["runtime"], [path.name for path in stage.iterdir()])
                self.assertFalse(list(app.glob(".pool-launch.*")))
                return result

            self.assertEqual(0, run(1).returncode)
            self.assertEqual(42, run(0).returncode)
            # Platform copy already exists when preparing the second script fails.
            (app / "run-worker.sh").write_text('app="$1"\n')
            failed = run(1)
            self.assertNotEqual(0, failed.returncode)
            self.assertIn("Unsupported launcher: run-worker.sh", failed.stderr)

    def test_systemd_drop_in_supports_long_running_pool_and_drain(self):
        unit = (ROOT / "deploy/sspks-worker-pool.conf").read_text()
        self.assertIn("Type=exec", unit)
        self.assertIn("ExecReload=/bin/kill -USR1 $MAINPID", unit)
        self.assertIn("SPK_WORKER_POOL=/var/lib/sspks-build-worker/pool", unit)
        # Old installed base units have ProtectSystem=strict but no cache root.
        cache = "Environment=SPK_WORKER_RESOURCE_ROOT=/var/lib/sspks-build-worker/resources"
        self.assertIn(cache, unit.splitlines())
        service = (ROOT / "deploy/sspks-build-worker.service").read_text().splitlines()
        self.assertIn(cache, service)
        self.assertIn("StateDirectory=sspks-build-worker", service)
        upgrade = (ROOT / "deploy/upgrade-systemd.sh").read_text()
        self.assertLess(upgrade.index("systemctl reload"), upgrade.index("worker_state=$(systemctl"))
