"""Compose preparation runs in the isolated client. The host only verifies archives."""

import hashlib
import io
import json
import os
import re
import subprocess
import sys
import tarfile
import tempfile
from pathlib import Path

BUNDLE = "sspks-bundle"
MANIFEST = "manifest.json"
TAG = re.compile(r"sspks-[0-9a-f]{16}-[0-9a-f]{12}:[0-9a-f]{40}")
BLOB = re.compile(r"blobs/sha256/[0-9a-f]{64}|[0-9a-f]{64}\.json|[0-9a-f]{64}/layer\.tar")


def image_tag(scope, service, commit):
    key = hashlib.sha256(service.encode()).hexdigest()[:12]
    tag = f"sspks-{scope}-{key}:{commit}"
    if not TAG.fullmatch(tag):
        raise ValueError("Invalid project or source identity for Compose")
    return tag


def archive_content(source):
    """Read only named blobs and a bounded Docker archive manifest, without extraction."""
    blobs = set()
    manifest = None
    for count, entry in enumerate(source):
        if count >= 4096 or not (entry.isdir() or entry.isfile()):
            raise ValueError("Invalid Docker image archive entry")
        if entry.isdir():
            continue
        if entry.name == MANIFEST and manifest is None and entry.size <= 1024 * 1024:
            manifest = json.load(source.extractfile(entry))
        elif BLOB.fullmatch(entry.name) and entry.name not in blobs:
            blobs.add(entry.name)
        else:
            raise ValueError("Unexpected Docker image archive file")
    if not isinstance(manifest, list) or not 1 <= len(manifest) <= 16:
        raise ValueError("Missing or oversized Docker manifest")
    for item in manifest:
        if (not isinstance(item, dict) or not isinstance(item.get("Layers"), list)
                or any(name not in blobs for name in [item.get("Config"), *item["Layers"]])):
            raise ValueError("Missing Docker image config or layers")
    return manifest


def verify_bundle(compose, archive, scope, commit):
    if compose.stat().st_size > 262144 or not archive.is_file() or archive.is_symlink():
        raise ValueError("Invalid Compose bundle")
    services = json.loads(compose.read_bytes())["services"]
    tags = []
    for name, service in services.items():
        if "build" in service or not service.get("image"):
            raise ValueError("Unresolved Compose build")
        tag = image_tag(scope, name, commit)
        if service["image"] == tag:
            tags.append(tag)
    with tarfile.open(archive, "r:gz") as source:
        manifest = archive_content(source)
    expected = [[tag] for tag in tags]
    for item in manifest:
        if item.get("RepoTags") not in expected:
            raise ValueError("Unexpected or duplicate preload image tag")
        expected.remove(item["RepoTags"])
    if expected or not tags:
        raise ValueError("Preload image tags do not match this project, commit and Compose services")


def merge_images(images, destination):
    """Produce one docker-save compatible archive for DSM, de-duplicating shared layers."""
    seen = set()
    manifest = []
    with tarfile.open(destination, "w:gz", compresslevel=2) as output:
        for tag, path in images:
            with tarfile.open(path, "r:") as source:
                member = source.getmember(MANIFEST)
                if member.size > 1024 * 1024 or not member.isfile():
                    raise ValueError("Invalid BuildKit manifest")
                entries = json.load(source.extractfile(member))
                if len(entries) != 1:
                    raise ValueError("Expected one linux/amd64 image per service")
                item = entries[0]
                item["RepoTags"] = [tag]
                for name in [item["Config"], *item["Layers"]]:
                    if name in seen:
                        continue
                    blob = source.getmember(name)
                    if not BLOB.fullmatch(name) or not blob.isfile():
                        raise ValueError("Invalid BuildKit image blob")
                    output.addfile(blob, source.extractfile(blob))
                    seen.add(name)
                manifest.append(item)
            path.unlink()
        data = json.dumps(manifest).encode()
        entry = tarfile.TarInfo(MANIFEST)
        entry.size = len(data)
        output.addfile(entry, io.BytesIO(data))


def local_path(text):
    path = Path(text)
    if (path.is_absolute() or ".." in path.parts or not path.resolve(strict=True).is_relative_to(Path.cwd())
            or not re.fullmatch(r"[A-Za-z0-9_./-]+", text)):
        raise ValueError("Compose build paths must stay inside the approved working directory")
    return path


def build_bundle(file, digest, publish=None):
    """Inside the client only. No Docker socket or container startup is required."""
    manifest = local_path(file)
    if (manifest.is_symlink() or not manifest.is_file() or manifest.stat().st_size > 65536
            or hashlib.sha256(manifest.read_bytes()).hexdigest() != digest):
        raise ValueError("Container file changed. Review the new manifest before packaging.")
    if file in ("Containerfile", "Dockerfile"):
        service = {"build": {"context": ".", "dockerfile": file}}
        if publish:
            if not re.fullmatch(r"[1-9][0-9]{0,4}:[1-9][0-9]{0,4}", publish) or max(map(int, publish.split(":"))) > 65535:
                raise ValueError("Expected a host:container port mapping")
            service["ports"] = [publish]
        spec = {"services": {"app": service}}
    else:
        spec = compose_config(file)
    package_services(spec)


def compose_config(file):
    config = subprocess.run(["docker", "compose", "--env-file", "/dev/null", "-p", "spk", "-f", file, "config",
                             "--no-interpolate", "--no-env-resolution", "--no-path-resolution", "--format", "json"],
                            capture_output=True, timeout=30)
    if config.returncode or len(config.stdout) > 262144:
        raise ValueError("Compose configuration validation failed. Check CLI version, service references and paths.")
    spec = json.loads(config.stdout)
    spec.pop("name", None)
    for group in ("networks", "volumes"):
        for name, resource in spec.get(group, {}).items():
            if resource and resource.get("name") == f"spk_{name}":
                resource.pop("name")
    return spec


def package_services(spec):
    bundle = Path(BUNDLE)
    if bundle.is_symlink() or bundle.exists():
        raise ValueError("Reserved Compose output path already exists")
    services = spec["services"]
    if not 1 <= len(services) <= 16:
        raise ValueError("Expected 1 to 16 Compose services")
    images = []
    with tempfile.TemporaryDirectory(dir="/output") as directory:
        for name, service in services.items():
            if any(field in service for field in ("privileged", "network_mode", "devices", "volumes_from", "cap_add", "env_file", "secrets", "configs")):
                raise ValueError("Unsupported Compose host access or external resources")
            if any(not isinstance(mount,dict) or mount.get("type") != "volume" for mount in service.get("volumes",[])):
                raise ValueError("Automatic packaging accepts named volumes only")
            if any(re.search(r"PASSWORD|PASSWD|TOKEN|SECRET|API_KEY|PRIVATE_KEY", key, re.I)
                   for key in service.get("environment") or {}):
                raise ValueError("Remove secrets from the distributed Compose manifest")
            if "build" not in service:
                if not service.get("image"):
                    raise ValueError("Compose service needs an image or build")
                continue
            build = service.pop("build")
            if isinstance(build, str):
                build = {"context": build}
            if set(build) - {"context", "target", "dockerfile"}:
                raise ValueError("Unsupported Compose build options")
            context = local_path(build.get("context", "."))
            dockerfile = local_path(str(context / build.get("dockerfile", "Dockerfile")))
            if not context.is_dir() or not dockerfile.is_file():
                raise ValueError("Invalid build context or Dockerfile")
            tag = image_tag(os.environ["SPK_PROJECT_SCOPE"], name, os.environ["SPK_SOURCE_COMMIT"])
            path = Path(directory) / f"{len(images)}.tar"
            args = ["--platform", "linux/amd64", "--file", str(dockerfile), "--tag", tag,
                    "--output", f"type=docker,dest={path}"]
            if build.get("target"):
                args.extend(["--target", build["target"]])
            # The Bash function provides the same opt-in layer cache as native exports.
            subprocess.run(["/bin/bash", "-ec", 'docker buildx build "$@"', "build", *args, "./" + str(context)], check=True)
            service.update(image=tag, pull_policy="never")
            images.append((tag, path))
        bundle.mkdir()
        if images:
            merge_images(images, bundle / "image.tar.gz")
        (bundle / "compose.yaml").write_text(json.dumps(spec) + "\n")
        print(f"Compose ready: {len(services)} services, {len(images)} locally built images.")


if __name__ == "__main__":
    try:
        build_bundle(*sys.argv[1:])
    except ValueError as error:
        raise SystemExit(str(error)) from None
