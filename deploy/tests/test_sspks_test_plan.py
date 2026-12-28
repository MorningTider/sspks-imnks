"""测试机计划在本地文件树和内存服务上的正反向演练。"""
import contextlib
import io
import json
from pathlib import Path
import tarfile
import sys
import tempfile
import time
import unittest
from unittest.mock import patch
import uuid

sys.path.insert(0, str(Path(__file__).resolve().parents[1] / "tools"))
import sspks_test_plan as app


class TestInstallationPlan(unittest.TestCase):
    def setUp(self):
        stack = contextlib.ExitStack()
        self.addCleanup(stack.close)
        self.folder = Path(stack.enter_context(tempfile.TemporaryDirectory()))
        self.state = self.folder / "state"
        self.state.mkdir()
        self.packages = self.folder / "packages"
        self.packages.mkdir()
        self.log = []
        self.active = set()
        self.break_on = None
        self.refuse = False
        self.runtime = "Runtime"
        self.application = "WebService"
        self.base = self.create("Base", "1.0")
        self.old = self.create(self.runtime, "1.0")
        self.next = self.create(self.runtime, "2.0")
        self.target = self.create(self.application, "1.0")
        self.install(self.runtime, "1.0")
        for entry in ["data/test", "config/theme"]:
            file = self.variable(self.runtime) / entry
            file.parent.mkdir(parents=True)
            file.write_text("original")
        stack.enter_context(patch.multiple(app.nas, STATE=self.state, PACKAGES=self.packages,
                                            synopkg=self.synopkg, mount_id=lambda _: 14,
                                            stopped=lambda root, _: root.name not in self.active,
                                            running=lambda root: root.name in self.active,
                                            wait=lambda fn: app.check(fn(), "用例状态异常"),
                                            service=lambda root: ("active",[1]) if root.name in self.active else ("inactive", [])))
        stack.enter_context(patch.multiple(app, confirm_machine=lambda plan: None, variable=self.variable,
                                            remove_new=self.remove))
        now=int(time.time()*1000)
        self.plan=dict(id=str(uuid.uuid4()),deviceId=str(uuid.uuid4()),environment="TEST",required={},
                       sampledAt=now, expiresAt=now+360000, steps=[
                           dict(packageId="Base",target=self.base,baseline=None),
                           dict(packageId=self.runtime,target=self.next,baseline=self.old),
                           dict(packageId=self.application,target=self.target,baseline=None)
                       ])
        self.job=self.state / ("plan-"+self.plan["id"])
        self.approve()

    def approve(self):
        file=self.folder / "plan.json"
        file.write_text(json.dumps(self.plan))
        self.digest=app.digest(file)

    def create(self, name, version):
        path=self.folder / (name+"-"+version+".spk")
        data=self.metadata(name,version).encode()
        with tarfile.open(path,"w") as archive:
            info=tarfile.TarInfo("INFO")
            info.size=len(data)
            archive.addfile(info,io.BytesIO(data))
        return dict(artifactId=str(uuid.uuid4()),version=version,sha256=app.digest(path))

    @staticmethod
    def metadata(name, version):
        return f'package="{name}"\nversion="{version}"\n'

    def variable(self,name):
        return self.packages / name / "var"

    def install(self,name,version):
        self.active.add(name)
        self.variable(name).mkdir(parents=True,exist_ok=True)
        (self.packages / name / "INFO").write_text(self.metadata(name,version))

    def remove(self,name):
        self.log.append("remove "+name)
        (self.packages / name).rename(self.folder / ("deleted-"+name))

    def synopkg(self,action,argument):
        if action=="install":
            name,version=argument.stem.split("-")
            self.log.append(name+" "+version)
            if self.refuse and name==self.runtime and version=="1.0":
                raise app.Halt("拒绝降级")
            self.install(name,version)
            if name==self.runtime:
                (self.variable(name) / "data/test").write_text("migration")
                (self.variable(name) / "config/theme").unlink(missing_ok=True)
            if name==self.break_on:
                raise app.Halt("安装后失败")
        elif action=="stop":
            self.active.remove(argument)
        elif action=="start":
            self.active.add(argument)

    def run_plan(self):
        app.apply(self.plan,self.folder,self.digest,True)

    def test_plan_verified_before_first_install_then_snapshot_cleaned(self):
        app.validate(self.plan,self.folder)
        self.assertFalse(self.log)
        self.run_plan()
        self.assertEqual(self.log, ["Base 1.0","Runtime 2.0","WebService 1.0"])
        self.assertFalse((self.job / self.runtime).exists())
        self.assertIn("CLEANED",(self.job / "events.jsonl").read_text())
        with self.assertRaises(app.Halt):
            self.run_plan()

    def test_reverses_fresh_and_upgrade_steps_and_rechecks_both_directories(self):
        self.break_on=self.application
        with self.assertRaisesRegex(app.Halt,"均已回退"):
            self.run_plan()
        self.assertEqual(self.log[-3:], ["remove WebService","Runtime 1.0","remove Base"])
        self.assertEqual(self.active,{self.runtime})
        self.assertEqual(app.installed(self.runtime),"1.0")
        for file in ["data/test","config/theme"]:
            self.assertEqual((self.variable(self.runtime) / file).read_text(),"original")
        self.assertTrue((self.job / self.runtime / "config/theme").is_file())
        self.assertIn("REVERTED",(self.job / "events.jsonl").read_text())

    def test_refusal_keeps_dependencies_and_snapshots(self):
        self.break_on=self.application
        self.refuse=True
        with self.assertRaisesRegex(app.Halt,"恢复未确认"):
            self.run_plan()
        self.assertTrue((self.job / self.runtime / "data/test").is_file())
        self.assertIn("Base",self.active)
        self.assertIn("REVIEW",(self.job / "events.jsonl").read_text())

    def test_changed_digest_missing_baseline_and_absent_permission(self):
        with self.assertRaises(app.Halt):
            app.apply(self.plan,self.folder,self.digest,False)
        with self.assertRaises(app.Halt):
            app.apply(self.plan,self.folder,"0"*64,True)
        (self.folder/"Runtime-1.0.spk").write_bytes(b"invalid")
        with self.assertRaises(app.Halt):
            self.run_plan()
        self.assertFalse(self.log)

    def test_rejects_production_expiry_and_unverified_dependencies(self):
        for delta in [dict(environment="PRODUCTION"),dict(expiresAt=1),dict(required={"Missing":"1.0"})]:
            with self.assertRaises(app.Halt):
                app.validate(dict(self.plan,**delta),self.folder)
        self.assertFalse(self.log)

    def test_symlink_blocks_snapshot_and_restarts_existing_service(self):
        (self.variable(self.runtime)/"unsafe").symlink_to(self.folder)
        with self.assertRaises(app.Halt):
            self.run_plan()
        self.assertEqual(self.log,["Base 1.0","remove Base"])
        self.assertEqual(self.active,{self.runtime})

    def test_baseline_comparison_does_not_treat_padding_as_upgrade(self):
        self.assertEqual(app.version("1.0"), app.version("1.0.0-0"))

    def test_stop_failure_and_failed_restart_are_not_a_successful_rollback(self):
        with patch.object(app, "stop", side_effect=TimeoutError):
            with self.assertRaisesRegex(app.Halt, "恢复未确认"):
                self.run_plan()
        text = (self.job / "events.jsonl").read_text()
        self.assertNotIn("REVERTED", text)
        self.assertIn("REVIEW", text)
        self.assertIn("Base", self.active)

    def test_expiry_after_copy_restarts_old_version_without_installing(self):
        original = app.snapshot
        with patch.object(app.time, "time", return_value=time.time()) as clock:
            def expire(name, job):
                checksum = original(name, job)
                clock.return_value += 1000
                return checksum
            with patch.object(app, "snapshot", side_effect=expire):
                with self.assertRaisesRegex(app.Halt, "均已回退"):
                    self.run_plan()
        self.assertEqual(self.log, ["Base 1.0", "remove Base"])
        self.assertIn("Runtime", self.active)

    def test_failed_restart_during_prepare_protects_dependencies(self):
        with patch.object(app, "snapshot", side_effect=OSError), patch.object(app, "start", wraps=app.start) as initial:
            initial.side_effect = [None, app.Halt("启动失败")]
            with self.assertRaisesRegex(app.Halt, "恢复未确认"):
                self.run_plan()
        self.assertIn("Base", self.active)
        self.assertNotIn("REVERTED", (self.job / "events.jsonl").read_text())
