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
PROBES = {"sspks_app_probe.py", "sspks_probe_steps.py", "sspks_probe_http.py", "sspks_probe_pg.py"}
PROBES.update({
    "sspks_acceptance.py",
    "sspks_accept_discovery.py",
    "sspks_accept_openapi.py",
    "sspks_accept_plan.py",
    "sspks_accept_runtime.py",
    "sspks_accept_sandbox.py",
    "sspks_accept_services.py",
    "acceptance-extensions.json",
})
RESOURCES = set("sspks_resources.py sspks_downloads.py sspks_pool.py sspks_monitor.py sspks_git_acquire.py sspks_git_batches.py sspks_git_cache.py".split())
FILES = {
    **{name: ROOT / "worker" / name for name in RESOURCES},
    **{name: ROOT / "worker" / name for name in PROBES},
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

    def test_macos_rejects_missing_application_probe(self):
        # macOS 用通配符收集执行端，即使缺文件也能复制成功，必须由运行时检查拦截。
        (self.source / "worker/sspks_probe_http.py").unlink()
        with self.assertRaises(subprocess.CalledProcessError) as failure:
            self.stage("stage-macos.sh", stderr=subprocess.PIPE)
        self.assertIn("缺少应用升级验收脚本", failure.exception.stderr.decode())
        self.assertFalse((self.root / "release/SHA256SUMS").exists())

    def test_macos_rejects_missing_verification_tool(self):
        (self.source / "worker/sspks_accept_runtime.py").unlink()
        with self.assertRaises(subprocess.CalledProcessError):
            self.stage("stage-macos.sh", stderr=subprocess.PIPE)
        self.assertFalse((self.root / "release/SHA256SUMS").exists())

    def test_systemd_archive_and_runtime_rollback_list(self):
        release = self.stage("package-systemd.sh")
        with tarfile.open(next(release.glob("*.tar.gz"))) as archive:
            manifest = archive.extractfile("SHA256SUMS").read().decode().splitlines()
            upgrade = archive.extractfile("upgrade-systemd.sh").read().decode()
            module = archive.extractfile("sspks_package.py").read().decode()
            contract = archive.extractfile(CONTRACT).read().decode()
            for name, source in FILES.items():
                data = archive.extractfile(name).read()
                self.assertEqual(data, source.read_bytes())
                self.assertIn(hashlib.sha256(data).hexdigest() + "  " + name, manifest)
        # 仅求值文件清单，不运行服务。适配器即使缺失也应列为必需，旧包按各自契约校验。
        inventory = upgrade[upgrade.index("required_files=("):upgrade.index('(\n    cd "$incoming"')]
        (release / "build-worker.py").write_text("from sspks_core import main")
        for source, verifier, expected in (
            ("from sspks_upgrade import install_hooks", None, set()),
            (module, "# bookorbit only", set(FILES) - PROBES - RESOURCES),
            (module, contract, set(FILES)),
        ):
            if verifier == contract:
                (release / "build-worker.py").write_text("from sspks_resources import Adapters\nfrom sspks_monitor import LiveResources")
            (release / "sspks_package.py").write_text(source)
            if verifier is not None:
                (release / CONTRACT).write_text(verifier)
            command = 'set -eu; incoming=$1; worker_files=(build-worker.py build-spk.sh); worker_update=false\n'
            command += inventory + '\nprintf "%s\\n" "${required_files[@]}" --- "${runtime_files[@]}"'
            result = subprocess.check_output(["bash", "-c", command, "inventory", str(release)], text=True)
            for items in result.split("---\n"):
                self.assertEqual(set(FILES).intersection(items.splitlines()), expected)


if __name__ == "__main__":
    unittest.main()
