"""Exercise the isolated client with a recording Docker executable and no daemon."""
import base64
import json
from pathlib import Path
import subprocess
import sys
import tempfile
import unittest

from sspks.build import sspks_buildkit_pnpm as client


class BuildkitPnpmClientTest(unittest.TestCase):
    def setUp(self):
        temporary = self.enterContext(tempfile.TemporaryDirectory())
        self.root = Path(temporary).resolve()
        self.cli = self.root / "record arguments"
        self.cli.write_text(f"#!{sys.executable}\n" + """
from pathlib import Path
import json, sys
args = sys.argv[1:]
data = dict(args=args)
if '--build-context' in args and 'sspks-pnpm=/sspks-pnpm' in args:
    staged = Path(args[args.index('--file') + 1])
    data['recipe'] = staged.read_text()
    ignore = Path(str(staged) + '.dockerignore')
    if ignore.exists():
        data['ignore'] = ignore.read_text()
Path('result').write_text(json.dumps(data))
sys.exit(19 if '--push' in args else 0)
""")
        self.cli.chmod(0o700)

    def call(self, *args, status=0):
        record = self.root / "result"
        record.unlink(missing_ok=True)
        proc = subprocess.run([sys.executable, "-I", client.__file__, self.cli, "buildx", "build", *args],
                              capture_output=True, text=True, cwd=self.root)
        self.assertEqual(proc.returncode, status, proc.stderr)
        if status == 2:
            self.assertFalse(record.exists())
            return
        data = json.loads(record.read_text())
        if "recipe" in data:
            self.assertFalse(Path(data["args"][3]).parent.exists())
        return data

    def test_generated_context_preserves_cache_mount_preload_and_filter_arguments(self):
        context = self.root / "first project"
        context.mkdir()
        recipe = context / "Dockerfile"
        cache = "--mount=type=cache,id=$STORE,target=/store,sharing=locked"
        preload = "if [ ! -f /store/db ]; then tar -xf /inputs.tar -C /store; fi && "
        command = "pnpm --filter app... --filter 'lib *' install --frozen-lockfile --store-dir /store"
        build = "RUN pnpm --filter app run build\nRUN pnpm deploy --prod /out\n"
        source = f"FROM node AS build\nRUN {cache} {preload}{command}\n{build}"
        recipe.write_text(source)
        args = ["--cache-to", "type=local,dest=/tmp/cache", "--platform", "linux/amd64", "--build-arg", "A=a b",
                "--target", "build", "--output", "type=local,dest=dist", "--progress=plain", str(context)]
        data = self.call(*args)
        self.assertEqual(recipe.read_text(), source)
        self.assertEqual(list(context.iterdir()), [recipe])
        self.assertEqual(data["args"][:3], ["buildx", "build", "--file"])
        self.assertEqual(data["args"][4:], ["--build-context", "sspks-pnpm=/sspks-pnpm", *args])
        self.assertEqual(data["recipe"],
                         f"FROM node AS build\nRUN {cache} --network=none "
                         f"--mount=type=bind,from=sspks-pnpm,target=/sspks-pnpm,readonly "
                         f"{preload}node /sspks-pnpm/runner.cjs {base64.b64encode(command.encode()).decode()}\n{build}")

    def test_relative_file_multiline_existing_network_ignore_and_failure_cleanup(self):
        (self.root / "second").mkdir()
        other = self.root / "client files"
        other.mkdir()
        recipe = other / "Containerfile"
        recipe.write_text("FROM node\nRUN --network=none \\\n pnpm install \\\n --frozen-lockfile --prod\n")
        ignore = Path(str(recipe) + ".dockerignore")
        ignore.write_text("private\n")
        for selector in (["-f", "client files/Containerfile"], ["--file=client files/Containerfile"]):
            data = self.call(*selector, "--build-context", "shared=../shared", "--push", "second", status=19)
            self.assertEqual(data["ignore"], "private\n")
            self.assertEqual(data["recipe"].count("--network=none"), 1)
            raw = base64.b64decode(data["recipe"].split()[-1]).decode()
            self.assertEqual(raw.split(), ["pnpm", "install", "--frozen-lockfile", "--prod"])
            self.assertEqual(data["args"][6:], ["--build-context", "shared=../shared", "--push", "second"])
            self.assertTrue(recipe.read_text().startswith("FROM node\nRUN --network=none \\\n"))

    def test_unrelated_or_custom_builds_pass_through(self):
        command = "pnpm install --frozen-lockfile"
        for text in ("RUN pnpm install", "RUN pnpm install --no-frozen-lockfile",
                     "RUN pnpm run install --frozen-lockfile", "RUN pnpm --filter web run build",
                     f"RUN echo '{command}'", f"RUN {command} && curl https://example.test",
                     f"RUN --network=host {command}", f"RUN {command} --registry=https://example.test",
                     f"ENV NPM_CONFIG_REGISTRY=https://example.test\nRUN {command}",
                     f"RUN <<EOF\nRUN {command}\nEOF"):
            with self.subTest(text=text):
                (self.root / "Dockerfile").write_text("FROM node\n" + text)
                self.assertEqual(self.call(".")["args"], ["buildx", "build", "."])
        (self.root / "Dockerfile").write_text("FROM node\nRUN " + command)
        for args in (["-f", "-", "."], ["-f", "Dockerfile", "https://example.test/source.git"],
                     ["-f", "Dockerfile", "--file=Dockerfile", "."], ["-"],
                     ["--network", "host", "."], ["--network=host", "."],
                     ["--build-arg", "NPM_CONFIG_REGISTRY=https://example.test", "."]):
            self.assertEqual(self.call(*args)["args"], ["buildx", "build", *args])

    def test_local_registry_configuration_is_preserved(self):
        (self.root / "Dockerfile").write_text("FROM node\nCOPY . .\nRUN pnpm install --frozen-lockfile\n")
        for name, contents in ((".npmrc", "@scope:registry=https://example.test\n"),
                               ("pnpm-workspace.yaml", "registries:\n  default: https://example.test\n")):
            path = self.root / name
            path.write_text(contents)
            self.assertEqual(self.call(".")["args"], ["buildx", "build", "."])
            self.assertEqual(path.read_text(), contents)
            path.unlink()

    def test_named_context_stage_and_target_conflicts_never_override_source(self):
        recipe = self.root / "Dockerfile"
        recipe.write_text("FROM node\nRUN pnpm install --frozen-lockfile\n")
        self.call("--build-context=sspks-pnpm=../already", ".", status=2)
        self.call("--build-context", "sspks-pnpm:latest=../already", ".", status=2)
        for prefix in ("FROM node AS sspks-pnpm\nRUN ", "FROM node\nRUN --mount=type=cache,target=/sspks-pnpm "):
            recipe.write_text(prefix + "pnpm install --frozen-lockfile")
            self.call(".", status=2)
