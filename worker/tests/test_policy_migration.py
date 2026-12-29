"""Exercise two upgrades, rollback data, conflicts and a clean installation offline."""
import importlib.util
import json
from pathlib import Path
import shutil
import subprocess
import sys
import tempfile
import unittest
import zipfile

from sspks.config import migrate, registry
from tests.legacy_declarations import PREVIOUS


class PolicyMigrationTest(unittest.TestCase):
    def setUp(self):
        work = tempfile.TemporaryDirectory()
        self.addCleanup(work.cleanup)
        self.root = Path(work.name).resolve()
        self.old = self.root / "old"
        self.jar = self.root / "old.jar"
        self.target = self.root / "candidate"
        shutil.copytree(PREVIOUS, self.old)
        self.archive(self.jar, self.old)
        (self.old / registry.BASELINE).unlink()

    @staticmethod
    def archive(path, source, include_manifest=False):
        with zipfile.ZipFile(path, "w") as jar:
            for key in (*migrate.FILES, *((registry.BASELINE,) if include_manifest else ())):
                jar.write(source / key, migrate.PREFIX + key)

    def test_fresh_install_has_no_business_policy(self):
        self.assertEqual(registry.baseline(registry.BUNDLED),
                         ({}, {"bindings": {}, "profiles": {}, "migrations": {}}))

    def test_legacy_then_current_upgrade_retains_exact_prior_bytes(self):
        original = registry.baseline(PREVIOUS)
        migrate.migrate(self.jar, self.old, self.target, check=True)
        self.assertFalse(self.target.exists())
        migrate.migrate(self.jar, self.old, self.target)
        self.assertEqual(original, registry.baseline(self.target))
        self.assertFalse((self.old / registry.BASELINE).exists())
        second = self.root / "second"
        jar = self.root / "current.jar"
        self.archive(jar, registry.BUNDLED, True)
        migrate.migrate(jar, self.target, second)
        self.assertEqual(original, registry.baseline(second))
        for name in migrate.FILES:
            self.assertEqual((self.old / name).read_bytes(), (second / name).read_bytes())
        (self.target / registry.CONTRACTS).write_text("{}")
        with self.assertRaisesRegex(ValueError, "mismatch"):
            migrate.migrate(jar, self.target, self.root / "third")
        with self.assertRaises(ValueError):
            migrate.migrate(jar, None, self.root / "third")

    def test_legacy_worker_disagreement_and_malformed_data_block_migration(self):
        (self.old / registry.EXTENSIONS).write_text("{}")
        with self.assertRaisesRegex(ValueError, "不一致"):
            migrate.migrate(self.jar, self.old, self.target)
        self.archive(self.jar, self.old)
        with self.assertRaises(ValueError):
            migrate.migrate(self.jar, self.old, self.target)
        self.assertFalse(self.target.exists())

    def test_novel_package_and_retained_backup_can_be_migrated_without_a_name_table(self):
        values = json.loads((self.old / registry.EXTENSIONS).read_text())
        name = next(iter(values["profiles"]))
        values["bindings"] = {"a-different-service": name, "a-second-service": name}
        (self.old / registry.EXTENSIONS).write_text(json.dumps(values))
        self.archive(self.jar, self.old)
        migrate.migrate(self.jar, self.old, self.target)
        self.assertEqual(registry.baseline(self.target)[1], values)
        with self.assertRaises(ValueError):
            migrate.migrate(self.jar, self.old, self.target)

    def test_compose_migrates_without_the_source_tree_or_installed_worker(self):
        repo = Path(__file__).resolve().parents[2]
        app = self.root / "image"
        app.mkdir()
        shutil.copyfile(repo / "deploy/compose/acceptance.py", app / "acceptance.py")
        for line in (repo / ".dockerignore").read_text().splitlines():
            if not line.startswith("!worker/sspks/") or line.endswith("/"):
                continue
            for src in repo.glob(line[1:]):
                dest = app / "tools" / src.relative_to(repo / "worker")
                dest.parent.mkdir(parents=True, exist_ok=True)
                shutil.copyfile(src, dest)
        command = """import runpy, sys
from pathlib import Path
prepare = runpy.run_path("acceptance.py")["prepare"]
prepare(Path.cwd(), Path(sys.argv[1]))
"""
        subprocess.run([sys.executable, "-IBS", "-c", command, str(self.jar)], cwd=app, check=True)
        self.assertEqual(registry.baseline(PREVIOUS), registry.baseline(app / "acceptance"))

    def test_compose_volume_first_start_migration_and_repeated_upgrade(self):
        file = Path(__file__).resolve().parents[2] / "deploy/compose/acceptance.py"
        spec = importlib.util.spec_from_file_location("compose_baseline", file)
        module = importlib.util.module_from_spec(spec)
        spec.loader.exec_module(module)
        clean = self.root / "new"
        clean.mkdir()
        self.assertEqual(registry.baseline(registry.BUNDLED), module.prepare(clean))
        (self.root / "platform.db").touch()
        with self.assertRaisesRegex(ValueError, "已有平台"):
            module.prepare(self.root)
        old = registry.baseline(PREVIOUS)
        self.assertEqual(old, module.prepare(self.root, self.jar))
        self.assertEqual(old, module.prepare(self.root))
        self.assertEqual(old, module.prepare(self.root, self.jar))
        self.archive(self.jar, registry.BUNDLED, True)
        self.assertEqual(old, module.prepare(self.root, self.jar))
        (self.root / "acceptance" / registry.BASELINE).unlink()
        with self.assertRaises(ValueError):
            module.prepare(self.root)
