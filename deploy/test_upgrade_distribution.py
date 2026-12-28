"""离线检查两种发布包的升级验收文件，不进入部署或服务管理流程。"""
import hashlib
from pathlib import Path
import shutil
import subprocess
import tarfile
import tempfile
import unittest
from zipfile import ZipFile

ROOT = Path(__file__).resolve().parents[1]
WORKER = ROOT / "worker"
MANIFEST = WORKER / "runtime.list"
FILES = {name: WORKER / name for name in ("runtime.list", *MANIFEST.read_text().splitlines())}


class UpgradeDistributionTest(unittest.TestCase):
    def setUp(self):
        temporary = tempfile.TemporaryDirectory()
        self.addCleanup(temporary.cleanup)
        self.root = Path(temporary.name)
        self.source = self.root / "source"
        for name in ("worker", "deploy", "server/src/main/resources"):
            shutil.copytree(ROOT / name, self.source / name, ignore=shutil.ignore_patterns("__pycache__"))
        web = self.source / "web/dist"
        web.mkdir(parents=True)
        (web / "index.html").write_text("test")
        target = self.source / "server/target"
        target.mkdir()
        with ZipFile(target / "spk-platform-test.jar", "w") as jar:
            for name in ("upgrade-contracts.json", "acceptance-extensions.json", "architectures.json"):
                jar.write(FILES["sspks/config/" + name], "BOOT-INF/classes/" + name)

    def stage(self, script, *, stderr=None):
        # 复用本地临时输入替代 Git 归档、Maven 和 npm，不读取真实运行目录。
        command = """
            git() {
                case " $* " in
                    *" archive "*) tar -cf - server web worker deploy ;;
                    *" --show-toplevel "*) pwd ;;
                    *) printf '%040d\\n' 1 ;;
                esac
            }
            mvn() { :; }
            npm() { :; }
            source "$0" "$1"
        """
        output = self.root / "release"
        subprocess.run(["bash", "-c", command, "deploy/" + script, str(output)],
                       cwd=self.source, stdout=subprocess.DEVNULL, stderr=stderr, check=True)
        return output

    def test_macos_preflight_guards_manual_verification_in_new_database(self):
        app = self.root / "platform"
        (app / "data").mkdir(parents=True)
        script = (self.source / "deploy/upgrade-macos.sh").read_text()
        check = 'set -eu; app=$1\n' + script[script.index("idle() {"):script.index("start_service() {")] + 'idle\n'
        db = app / "data/platform.db"

        def preflight(sql):
            subprocess.run(["sqlite3", db, sql], check=True)
            return subprocess.run(["bash", "-c", check, "idle", app], capture_output=True).returncode

        self.assertEqual(0, preflight("CREATE TABLE spk_build_tasks(state); CREATE TABLE upstream_workflow_runs(state);"
                                      "CREATE TABLE spk_build_image_preparations(state);"))
        self.assertNotEqual(0, preflight("CREATE TABLE spk_verification_reports(status,created_at);"
                                         "INSERT INTO spk_verification_reports VALUES('RUNNING',strftime('%s','now')*1000);"))
        self.assertEqual(0, preflight("UPDATE spk_verification_reports SET created_at=0;"))

    def test_macos_runtime_and_manifest(self):
        release = self.stage("stage-macos.sh")
        manifest = (release / "SHA256SUMS").read_text().splitlines()
        for name, source in FILES.items():
            data = (release / "runtime" / name).read_bytes()
            self.assertEqual(data, source.read_bytes())
            self.assertIn(hashlib.sha256(data).hexdigest() + "  runtime/" + name, manifest)

    def test_release_builder_rejects_package_specific_worker_code(self):
        case = self.source / "worker/sspks/build/example.py"
        case.write_text('if package_id == "unregistered-custom-project":\n    pass\n')
        with self.assertRaises(subprocess.CalledProcessError) as failure:
            self.stage("stage-macos.sh", stderr=subprocess.PIPE)
        self.assertIn("sspks/build/example.py", failure.exception.stderr.decode())
        self.assertFalse((self.root / "release/SHA256SUMS").exists())

    def test_macos_rejects_missing_application_probe(self):
        (self.source / "worker/sspks/acceptance/sspks_probe_http.py").unlink()
        with self.assertRaises(subprocess.CalledProcessError) as failure:
            self.stage("stage-macos.sh", stderr=subprocess.PIPE)
        self.assertIn("Missing Worker file: sspks/acceptance/sspks_probe_http.py", failure.exception.stderr.decode())
        self.assertFalse((self.root / "release/SHA256SUMS").exists())

    def test_macos_rejects_missing_verification_tool(self):
        (self.source / "worker/sspks/acceptance/sspks_accept_runtime.py").unlink()
        with self.assertRaises(subprocess.CalledProcessError):
            self.stage("stage-macos.sh", stderr=subprocess.PIPE)
        self.assertFalse((self.root / "release/SHA256SUMS").exists())

    def test_systemd_archive_and_runtime_rollback_list(self):
        release = self.stage("package-systemd.sh")
        with tarfile.open(next(release.glob("*.tar.gz"))) as archive:
            manifest = archive.extractfile("SHA256SUMS").read().decode().splitlines()
            upgrade = archive.extractfile("upgrade-systemd.sh").read().decode()
            for name, source in FILES.items():
                data = archive.extractfile(name).read()
                self.assertEqual(data, source.read_bytes())
                self.assertIn(hashlib.sha256(data).hexdigest() + "  " + name, manifest)
            archive.extractall(release, filter="data")
        required, runtime = self.inventory(upgrade, release)
        self.assertTrue(set(FILES) <= required)
        self.assertEqual({name for name in FILES if "/" not in name}, runtime.intersection(FILES))
        self.assertIn('mv "$incoming/sspks" sspks', upgrade)
        self.assertIn('mv "$rollback_dir/previous-sspks" sspks', upgrade)

    @staticmethod
    def inventory(upgrade, release):
        # 只执行清单解析，不触发安装、服务管理或回滚。
        inventory = upgrade[upgrade.index("required_files=("):upgrade.index('(\n    cd "$incoming"')]
        command = 'set -eu; incoming=$1; worker_files=(build-worker.py build-spk.sh); worker_update=false\n'
        command += inventory + '\nprintf "%s\\n" "${required_files[@]}" --- "${runtime_files[@]}"'
        result = subprocess.check_output(["bash", "-c", command, "inventory", str(release)], text=True)
        return [set(items.splitlines()) for items in result.split("---\n")]

    def test_systemd_accepts_legacy_flat_inventory(self):
        upgrade = (ROOT / "deploy/upgrade-systemd.sh").read_text()
        (self.root / "build-worker.py").write_text("from sspks_core import main")
        (self.root / "sspks_package.py").write_text("from sspks_upgrade_contract import prepare")
        for files in self.inventory(upgrade, self.root):
            self.assertTrue({"build-worker.py", "sspks_core.py", "sspks_upgrade_contract.py",
                             "upgrade-contracts.json", "verify_schema_upgrade.py", "native_probe.py"} <= files)
            self.assertNotIn("runtime.list", files)

    def test_manifest_contains_each_runtime_file_once(self):
        files = [*WORKER.glob("*.*"), *(WORKER / "sspks").rglob("*")]
        expected = {str(file.relative_to(WORKER)) for file in files
                    if file.is_file() and file.suffix in (".py", ".sh", ".png", ".json")}
        self.assertEqual(sorted(expected), MANIFEST.read_text().splitlines())


if __name__ == "__main__":
    unittest.main()
