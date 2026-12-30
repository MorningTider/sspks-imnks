"""Project-scoped catalog. Registry I/O is simulated, probes never run a project."""
from pathlib import Path
import os
import tempfile
import time
import unittest
from unittest.mock import patch

from sspks.build import sspks_environment as env
from sspks.runtime.sspks_core import DependencyArchiveError

BASE = "sha256:" + "a"*64
RUNNER = "sha256:" + "b"*64
SOURCE = "registry.example/tool/runner@sha256:" + "c"*64


class CatalogTest(unittest.TestCase):
    def setUp(self):
        self.temp = tempfile.TemporaryDirectory()
        self.addCleanup(self.temp.cleanup)
        self.folder = Path(self.temp.name)
        self.policy = dict(enabled=True, baseImage=BASE, candidates=[RUNNER], generate=False,
                           catalog=dict(sources={RUNNER: SOURCE}, requirements={}, allowUpgrade=True))
        self.step = dict(autoToolchain="script", executor="shell", image=BASE, command="python3 app.py",
                         toolchainLock="linux/amd64;bash=5.2;python=13.0")
        self.env = {"SPK_WORKER_EMPTY_SOURCE":"1"}
        self.old = {"bash":"5.2.4", "python":"13.0.0"}
        self.new = {"bash":"5.2.4", "python":"13.8.1"}
        self.cached = {BASE}
        for ctx in [patch.dict(os.environ, SPK_WORKER_TARGET_PLATFORM="linux/amd64",
                               SPK_BUILD_IMAGE_REGISTRIES="registry.example", SPK_TOOLCHAIN_PUBLIC_ENABLED="true",
                               SPK_WORKER_RESOURCE_ROOT=str(self.folder/"cache")),
                    patch.object(env,"inspect_cached_image",side_effect=lambda image,**kw:
                        (None,image,"linux/amd64") if image in self.cached else None),
                    patch.object(env,"recover",return_value=False),
                    patch.object(env,"record_image"),
                    patch.object(env,"probe",side_effect=lambda image,*args: self.old if image==BASE else self.new),
                    patch.object(env,"trial")]:
            ctx.start()
            self.addCleanup(ctx.stop)

    def run_step(self, **options):
        return env.preflight({"environmentPlan":self.policy, **options},[self.step],self.folder,"1"*40,self.env,
                             time.monotonic()+90)[0]

    def test_download_and_exact_python_upgrade(self):
        def pull(reference, workspace, **options):
            self.assertEqual(SOURCE, reference)
            self.cached.add(RUNNER)
            return {"actualImageId":RUNNER}
        self.policy["catalog"]["requirements"] = {"python":">= 13.8, <14"}
        with patch("sspks.sources.sspks_image_recovery.prepare_image",side_effect=pull) as fetch:
            selected = self.run_step()
            self.assertEqual(RUNNER,selected["image"])
            self.assertIn("python=13.8.1",selected["toolchainLock"])
            self.assertIn("python=13.0",self.step["toolchainLock"])
            self.run_step()
            fetch.assert_called_once()

    def test_explicit_permission_only_and_no_downgrade(self):
        self.cached.add(RUNNER)
        self.policy["catalog"]["requirements"] = {"python":">= 13.8"}
        self.policy["catalog"]["allowUpgrade"]=False
        with self.assertRaises(DependencyArchiveError):
            self.run_step()
        self.policy["catalog"].update(allowUpgrade=True,requirements={"python":"<13"})
        self.new["python"]="12.0.0"
        with self.assertRaises(DependencyArchiveError):
            self.run_step()

    def test_no_remote_on_replay_revocation_or_unapproved_host(self):
        self.policy["catalog"]["requirements"]={"python":">13.5"}
        with patch("sspks.sources.sspks_image_recovery.prepare_image") as fetch:
            self.assertEqual(self.run_step(replay=True),self.step)
            for settings in [{"SPK_BUILD_IMAGE_REGISTRIES":"other.example"},{"SPK_TOOLCHAIN_PUBLIC_ENABLED":"false"}]:
                with patch.dict(os.environ,**settings), self.assertRaises(DependencyArchiveError):
                    self.run_step()
            fetch.assert_not_called()
            fetch.return_value={"actualImageId":BASE}
            with self.assertRaises(DependencyArchiveError):
                self.run_step()

    def test_generic_custom_compiler_and_system_library(self):
        self.cached.add(RUNNER)
        self.policy["catalog"]["requirements"] = {"tool:crystal":">=1.8","lib:libxml-2.0":">=2"}
        self.new.update({"tool:crystal":"1.9", "lib:libxml-2.0":"2.13.0", "python":"13.0.1"})
        self.assertEqual(RUNNER,self.run_step()["image"])
        for name in ("tool:bad;id","lib:x/y","lib:-e","tool:$(echo)","unsupported"):
            self.policy["catalog"]["requirements"]={name:"*"}
            with self.assertRaises(DependencyArchiveError):
                self.run_step()

    def test_portable_kit_and_wrong_remapped_version(self):
        self.cached.add(RUNNER)
        self.policy.update(generate=True)
        self.policy["catalog"]["requirements"]={"lib:sqlite3":">=3.4","tool:crystal":"1.9"}
        kit={"lib:sqlite3":"3.8","tool:crystal":"1.9.2"}
        private="sha256:"+"e"*64
        self.cached.add(private)
        with patch.object(env,"probe",side_effect=[self.old,kit,{**self.old,**kit},self.old,kit,self.old]), \
                patch.object(env,"generate",return_value=private) as make, patch.object(env,"sandbox") as sandbox:
            self.assertEqual(self.run_step()["image"],private)
            self.assertEqual(make.call_args.args[1],{"kit0":RUNNER})
            self.assertEqual(sandbox.call_args.args[1],"test -d /opt/sspks-kit")
            with self.assertRaises(DependencyArchiveError):
                self.run_step()


    def test_aliases_are_checked_against_the_same_pin(self):
        self.cached.add(RUNNER)
        self.policy["catalog"]["requirements"]={"python3":">=13.8","nodejs":"28.x"}
        self.new["node"]="28.1.0"
        self.assertIn("python=13.8.1",self.run_step()["toolchainLock"])



class ProbeTest(unittest.TestCase):
    def test_preview_versions_do_not_satisfy_stable_pins_and_bare_jdk_works(self):
        with patch.object(env,"sandbox",return_value="node v28.0.0-rc.1\njdk javac 21\npython Python 3.14.0b2\njava openjdk version \"21\"\n"):
            self.assertEqual(env.probe(BASE,{k:env.COMMANDS[k] for k in ("node","jdk","java","python")},{},None),
                             {"jdk":"21","java":"21"})
