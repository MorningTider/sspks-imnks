"""Offline acceptance using only the two operator-pinned linux/amd64 images."""

import hashlib
import json
import os
import secrets
import subprocess
import sys
import tarfile
import tempfile
import time
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
from sspks.packaging.sspks_package import assemble_spk, prepare_package_metadata
from sspks.build.sspks_steps import run_pipeline_steps
from sspks.build.sspks_dependencies import stage_dependency_directory


def check_load(archive, spec):
    tags = [spec["services"][service]["image"] for service in ("web", "api")]
    for tag in tags:
        assert subprocess.run(["docker", "image", "inspect", tag], capture_output=True).returncode != 0
    try:
        subprocess.run(["docker", "load", "--input", str(archive)], check=True)
        for tag in tags:
            assert subprocess.check_output(["docker", "image", "inspect", "--format", "{{.Architecture}}", tag]).strip() == b"amd64"
    finally:
        for tag in tags:
            if subprocess.run(["docker", "image", "inspect", tag], capture_output=True).returncode == 0:
                subprocess.run(["docker", "image", "rm", tag], check=True)
    print("PASS: Docker loaded and removed both temporary images")


def run(workspace, repeat, mode="mixed"):
    def git(*args):
        return subprocess.check_output(["git", *args], cwd=workspace, text=True).strip()

    git("init", "-q")
    (workspace / "app").write_text("offline smoke")
    (workspace / "Dockerfile").write_text("FROM scratch AS export\nCOPY app /app\nCMD [\"/app\"]\n")
    (workspace / "Containerfile").write_text("FROM scratch\nCOPY app /bin/app\nCMD [\"/bin/app\"]\n")
    manifest = workspace / "docker-compose.yml"
    manifest.write_text("""services:
  web:
    build: .
    ports: ["8080:80"]
    depends_on: [api]
    volumes: [data:/data]
  api:
    build: {context: ., dockerfile: Containerfile}
  db:
    image: postgres:18
volumes:
  data: {}
""")
    if mode == "external":
        manifest.write_text("services: {db: {image: 'postgres:18'}}")
    git("add", "app", "Dockerfile", "Containerfile", manifest.name)
    git("-c", "user.email=test@example.invalid", "-c", "user.name=test", "commit", "-qm", "test")
    commit = git("rev-parse", "HEAD")
    env = dict(PATH=os.environ["PATH"], HOME=os.environ["HOME"], TMPDIR=str(workspace),
               SPK_HOST_PYTHON=sys.executable, SPK_SOURCE_COMMIT=commit, SPK_PROJECT_SCOPE=secrets.token_hex(8),
               SPK_WORKER_CACHE_SCOPE="smoke", SPK_BUILDKIT_IMAGE=os.environ["SPK_BUILDKIT_IMAGE"],
               SPK_BUILDKIT_SNAPSHOTTER="overlayfs", SPK_BUILDKIT_NETWORK="none")
    image = os.environ["SPK_TEST_CLIENT_IMAGE"]
    steps = [
        dict(executor="buildkit-shell", stepKey="images", image=image, inputSteps=[], workDirectory=".",
             command="# sspks-cache=project\npython3 -I /sspks-compose.py docker-compose.yml " + hashlib.sha256(manifest.read_bytes()).hexdigest(), artifactPath="sspks-bundle"),
        dict(executor="compose", stepKey="bundle", image=image, inputSteps=["images"], workDirectory=".",
             command="", artifactPath="input:images/sspks-bundle/compose.yaml"),
    ]
    if mode == "native":
        steps[0].update(command="# sspks-cache=project\ndocker buildx build --platform linux/amd64 --file Dockerfile --target export --output type=local,dest=dist .",
                        artifactPath="dist")
        steps = steps[:1]
    if mode == "containerfile":
        steps[0]["command"] = "# sspks-cache=project\npython3 -I /sspks-compose.py Containerfile " + hashlib.sha256((workspace/"Containerfile").read_bytes()).hexdigest() + " 8888:80"
    if mode == "external":
        steps[0].update(executor="shell",command=steps[0]["command"].splitlines()[-1])
    pipeline = dict(template="compose", artifactPath=steps[-1]["artifactPath"],
                    packageInfo='package="offline-test"\nversion="1.0-1"\ninstall_dep_packages="ContainerManager>=1432"\n',
                    serviceScript="#!/bin/sh\nexit 0\n")
    if mode == "native":
        pipeline.update(template="buildkit-shell",packageInfo='package="native-test"\nversion="1.0-1"\n')
    metadata = prepare_package_metadata(workspace, pipeline, None)
    package = workspace / "offline.spk"
    with (workspace / "lock").open("w") as lock:
        payload, _ = run_pipeline_steps(steps, steps[-1]["stepKey"], workspace, commit, metadata, env, lock.fileno(),
                                        print, time.monotonic() + 180)
        if repeat:
            env["SPK_BUILD_DEPENDENCY_ARCHIVES"] = str(workspace)
            transfer = workspace / "transfer.tar.gz"
            with tarfile.open(transfer, "w:gz") as archive:
                for entry in payload.iterdir():
                    archive.add(entry, arcname=entry.name)
            digest = hashlib.sha256(transfer.read_bytes()).hexdigest()
            transfer.rename(workspace / (digest + ".tar.gz"))
            payload = stage_dependency_directory(workspace, "application", digest, env, time.monotonic()+30)
        assemble_spk(payload, pipeline, metadata, package, print, env, lock.fileno())
    with tarfile.open(package) as spk:
        if mode == "native":
            with tarfile.open(fileobj=spk.extractfile("package.tgz"),mode="r:gz") as tgz:
                assert tgz.extractfile("dist/app").read() == b"offline smoke"
            print("PASS: native Dockerfile export")
            return
        resource = json.load(spk.extractfile("conf/resource"))["docker-project"]
        if mode == "external":
            assert "preload-image" not in resource
            with tarfile.open(fileobj=spk.extractfile("package.tgz"),mode="r:gz") as tgz:
                assert json.load(tgz.extractfile("compose/compose.yaml"))["services"]["db"]["image"] == "postgres:18"
            print("PASS: external image only")
            return
        assert resource["preload-image"] == "image.tar.gz" and not resource["projects"][0]["build_params"]["build"]
        with tarfile.open(fileobj=spk.extractfile("package.tgz"), mode="r:gz") as tgz:
            spec = json.load(tgz.extractfile("compose/compose.yaml"))
            if mode == "containerfile":
                assert spec["services"]["app"]["ports"] == ["8888:80"]
                print("PASS: Containerfile image and explicit port")
                return
            assert spec["services"]["db"]["image"] == "postgres:18"
            assert "build" not in spec["services"]["web"]
            with tarfile.open(fileobj=tgz.extractfile("image.tar.gz"), mode="r:gz") as images:
                assert len(json.load(images.extractfile("manifest.json"))) == 2
    if repeat and os.environ.get("SPK_TEST_IMAGE_LOAD") == "1":
        check_load(payload / "image.tar.gz", spec)
    if repeat:
        log = (workspace / "custom-stage-1.log").read_text()
        assert log.count("Importing project layer cache") == 2 and "CACHED" in log
    print("PASS: SPK, 2 embedded images, 1 external service, cache repeat =", repeat)


with tempfile.TemporaryDirectory(dir=Path.cwd()) as root:
    for mode in ["native","external","containerfile"]:
        with tempfile.TemporaryDirectory(dir=root) as work:
            run(Path(work),False,mode)
    for repeat in [False, True]:
        with tempfile.TemporaryDirectory(dir=root) as work:
            run(Path(work), repeat)
