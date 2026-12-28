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

from sspks.packaging import sspks_compose as compose
from sspks.packaging import sspks_native as native
from sspks.packaging import sspks_recipe as recipe
from sspks.packaging.sspks_package import prepare_package_metadata, validate_spk, configure_compose_project
from tests.test_container_recipes import elf_fixture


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
        (source / "config").mkdir()
        (source / "config/app.json").write_text('{"mode":"fixture"}')
        (source / "shared").mkdir()
        (source / "shared/seed").write_text("sample")
        manifest = source / "compose.yml"
        manifest.write_text("""services:
  web:
    build:
      args: {MODE: prod}
      additional_contexts: {shared: ./shared}
    ports: ["${APP_PORT:-8181}:80"]
    volumes: ["./data:/data", "./config:/app/config:ro"]
""")
        pipeline["template"] = "compose"
        pipeline["packageInfo"] += 'install_dep_packages="ContainerManager>=1432"\n'
        js = "import {composeService} from './src/utils/containerRecipes.ts'; console.log(composeService('8181'))"
    else:
        js = ("import {nativeServiceScript} from './src/utils/nativeServiceScript.ts'; "
              "console.log(nativeServiceScript('./sspks-run', 'data', '', 180, 'sspks-native'))")
    pipeline["serviceScript"] = subprocess.check_output(
        ["node", "--experimental-strip-types", "--input-type=module", "-e", js], text=True, cwd=ROOT / "web")
    metadata = prepare_package_metadata(folder, pipeline, None)
    payload = folder / "payload"
    payload.mkdir()
    identity = {"SPK_PROJECT_SCOPE": secrets.token_hex(8), "SPK_SOURCE_COMMIT": secrets.token_hex(20)}
    with chdir(source), patch.dict(os.environ, identity), patch("tempfile.TemporaryDirectory",
            side_effect=lambda dir: TemporaryDirectory(dir=folder)):
        if use_compose:
            compose.build_bundle(manifest.name, hashlib.sha256(manifest.read_bytes()).hexdigest(), map_data=True,
                                 parameters=["APP_PORT=8181"], include_data=["./config"])
            for part in Path(compose.BUNDLE).iterdir():
                part.rename(payload / part.name)
            configure_compose_project(payload, metadata, "input:web/sspks-bundle/compose.yaml", identity)
        else:
            pinned = hashlib.sha256(dockerfile.read_bytes()).hexdigest()
            compatible = recipe.contract(dockerfile.read_text(), True)
            dockerfile.write_text("# release update\n" + dockerfile.read_text())
            native.build_native("Dockerfile", pinned, "opt/app", "app", runtime="elf", compatible=compatible)
            Path("sspks-native").rename(payload / "sspks-native")
    spk = folder / "demo.spk"
    subprocess.run([sys.executable, str(ROOT / "worker/package-spk.py"), payload, metadata, spk], check=True)
    validate_spk(spk, metadata, native=not use_compose)
    with tarfile.open(spk) as package, tarfile.open(fileobj=package.extractfile("package.tgz"), mode="r:gz") as inner:
        if use_compose:
            service = json.load(inner.extractfile("compose/compose.yaml"))["services"]["web"]
            assert any(item["type"] == "volume" for item in service["volumes"])
            assert str(service["ports"][0]["published"]) == "8181"
            config = next(item for item in service["volumes"] if item["target"] == "/app/config")
            assert config["read_only"] and config["source"].startswith("./inputs/")
            assert inner.extractfile("compose/" + config["source"][2:] + "/app.json").read() == b'{"mode":"fixture"}'
            resource = json.load(package.extractfile("conf/resource"))["docker-project"]
            assert resource["preload-image"] == "image.tar.gz"
            assert "build" not in service and service["pull_policy"] == "never"
            assert inner.getmember("image.tar.gz").size > 0
        else:
            assert inner.getmember("sspks-native/sspks-run").mode & 0o111
            assert inner.extractfile("sspks-native/app").read() == elf_fixture()
            assert inner.extractfile("sspks-native/mode").read() == b"default"
    print("PASS", pipeline["template"], "offline SPK")


if __name__ == "__main__":
    for enabled in (False, True):
        with TemporaryDirectory() as folder:
            check_recipe(Path(folder).resolve(), enabled)
