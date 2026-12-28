"""使用工作台响应样例验证离线迁移，测试不需要真实项目、NAS 或环境凭据。"""
import json
from pathlib import Path
import stat
import subprocess
import sys
import tempfile
import unittest

TOOL = Path(__file__).resolve().parents[1] / "tools/sspks_lifecycle_migration.py"


class LifecycleMigrationTest(unittest.TestCase):
    def setUp(self):
        temporary = tempfile.TemporaryDirectory()
        self.addCleanup(temporary.cleanup)
        self.root = Path(temporary.name)
        self.source = self.root / "pipelines.json"
        self.policy = self.root / "policy.json"
        self.output = self.root / "draft.json"
        self.executed = self.root / "unexpected"
        self.row = {
            "id": "group-21", "projectId": "project-A", "approvedBy": "tester", "template": "package",
            "schemaVersion": 1, "stages": [], "packageStep": None, "packageIconSource": "UPLOAD",
            "serviceScript": f"#!/bin/sh\ntouch '{self.executed}'\n",
            "preUpgrade": "#!/bin/sh\n# keep-script-original\nexit 0\n", "postUpgrade": None,
            "upgradePolicy": None, "cleanupAfterUpgrade": None,
        }
        self.save()
        self.set_policy({"paths": ["store"]})

    def save(self, package="generic-web"):
        info = (f'package="{package}"\nversion="2.4-1"\narch="noarch"\ndisplayname="sample"\n'
                'description="Demo"\nos_min_ver="7.0-40000"\n')
        self.row.update(packageInfo=info + 'maintainer="example"\n', packageInfoSource=info)
        self.write_response([dict(self.row, id="a-newer-revision"), self.row])

    def write_response(self, rows):
        self.source.write_text(json.dumps({"code": "0", "data": rows}))

    def set_policy(self, content):
        self.policy.write_text(json.dumps(content))

    def command(self, *extra, package="generic-web", cleanup="retain", fail=False):
        result = subprocess.run([sys.executable, "-B", TOOL, "--revisions", self.source,
                                 "--project", "project-A", "--revision", "group-21",
                                 "--package", package, "--policy", self.policy, "--cleanup", cleanup, *extra],
                                text=True, capture_output=True, timeout=15)
        self.assertNotIn("keep-script-original", result.stdout + result.stderr)
        self.assertNotIn("touch ", result.stdout + result.stderr)
        self.assertFalse(self.executed.exists())
        self.assertEqual(2 if fail else 0, result.returncode, result.stderr)
        return result.stderr if fail else json.loads(result.stdout)

    def test_generate_private_unapproved_draft_pinned_to_preview(self):
        original = self.source.read_bytes()
        report = self.command(cleanup="after-start")
        self.assertFalse(report["written"])
        self.assertFalse(self.output.exists())
        self.assertIn({"path": "/upgradePolicy/paths", "change": "add"}, report["changes"])
        self.assertIn("sspks-original-preupgrade", report["hooks"])
        self.assertTrue(report["warnings"])
        args = ("--output", self.output, "--expect", report["reviewSha256"])
        self.assertTrue(self.command(*args, cleanup="after-start")["written"])
        body = json.loads(self.output.read_text())
        self.assertNotIn("approvedBy", body)
        self.assertNotIn("id", body)
        self.assertNotIn("projectId", body)
        self.assertEqual(self.row["packageInfoSource"], body["packageInfo"])
        self.assertEqual(self.row["preUpgrade"], body["preUpgrade"])
        self.assertEqual(self.row["serviceScript"], body["serviceScript"])
        self.assertEqual({"mode": "KEEP", "revisionId": "group-21"}, body["packageIcon"])
        self.assertIs(body["cleanupAfterUpgrade"], True)
        self.assertEqual(0o600, stat.S_IMODE(self.output.stat().st_mode))
        self.command(*args, cleanup="after-start", fail=True)
        self.assertEqual(original, self.source.read_bytes())

    def test_arbitrary_ids_and_lifecycle_variants(self):
        policies = [
            {"paths": ["settings", "state"], "healthPort": 7123, "healthPath": "/api/info",
             "rules": {"conflictPackages": ["other"], "checkPorts": [7123], "optionalPaths": ["extensions"],
                       "migrationMarker": "settings/migrated", "versionField": "info.version",
                       "versionMode": "APPLICATION", "healthStatuses": "200"}},
            {"paths": ["preferences"], "healthPort": 9012, "healthPath": "/",
             "rules": {"usePackagePort": True, "healthStatuses": "200-399,401,403"}},
            {"paths": [], "rules": {"scriptBackup": {"pointer": ".marker", "requiredEntries": ["cfg"],
                                                    "optionalEntries": ["scripts"]}}},
            {"paths": [], "rules": {"scriptBackup": {"pointer": "state.json", "pointerField": "config.path",
                                                    "parent": "previous", "requiredEntries": ["options.json"]}}},
            {"paths": [], "rules": {"scriptBackup": {"archive": "old.tar", "requiredEntries": ["state"]}}},
            {"paths": ["state"], "rules": {"lifecycle": {"allowRestore": True, "verifyStart": True,
                                                        "persistentPaths": ["state"]}}},
        ]
        for index, policy in enumerate(policies):
            with self.subTest(index=index):
                package = f"custom.actor_{index}"
                self.save(package)
                self.set_policy(policy)
                report = self.command(package=package)
                self.assertEqual(package, report["packageId"])
                self.assertIn("sspks-upgrade", report["hooks"])
                self.assertEqual(index == 5, "sspks-restore" in report["hooks"])
                self.assertFalse(report["cleanupAfterUpgrade"]["after"])

    def test_application_preupgrade_is_verified_and_bound(self):
        self.row["preUpgrade"] = None
        self.save()
        self.set_policy({"paths": [], "rules": {"scriptBackup": {"archive": "copy.tar",
                                                                  "requiredEntries": ["state"]}}})
        self.command(fail=True)
        app = self.root / "application"
        (app / "payload").mkdir(parents=True)
        (app / "dsm/scripts").mkdir(parents=True)
        (app / "sspks-application.json").write_text(json.dumps({
            "schemaVersion": 1, "packageId": "generic-web", "version": "2.4-1"}))
        original = app / "dsm/scripts/preupgrade"
        original.write_text("#!/bin/sh\nexit 0\n")
        self.command("--application", app, fail=True)
        original.chmod(0o755)
        preview = self.command("--application", app)
        self.assertIn("sspks-original-preupgrade", preview["hooks"])
        original.write_text("#!/bin/sh\nexit 1\n")
        self.command("--application", app, "--output", self.output, "--expect", preview["reviewSha256"], fail=True)
        self.assertFalse(self.output.exists())

    def test_start_failure_restore_requires_valid_input_and_warns(self):
        policy = {"paths": ["store"], "rules": {"lifecycle": {
            "restoreOnStartFailure": True, "allowRestore": True, "verifyStart": True,
        }}}
        self.set_policy(policy)
        preview = self.command()
        self.assertTrue(any("替换数据目录" in item for item in preview["warnings"]))
        self.assertIn("sspks-restore", preview["hooks"])
        policy["paths"].append("other")
        self.set_policy(policy)
        self.command(fail=True)

    def test_changed_input_and_output_link_rejected(self):
        digest = self.command()["reviewSha256"]
        args = ("--output", self.output, "--expect", digest)
        self.command(*args, cleanup="after-start", fail=True)
        self.set_policy({"paths": ["other"]})
        self.command(*args, fail=True)
        self.assertFalse(self.output.exists())
        self.set_policy({"paths": ["store"]})
        original = self.source.read_bytes()
        self.output.symlink_to(self.source)
        self.command(*args, fail=True)
        self.assertEqual(original, self.source.read_bytes())

    def test_reject_wrong_revision_and_policy(self):
        self.command(package="wrong-package", fail=True)
        for override in ({"template": "application"}, {"projectId": "wrong-project"}, {"approvedBy": None},
                         {"id": "other"}, {"packageInfoSource": 'package="other"\nversion="2.4-1"\n'}):
            self.write_response([dict(self.row, **override)])
            self.command(fail=True)
        self.write_response([self.row, self.row])
        self.command(fail=True)
        self.source.write_text('{"schema":"sspks.workflow/v1"}')
        self.assertIn("配方引用", self.command(fail=True))
        self.save()
        for source in ('{"paths":["../state"]}', '{"paths":["a"],"paths":["b"]}', '{"paths":[]}',
                       '{"paths":["a"],"rules":{"conflictPackages":["generic-web"]}}'):
            self.policy.write_text(source)
            self.command(fail=True)

    def test_single_revision_icon_modes_and_noop(self):
        for source, path in ((None, None), ("PAYLOAD", "assets/icon.png")):
            self.source.write_text(json.dumps(dict(self.row, packageIconSource=source, payloadIconPath=path)))
            target = self.root / str(source)
            self.command("--output", target, "--expect", self.command()["reviewSha256"])
            draft = json.loads(target.read_text())
            if path:
                self.assertEqual(path, draft["payloadIconPath"])
                self.assertNotIn("packageIcon", draft)
            else:
                self.assertEqual({"mode": "ARCHIVE"}, draft["packageIcon"])
        self.row.update(upgradePolicy={"paths": ["store"]}, cleanupAfterUpgrade=False)
        self.save()
        preview = self.command()
        self.assertEqual([], preview["changes"])
        self.command("--output", self.output, "--expect", preview["reviewSha256"], fail=True)
        self.assertFalse(self.output.exists())


if __name__ == "__main__":
    unittest.main()
