"""Run the release switch in a temporary installation with no live systemd or network calls."""
import fcntl
import hashlib
import os
from pathlib import Path
import shutil
import subprocess
import sys
import tarfile
import tempfile
import unittest
from zipfile import ZipFile


ROOT = Path(__file__).resolve().parents[2]
SCRIPT = ROOT / "deploy/systemd/upgrade-systemd.sh"
WORKER = ROOT / "worker"

# Exercise the real disk operations. Substitute only service state, the HTTP origin
# and selected I/O failures. Python's flock also works on test hosts without util-linux.
FIXTURE = r"""
flock() {
    python3 -B -c 'import fcntl; fcntl.flock(9, fcntl.LOCK_EX | fcntl.LOCK_NB)'
}
systemctl() {
    echo "$*" >> "$TEST_INSTALL_DIR/events"
    case "$1" in
        is-active) [[ "$3" == sspks-build-worker.timer ]] ;;
        show) echo inactive ;;
        start)
            if [[ "$2" == sspks-build-worker.timer && "$FAULT" == timer && $(cat revision) != old ]]; then
                return 1
            fi ;;
        stop) return 0 ;;
        *) return 1 ;;
    esac
}
curl() {
    case "${!#}" in
        */api/health) echo '{"status":"UP"}' ;;
        */assets/*) cat "web/assets/${expected_asset##*/}" ;;
        */) cat web/index.html ;;
        *) return 1 ;;
    esac
}
cp() {
    if [[ "$2" == platform.jar && "$FAULT" == partial ]]; then
        printf bad > "$3"
        return 1
    fi
    command cp "$@"
}
mv() {
    if [[ "$FAULT" == rollback && "${1##*/}" == previous-sspks ]]; then
        return 1
    fi
    if [[ ("$FAULT" == switch || "$FAULT" == rollback) && "${2##*/}" == next-build-spk.sh ]]; then
        return 1
    fi
    command mv "$@"
}
"""


class SystemdRollbackTests(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.release = tempfile.TemporaryDirectory()
        cls.addClassCleanup(cls.release.cleanup)
        root = Path(cls.release.name)
        cls.archive = root / "release.tar.gz"
        runtime = root / "runtime"
        runtime.mkdir()
        (runtime / "revision").write_text("b" * 40 + "\n")
        worker_files = ["runtime.list", *(WORKER / "runtime.list").read_text().splitlines()]
        for name in worker_files:
            target = runtime / name
            target.parent.mkdir(parents=True, exist_ok=True)
            shutil.copyfile(WORKER / name, target)
            target.chmod(0o600)
        with ZipFile(runtime / "platform.jar", "w") as jar:
            for file in (runtime / "sspks/config").glob("*.json"):
                jar.write(file, "BOOT-INF/classes/" + file.name)
        web = root / "web"
        (web / "assets").mkdir(parents=True)
        (web / "index.html").write_text('<script src="/assets/index-next.js"></script>')
        (web / "assets/index-next.js").write_text("next")
        with tarfile.open(runtime / "web.tar.gz", "w:gz") as output:
            output.add(web, arcname=".")
        names = [*worker_files, "platform.jar", "revision", "web.tar.gz"]
        (runtime / "SHA256SUMS").write_text("".join(
            f"{hashlib.sha256((runtime / name).read_bytes()).hexdigest()}  {name}\n" for name in names))
        with tarfile.open(cls.archive, "w:gz") as output:
            for name in [*names, "SHA256SUMS"]:
                output.add(runtime / name, arcname=name)

    def setUp(self):
        tmp = tempfile.TemporaryDirectory(prefix="systemd switch ")
        self.addCleanup(tmp.cleanup)
        self.home = Path(tmp.name)
        (self.home / "web").mkdir()
        with ZipFile(self.home / "platform.jar", "w") as jar:
            for name in ("upgrade-contracts.json", "acceptance-extensions.json"):
                jar.write(WORKER / "tests/fixtures/legacy" / name, "BOOT-INF/classes/" + name)
        self.old_jar = (self.home / "platform.jar").read_bytes()
        self.old = {"revision": "old", "build-worker.py": "old worker",
                    "build-spk.sh": "old script", "web/index.html": "old web"}
        for name, data in self.old.items():
            (self.home / name).write_text(data)

    def upgrade(self, fault=""):
        original = SCRIPT.read_text()
        self.assertEqual(original.count("install_dir=/opt/sspks-platform"), 1)
        script = FIXTURE + original.replace("install_dir=/opt/sspks-platform", 'install_dir="$TEST_INSTALL_DIR"')
        env = {"TEST_INSTALL_DIR": str(self.home), "SPK_RELEASE_HEALTH_ATTEMPTS": "1", "FAULT": fault,
               "PATH": str(Path(sys.executable).parent) + os.pathsep + os.environ["PATH"]}
        result = subprocess.run(["bash", "-c", script, "test-upgrade", str(self.archive)], cwd=self.home,
                                env=env, capture_output=True, text=True, timeout=30)
        if not fault:
            self.assertEqual(result.returncode, 0, result.stderr)
        else:
            self.assertNotEqual(result.returncode, 0)
            self.assertEqual(self.old_jar, (self.home / "platform.jar").read_bytes())
            for name, data in self.old.items():
                self.assertEqual((self.home / name).read_text(), data, name)
        return result

    def test_partial_jar_copy_does_not_touch_running_installation(self):
        self.upgrade("partial")
        self.assertEqual(next(self.home.glob("release.*/previous.jar.tmp")).read_text(), "bad")
        self.assertFalse((self.home / "events").exists())

    def test_competing_release_cannot_enter_switch(self):
        with (self.home / ".upgrade.lock").open("w") as lock:
            fcntl.flock(lock, fcntl.LOCK_EX)
            self.upgrade("busy")
        self.assertFalse(list(self.home.glob("release.*")))
        self.assertFalse((self.home / "events").exists())

    def test_failed_partial_switch_restores_flat_installation(self):
        result = self.upgrade("switch")
        self.assertIn("Restored previous application files", result.stderr)
        self.assertFalse((self.home / "sspks").exists())
        self.assertFalse((self.home / "runtime.list").exists())
        self.assertIn("start sspks-build-worker.timer", (self.home / "events").read_text())

    def test_failed_timer_restores_old_tree_revision_and_timer(self):
        (self.home / "sspks").mkdir()
        (self.home / "sspks/old.py").write_text("old module")
        result = self.upgrade("timer")
        self.assertIn("Restored previous application files", result.stderr)
        self.assertEqual((self.home / "sspks/old.py").read_text(), "old module")
        self.assertFalse((self.home / "sspks/build").exists())
        self.assertFalse((self.home / "sspks_acceptance.py").exists())
        self.assertEqual((self.home / "events").read_text().count("start sspks-build-worker.timer"), 2)

    def test_incomplete_rollback_never_restarts_the_mixed_installation(self):
        (self.home / "sspks").mkdir()
        (self.home / "sspks/old.py").write_text("old module")
        result = self.upgrade("rollback")
        self.assertIn("Release and rollback failed", result.stderr)
        self.assertEqual(next(self.home.glob("release.*/previous-sspks/old.py")).read_text(), "old module")
        self.assertNotIn("start sspks-", (self.home / "events").read_text())

    def test_success_sets_package_and_entry_permissions(self):
        self.upgrade()
        self.assertEqual(next(self.home.glob("release.*/previous.jar")).read_bytes(), self.old_jar)
        for name in ("upgrade-contracts.json", "acceptance-extensions.json", "baseline.json"):
            self.assertEqual((WORKER / "tests/fixtures/legacy" / name).read_bytes(),
                             (self.home / "sspks/config" / name).read_bytes())
        for directory in (self.home / "sspks").rglob("*"):
            expected = 0o755 if directory.is_dir() or directory.suffix == ".sh" else 0o644
            self.assertEqual(directory.stat().st_mode & 0o777, expected, str(directory))
        self.assertEqual((self.home / "build-spk.sh").stat().st_mode & 0o777, 0o755)
        self.assertEqual((self.home / "runtime.list").stat().st_mode & 0o777, 0o644)
        self.assertEqual((self.home / "revision").read_text().strip(), "b" * 40)


if __name__ == "__main__":
    unittest.main()
