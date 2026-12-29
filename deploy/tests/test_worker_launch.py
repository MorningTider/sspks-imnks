"""Check pool installation without touching system services or an existing account."""
import os
from pathlib import Path
import shutil
import sqlite3
import subprocess
import sys
import tempfile
import unittest
from zipfile import ZipFile

ROOT = Path(__file__).resolve().parents[2]


class WorkerLaunchTest(unittest.TestCase):
    def prepare(self, app, folder, name):
        script = (ROOT / "deploy/macos/upgrade-macos.sh").read_text()
        setup = script[script.index("prepare_pool() {"):script.index("\nidle\nif [[ -n")]
        folder.mkdir()
        command = "set -eu; app=$1; stage=$1; SSPKS_POOL_NAME=$3\n" + setup + '\nprepare_pool "$2"\n'
        return subprocess.run(["bash", "-c", command, "prepare", app, folder, name],
                              env={"PATH": os.environ["PATH"]}, capture_output=True, text=True)

    def test_managed_pool_needs_fresh_heartbeat_from_the_selected_manager(self):
        script = (ROOT / "deploy/macos/upgrade-macos.sh").read_text()
        check = script[script.index("manager_ready() {"):script.index("# 启动脚本可能")]
        with tempfile.TemporaryDirectory() as root:
            app = Path(root)
            (app / "data").mkdir()
            (app / "pool").mkdir()
            with sqlite3.connect(app / "data/platform.db") as db:
                db.execute("CREATE TABLE spk_worker_pools(pool TEXT,last_seen INTEGER)")
                db.executemany("INSERT INTO spk_worker_pools VALUES (?,?)", [("old", 1900), ("fresh", 2200)])
            db.close()
            for name, expected in [(None, 0), ("unknown", 1), ("old", 1), ("fresh", 0), ("invalid'", 1)]:
                if name:
                    (app / "pool/manager-name").write_text(name + "\n")
                command = 'set -eu; app=$1; SSPKS_POOL_NAME=pool\n' + check + 'manager_ready 2'
                result = subprocess.run(["bash", "-c", command, "probe", root])
                self.assertEqual(expected, result.returncode, name)

    def test_macos_launchers_preserve_other_workers_and_reject_credential_drift(self):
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

            for index in range(2):
                result = self.prepare(app, app / str(index), pool.name)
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
            self.assertNotEqual(0, self.prepare(app, app / "3", pool.name).returncode)

    def test_macos_manager_replaces_static_block_and_keeps_other_hosts(self):
        with tempfile.TemporaryDirectory(prefix="Pool manager ") as directory:
            app = Path(directory)
            (app / "venv/bin").mkdir(parents=True)
            (app / "venv/bin/python").symlink_to(sys.executable)
            (app / "runtime").symlink_to(ROOT / "worker")
            manager = app / "host-control"
            worker = [sys.executable, "-B", str(app / "runtime/build-worker.py")]
            subprocess.run([*worker, "--init-manager", manager, "--prefix", "east"], check=True)
            subprocess.run([*worker, "--init-pool", app / "old", "--count", "1"], check=True)
            secret = (manager / "manager-password").read_text().strip()
            prefix = '#!/bin/bash\nset -eu\napp="$1"\nexport SPK_WORKER_API_URL=https://platform.example\n'
            (app / "run-platform.sh").write_text(prefix +
                'exec /bin/echo "$SPK_WORKER_REGISTRATIONS" "${SPK_POOL_MANAGERS-}"\n')
            (app / "run-worker.sh").write_text(prefix +
                'exec /bin/echo "$SPK_WORKER_POOL" "$SPK_WORKER_POOL_MODE" "$SPK_WORKER_API_URL" '
                '"${SPK_POOL_MANAGERS-}${SPK_WORKER_PASSWORD-}${SPK_WORKER_REGISTRATIONS-}"\n')
            env = {"PATH": os.environ["PATH"], "SPK_WORKER_REGISTRATIONS": "other=" + "a" * 64,
                   "SPK_POOL_MANAGERS": "west=" + "b" * 64, "SPK_WORKER_PASSWORD": "c" * 64}
            for index, name in enumerate(["old", manager.name, manager.name, "old"]):
                folder = app / str(index)
                result = self.prepare(app, folder, name)
                self.assertNotIn(secret, result.stdout + result.stderr)
                self.assertEqual(0, result.returncode, result.stderr)
                for service in ("platform", "worker"):
                    path = folder / f"run-{service}.sh"
                    source = path.read_text()
                    self.assertNotIn(secret, source)
                    self.assertEqual(1, source.count("# SSPKS pool begin"))
                    self.assertEqual(0o700, path.stat().st_mode & 0o777)
                    path.replace(app / path.name)
                mode = "managed" if name == manager.name else "fixed"
                output = subprocess.check_output(["bash", app / "run-worker.sh", app], env=env, text=True)
                self.assertEqual(f"{app / name} {mode} https://platform.example", output.strip())
                values = subprocess.check_output(["bash", app / "run-platform.sh", app], env=env, text=True)
                workers, managers = values.split()
                if mode == "managed":
                    self.assertEqual(env["SPK_WORKER_REGISTRATIONS"], workers)
                    self.assertEqual("west=" + "b" * 64 + ",east=" + secret, managers)
                    duplicate = {**env, "SPK_POOL_MANAGERS": managers}
                    self.assertEqual(values, subprocess.check_output(["bash", app / "run-platform.sh", app],
                                                                     env=duplicate, text=True))
                else:
                    self.assertTrue(workers.startswith(env["SPK_WORKER_REGISTRATIONS"] + ",worker-1="))
                    self.assertEqual(env["SPK_POOL_MANAGERS"], managers)

            (manager / "manager-password").chmod(0o644)
            self.assertNotEqual(0, self.prepare(app, app / "bad-mode", manager.name).returncode)
            (manager / "manager-password").chmod(0o600)
            (manager / "registrations.env").write_text("export SPK_POOL_MANAGERS=wrong=" + secret + "\n")
            failed = self.prepare(app, app / "bad-credentials", manager.name)
            self.assertNotEqual(0, failed.returncode)
            self.assertNotIn(secret, failed.stdout + failed.stderr)

    def test_macos_pool_removes_private_launchers_on_preflight_error_and_rollback(self):
        script = (ROOT / "deploy/macos/upgrade-macos.sh").read_text()
        # Use only the launcher preparation and rollback code. Never stop real services.
        preflight = script[script.index("prepare_pool() {"):script.index("\nsudo -v")]
        rollback = script[script.index("previous=$(mktemp"):script.index("\nstop_service worker\n")]
        with tempfile.TemporaryDirectory(prefix="Worker upgrade ") as directory:
            root = Path(directory).resolve()
            app, stage = root / "app", root / "release"
            stage.mkdir()
            shutil.copytree(ROOT / "worker", stage / "runtime",
                            ignore=shutil.ignore_patterns("tests", "__pycache__"))
            (app / "runtime").mkdir(parents=True)
            with ZipFile(app / "runtime/platform.jar", "w") as jar:
                for name in ("acceptance-extensions.json", "upgrade-contracts.json"):
                    jar.write(ROOT / "worker/tests/fixtures/legacy" / name, "BOOT-INF/classes/" + name)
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

            check = run(1)
            self.assertEqual(0, check.returncode, check.stderr)
            self.assertEqual(42, run(0).returncode)
            # Platform copy already exists when preparing the second script fails.
            (app / "run-worker.sh").write_text('app="$1"\n')
            failed = run(1)
            self.assertNotEqual(0, failed.returncode)
            self.assertIn("Unsupported launcher: run-worker.sh", failed.stderr)

    def test_systemd_drop_in_supports_long_running_pool_and_drain(self):
        unit = (ROOT / "deploy/systemd/sspks-worker-pool.conf").read_text()
        self.assertIn("Type=exec", unit)
        self.assertIn("ExecReload=/bin/kill -USR1 $MAINPID", unit)
        self.assertIn("SPK_WORKER_POOL=/var/lib/sspks-build-worker/pool", unit)
        # Old installed base units have ProtectSystem=strict but no cache root.
        cache = "Environment=SPK_WORKER_RESOURCE_ROOT=/var/lib/sspks-build-worker/resources"
        self.assertIn(cache, unit.splitlines())
        service = (ROOT / "deploy/systemd/sspks-build-worker.service").read_text().splitlines()
        self.assertIn(cache, service)
        self.assertIn("StateDirectory=sspks-build-worker", service)
        upgrade = (ROOT / "deploy/systemd/upgrade-systemd.sh").read_text()
        self.assertLess(upgrade.index("systemctl reload"), upgrade.index("worker_state=$(systemctl"))
