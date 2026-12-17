"""Offline CLI smoke test for the two generated recipe helpers with scratch-only inputs."""

from contextlib import chdir
import hashlib
import json
import os
from pathlib import Path
import secrets
import subprocess
import sys
import tarfile
from tempfile import TemporaryDirectory
from unittest.mock import patch

ROOT = Path(__file__).resolve().parents[2]
sys.path.insert(0, str(ROOT / "worker"))

import sspks_compose as compose
import sspks_native as native
from sspks_package import prepare_package_metadata, validate_spk, configure_compose_project
from test_container_recipes import elf_fixture


def check_recipe(folder, use_compose):
    # Exercise real Buildx, Compose config and SPK packaging. Only the scratch
    # path changes outside the isolated client. No image is loaded or started.
    source = folder / "source"
    source.mkdir()
    dockerfile = source / "Dockerfile"
    dockerfile.write_text("""FROM scratch
ARG MODE=missing
WORKDIR /opt/app
COPY app ./app
COPY mode-${MODE} ./mode
ENTRYPOINT ["./app"]
""")
    (source / "app").write_bytes(elf_fixture())
    (source / "app").chmod(0o755)
    (source / "mode-missing").write_text("default")
    (source / "mode-prod").write_text("production")
    pipeline = {"template": "buildkit-shell", "packageInfo": 'package="demo"\nversion="1.0-1"\n'}
    if use_compose:
        manifest = source / "compose.yml"
        manifest.write_text("""services:
  web:
    build:
      args: {MODE: prod}
    ports: ["${APP_PORT:-8181}:80"]
    volumes: ["./data:/data"]
""")
        pipeline["template"] = "compose"
        pipeline["packageInfo"] += 'install_dep_packages="ContainerManager>=1432"\n'
        js = "import {composeService} from './src/utils/containerRecipes.ts'; console.log(composeService('8181'))"
    else:
        js = ("import {nativeServiceScript} from './src/utils/nativeServiceScript.ts'; "
              "console.log(nativeServiceScript('./app', 'data', '', 180, 'sspks-native'))")
    pipeline["serviceScript"] = subprocess.check_output(
        ["node", "--experimental-strip-types", "--input-type=module", "-e", js], text=True, cwd=ROOT / "web")
    metadata = prepare_package_metadata(folder, pipeline, None)
    payload = folder / "payload"
    payload.mkdir()
    identity = {"SPK_PROJECT_SCOPE": secrets.token_hex(8), "SPK_SOURCE_COMMIT": secrets.token_hex(20)}
    with chdir(source), patch.dict(os.environ, identity), patch("tempfile.TemporaryDirectory",
            side_effect=lambda dir: TemporaryDirectory(dir=folder)):
        if use_compose:
            compose.build_bundle(manifest.name, hashlib.sha256(manifest.read_bytes()).hexdigest(), map_data=True)
            for part in Path(compose.BUNDLE).iterdir():
                part.rename(payload / part.name)
            configure_compose_project(payload, metadata, "input:web/sspks-bundle/compose.yaml", identity)
        else:
            native.build_native("Dockerfile", hashlib.sha256(dockerfile.read_bytes()).hexdigest(), "opt/app", "app")
            Path("sspks-native").rename(payload / "sspks-native")
    spk = folder / "demo.spk"
    subprocess.run([sys.executable, str(ROOT / "worker/package-spk.py"), payload, metadata, spk], check=True)
    validate_spk(spk, metadata, native=not use_compose)
    with tarfile.open(spk) as package, tarfile.open(fileobj=package.extractfile("package.tgz"), mode="r:gz") as inner:
        if use_compose:
            service = json.load(inner.extractfile("compose/compose.yaml"))["services"]["web"]
            assert service["volumes"][0]["type"] == "volume" and str(service["ports"][0]["published"]) == "8181"
            assert "build" not in service and service["pull_policy"] == "never"
            assert inner.getmember("image.tar.gz").size > 0
        else:
            assert inner.extractfile("sspks-native/app").read() == elf_fixture()
            assert inner.extractfile("sspks-native/mode").read() == b"default"
    print("PASS", pipeline["template"], "offline SPK")


if __name__ == "__main__":
    for enabled in (False, True):
        with TemporaryDirectory() as folder:
            check_recipe(Path(folder).resolve(), enabled)
