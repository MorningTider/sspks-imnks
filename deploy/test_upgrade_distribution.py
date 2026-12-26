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
CONTRACT = "sspks_upgrade_contract.py"
CONFIG = "upgrade-contracts.json"
FILES = {
    "sspks_upgrade_rehearsal.py": ROOT / "worker/sspks_upgrade_rehearsal.py",
    CONTRACT: ROOT / "worker" / CONTRACT,
    CONFIG: ROOT / "server/src/main/resources" / CONFIG,
    "verify_schema_upgrade.py": ROOT / "deploy/bookorbit/verify_schema_upgrade.py",
    "native_probe.py": ROOT / "deploy/bookorbit/native_probe.py",
}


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
            jar.write(FILES[CONFIG], "BOOT-INF/classes/" + CONFIG)

    def stage(self, script):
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
                       cwd=self.source, stdout=subprocess.DEVNULL, check=True)
        return output

    def test_macos_runtime_and_manifest(self):
        release = self.stage("stage-macos.sh")
        manifest = (release / "SHA256SUMS").read_text().splitlines()
        for name, source in FILES.items():
            data = (release / "runtime" / name).read_bytes()
            self.assertEqual(data, source.read_bytes())
            self.assertIn(hashlib.sha256(data).hexdigest() + "  runtime/" + name, manifest)

    def test_systemd_archive_and_runtime_rollback_list(self):
        release = self.stage("package-systemd.sh")
        with tarfile.open(next(release.glob("*.tar.gz"))) as archive:
            manifest = archive.extractfile("SHA256SUMS").read().decode().splitlines()
            upgrade = archive.extractfile("upgrade-systemd.sh").read().decode()
            module = archive.extractfile("sspks_package.py").read().decode()
            for name, source in FILES.items():
                data = archive.extractfile(name).read()
                self.assertEqual(data, source.read_bytes())
                self.assertIn(hashlib.sha256(data).hexdigest() + "  " + name, manifest)
        # 仅求值文件清单，兼容未使用升级契约的旧包。
        inventory = upgrade[upgrade.index("required_files=("):upgrade.index('(\n    cd "$incoming"')]
        (release / "build-worker.py").write_text("from sspks_core import main")
        for source in (module, "from sspks_upgrade import install_hooks"):
            (release / "sspks_package.py").write_text(source)
            command = 'set -eu; incoming=$1; worker_files=(build-worker.py build-spk.sh); worker_update=false\n'
            command += inventory + '\nprintf "%s\\n" "${required_files[@]}" --- "${runtime_files[@]}"'
            result = subprocess.check_output(["bash", "-c", command, "inventory", str(release)], text=True)
            for items in result.split("---\n"):
                self.assertEqual(set(FILES).intersection(items.splitlines()), set(FILES) if source == module else set())


if __name__ == "__main__":
    unittest.main()
