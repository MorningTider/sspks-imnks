"""Build synthetic Linux samples with the local Worker and run the packaged payloads offline."""

import argparse
from dataclasses import dataclass
import hashlib
import json
import os
from pathlib import Path
import shutil
import subprocess
import sys
import tarfile
import tempfile
import traceback

HERE = Path(__file__).resolve().parent
ROOT = HERE.parents[1]
WORKER = ROOT / "worker"
sys.path.insert(0, str(WORKER))

from sspks.packaging.sspks_package import SpkValidationError, prepare_package_metadata, validate_spk
from sspks.runtime.sspks_core import read_image_evidence

TARGET = "linux/amd64"
WHEEL = "flit_core-3.12.0-py3-none-any.whl"
WHEEL_SHA256 = "e7a0304069ea895172e3c7bb703292e992c5d1555dd1233ab7b5621b5b69e62c"


@dataclass(frozen=True)
class Sample:
    image: str
    tools: str
    template: str
    artifact: str
    member: str
    run: tuple[str, ...]
    command: str = ""


SAMPLES = {
    "c": Sample(
        "gcc@sha256:8a3332cd18b3eb6f4e36f092e99b9e6f2f4b9cae7571a6538c7c6c4958d8c10b",
        "gcc=14.4.0", "custom", "smoke", "smoke", ("/probe/smoke",),
        "gcc -std=c17 -Wall -Werror smoke.c -o smoke"),
    "go": Sample(
        "golang@sha256:d82c8c8dab5c865232fec0667bc1d1e7796800739ec1cac0c9ba88dd744adeb0",
        "go=1.26.12", "custom", "bin/report", "report", ("/probe/report",),
        "GOPROXY=off GOCACHE=/output/cache CGO_ENABLED=0 go build -trimpath -o bin/report ."),
    "rust": Sample(
        "rust@sha256:2c873f08f668851095c2df73442a1a3097ba696d5a3ad46b05b52b69cf6b2e19",
        "rust=1.101.0;cargo=1.101.0", "custom", "target/release/stack-smoke", "stack-smoke",
        ("/probe/stack-smoke",), "CARGO_HOME=/tmp/cargo cargo build --release --offline"),
    "node": Sample(
        "node@sha256:c88745c2d38bc82ba20d2bdfdb18423b1d2b8968dbcfc6dbae140044ed14b31e",
        "node=22.24.0;npm=10.9.9", "npm", "dist", "dist/smoke.js", ("node", "/probe/smoke.js")),
    "python": Sample(
        "python@sha256:4d84f2ac464feeb211ba2fdc3e8766446938404b01ab71b16171404119d20b85",
        "python=3.14.11", "python", "wheels", "wheels/stack_smoke-1.0.0-py3-none-any.whl",
        ("python3", "-m", "stack_smoke")),
    "java": Sample(
        "maven@sha256:f730a52ec8fe6a7d1de467e7e06f5dc002691ef6c631ef6b7fb166f56b6e1ba2",
        "maven=3.10.3;jdk=21.0.13.1", "maven", "target/smoke.jar", "smoke.jar",
        ("java", "-cp", "/probe/smoke.jar", "Smoke")),
}


def stage_dependencies(name, workspace, args, log):
    """Stage only a verified wheel or the exact subset of the local Maven cache used by this POM."""
    cache = workspace / "dependencies"
    cache.mkdir()
    if name == "python":
        wheel = args.flit_wheel.read_bytes()
        if hashlib.sha256(wheel).hexdigest() != WHEEL_SHA256:
            raise ValueError("flit_core wheel SHA-256 mismatch")
        (cache / WHEEL).write_bytes(wheel)
        (cache / ".sspks-auto-v1").write_text("python\n")
        (cache / ".sspks-python.sha256").write_text(f"{WHEEL_SHA256}  {WHEEL}\n")
    if name == "java":
        settings = workspace / "settings.xml"
        settings.write_text(
            "<settings><mirrors><mirror><id>local-artifacts</id><mirrorOf>*</mirrorOf>"
            f"<url>{args.maven_repo.resolve(strict=True).as_uri()}</url></mirror></mirrors></settings>")
        local = workspace / "local"
        subprocess.run([
            "mvn", "-B", "-o", "-ntp", "-Daether.offline.protocols=file", "-s", settings, "-gs", settings,
            f"-Dmaven.repo.local={local}", "-f", "java/pom.xml", "package",
        ], cwd=workspace, stdout=log, stderr=subprocess.STDOUT, check=True, timeout=120)
        for path in local.rglob("*"):
            if path.suffix in (".jar", ".pom") and path.is_file():
                target = cache / path.relative_to(local)
                target.parent.mkdir(exist_ok=True, parents=True)
                shutil.copyfile(path, target)
    return str(cache)


def check_payload(spk, sample, workspace):
    """Read only the named regular member and execute it in a new, offline container."""
    probe = workspace / "probe"
    probe.mkdir()
    path = probe / Path(sample.member).name
    with tarfile.open(spk) as outer, tarfile.open(fileobj=outer.extractfile("package.tgz"), mode="r:gz") as payload:
        files = [item for item in payload if item.isfile()]
        if len(files) != 1 or files[0].name != sample.member or not files[0].size:
            raise ValueError("Unexpected packaged files")
        path.write_bytes(payload.extractfile(files[0]).read())
        path.chmod(files[0].mode & 0o755)
    env = ["--env", f"PYTHONPATH=/probe/{path.name}"] if path.suffix == ".whl" else []
    return subprocess.check_output([
        "docker", "run", "--rm", "--pull", "never", "--platform", TARGET, "--network", "none",
        "--read-only", "--cap-drop", "ALL", "--security-opt", "no-new-privileges",
        "--user", f"{os.getuid()}:{os.getgid()}", "--tmpfs", "/tmp:rw,nosuid,nodev,size=64m",
        "--pids-limit", "128", "--memory", "512m", "--cpus", "1",
        "--mount", f"type=bind,src={probe},dst=/probe,readonly", *env,
        "--entrypoint", sample.run[0], sample.image, *sample.run[1:],
    ], text=True, timeout=60).strip()


def build(name, workspace, output, args, log):
    sample = SAMPLES[name]
    # Snapshot only the sample sources. Never touch the working repository's index or create a commit.
    shutil.copytree(HERE / name, workspace / name, ignore=shutil.ignore_patterns("target", "node_modules", "dist"))
    for command in (["init", "-q", "--template=", "--object-format=sha1"], ["add", "-f", "--", name]):
        subprocess.run(["git", *command], cwd=workspace, check=True)
    tree = subprocess.check_output(["git", "write-tree"], cwd=workspace, text=True).strip()
    pipeline = {
        "template": sample.template,
        "packageInfo": f'package="smoke-{name}"\nversion="1.0.0-1"\narch="x86_64"\n',
        "serviceScript": "#!/bin/sh\n# Packaging sample only. No daemon.\nexit 1\n",
    }
    metadata = prepare_package_metadata(workspace, pipeline, None)
    evidence = workspace / "image"
    env = {k: v for k, v in os.environ.items() if not k.startswith("SPK_")}
    env.update(SPK_WORKER_VERIFIED_TREE=tree, SPK_WORKER_VERIFIED_MTIME="2026-01-01T00:00:00Z",
               SPK_WORKER_TARGET_PLATFORM=TARGET, SPK_WORKER_IMAGE_EVIDENCE=str(evidence),
               SPK_WORKER_TOOLCHAIN=f"{TARGET};{sample.tools}", SPK_HOST_PYTHON=sys.executable)
    if sample.command:
        script = workspace / "compile.sh"
        script.write_text(sample.command + "\n")
        env["SPK_WORKER_STAGE_COMMAND"] = str(script)
    if name in ("java", "python"):
        env["SPK_WORKER_STAGE_DEPENDENCIES"] = stage_dependencies(name, workspace, args, log)
    spk = output / f"smoke-{name}.spk"
    subprocess.run([
        WORKER / "build-spk.sh", workspace, "0" * 40, sample.image, spk, "",
        sample.template, name, sample.artifact, metadata,
    ], env=env, stdout=log, stderr=subprocess.STDOUT, check=True)
    actual = read_image_evidence(evidence)
    if actual.get("actualImagePlatform") != TARGET:
        raise ValueError("Missing image evidence")
    validate_spk(spk, metadata, native=True)
    wrong = prepare_package_metadata(workspace / "wrong", pipeline, "1.0.0-2")
    try:
        validate_spk(spk, wrong, native=True)
    except SpkValidationError as error:
        if "INFO" not in str(error):
            raise
    else:
        raise ValueError("Validation accepted mismatched INFO")
    result = check_payload(spk, sample, workspace)
    if result != f"stack-smoke-{name}":
        raise ValueError(f"Unexpected result: {result!r}")
    return dict(status="PASS", tree=tree, template=sample.template, image=sample.image, tools=sample.tools,
                spk=spk.name, sha256=hashlib.sha256(spk.read_bytes()).hexdigest(), member=sample.member,
                stdout=result, rejectedWrongVersion=True, **actual)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--stack", action="append", choices=SAMPLES, help="repeat to select more than one")
    parser.add_argument("--maven-repo", type=Path, default=Path.home() / ".m2/repository")
    parser.add_argument("--flit-wheel", type=Path, help=WHEEL)
    args = parser.parse_args()
    names = args.stack or list(SAMPLES)
    if "python" in names and not args.flit_wheel:
        parser.error("The Python sample requires --flit-wheel")
    os.environ["SPK_WORKER_TARGET_PLATFORM"] = TARGET
    (ROOT / "outputs").mkdir(exist_ok=True)
    output = Path(tempfile.mkdtemp(prefix="stack-smoke-", dir=ROOT / "outputs"))
    print(output, flush=True)
    results = {}
    for name in dict.fromkeys(names):
        with tempfile.TemporaryDirectory() as temp, (output / f"{name}.log").open("w") as log:
            try:
                results[name] = build(name, Path(temp).resolve(), output, args, log)
            except Exception:
                traceback.print_exc(file=log)
                results[name] = {"status": "FAIL", "log": f"{name}.log"}
        print(name, results[name]["status"], flush=True)
        (output / "results.json").write_text(json.dumps(results, indent=2) + "\n")
    return int(any(item["status"] != "PASS" for item in results.values()))


if __name__ == "__main__":
    sys.exit(main())
