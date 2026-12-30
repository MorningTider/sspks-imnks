"""Check the permissions actually stored in managed DSM archives."""

from pathlib import Path
import stat
import subprocess
import sys
import tarfile
import tempfile
import unittest

from sspks.packaging import sspks_package as package


PACKAGER = Path(__file__).resolve().parents[1] / "package-spk.py"
SCRIPT = "#!/bin/sh\nexit 0\n"


class PackagePermissionsTest(unittest.TestCase):
    def setUp(self):
        directory = tempfile.TemporaryDirectory()
        self.addCleanup(directory.cleanup)
        self.root = Path(directory.name)
        self.payload = self.root / "payload"
        # Application files can use the same names as DSM hooks.
        private = self.payload / "scripts"
        private.mkdir(mode=0o700, parents=True)
        (private / "preupgrade").touch(mode=0o600)
        self.artifact = self.root / "output.spk"

    def prepare(self, project, helper):
        recipe = {"template": "package", "serviceScript": SCRIPT,
                  "packageInfo": f'package="{project}"\nversion="1.0-1"\narch="x86_64"\n'}
        self.metadata = package.prepare_package_metadata(self.root, recipe, None)
        scripts = self.metadata / "scripts"
        scripts.chmod(0o700)
        for name in ("start-stop-status", "preupgrade", helper):
            script = scripts / name
            script.write_text(SCRIPT + f"# {project} {name}\n")
            script.chmod(0o700)
        return scripts

    def assemble(self):
        return subprocess.run([sys.executable, "-B", PACKAGER, self.payload, self.metadata, self.artifact],
                              umask=0o077, capture_output=True, text=True, timeout=20)

    def test_private_inputs_yield_runnable_dsm_hooks_without_exposing_application_files(self):
        scripts = self.prepare("sample-one", "check-state.sh")
        result = self.assemble()
        self.assertEqual(result.returncode, 0, result.stderr)
        package.validate_spk(self.artifact, self.metadata, native=True)
        with tarfile.open(self.artifact) as spk:
            for path in [scripts, *scripts.iterdir()]:
                member = spk.getmember(path.relative_to(self.metadata).as_posix())
                self.assertEqual((member.uid, member.gid, member.mode), (0, 0, 0o755), path.name)
                self.assertEqual(stat.S_IMODE(path.stat().st_mode), 0o700, path.name)
                if path.is_file():
                    self.assertEqual(spk.extractfile(member).read(), path.read_bytes())
            self.assertEqual(spk.getmember("scripts/postinst").mode, 0o755)
            with tarfile.open(fileobj=spk.extractfile("package.tgz"), mode="r:gz") as payload:
                self.assertEqual(payload.getmember("scripts").mode, 0o700)
                self.assertEqual(payload.getmember("scripts/preupgrade").mode, 0o600)

    def test_nonexecutable_hook_is_not_promoted(self):
        scripts = self.prepare("sample-two", "migrate")
        (scripts / "preupgrade").chmod(0o600)
        result = self.assemble()
        self.assertNotEqual(result.returncode, 0)
        self.assertIn("preupgrade", result.stderr)
        self.assertFalse(self.artifact.exists())

    def test_scripts_directory_must_not_be_a_symlink(self):
        scripts = self.prepare("sample-two", "migrate")
        target = scripts.rename(self.root / "external-hooks")
        scripts.symlink_to(target, target_is_directory=True)
        result = self.assemble()
        self.assertNotEqual(result.returncode, 0)
        self.assertIn("scripts", result.stderr)
        self.assertFalse(self.artifact.exists())

    def test_managed_validation_rejects_unusable_and_privileged_modes(self):
        self.prepare("sample-two", "migrate")
        result = self.assemble()
        self.assertEqual(result.returncode, 0, result.stderr)
        package.validate_spk(self.artifact, self.metadata, native=True)
        changed = self.root / "private.spk"
        for name, mode in (("scripts", 0o700), ("scripts/preupgrade", 0o700),
                           ("scripts/migrate", 0o700), ("scripts/postinst", 0o700),
                           ("scripts/start-stop-status", 0o4755)):
            with self.subTest(name=name, mode=oct(mode)):
                with tarfile.open(self.artifact) as spk, tarfile.open(changed, "w") as altered:
                    for item in spk:
                        if item.name == name:
                            item.mode = mode
                        altered.addfile(item, spk.extractfile(item) if item.isfile() else None)
                with self.assertRaises(package.SpkValidationError):
                    package.validate_spk(changed, self.metadata, native=True)
                # Imported packages do not inherit managed recipe mode requirements.
                if mode == 0o700:
                    package.validate_spk(changed, native=True)
