"""Compose preparation runs in the isolated client. The host only verifies archives."""

import argparse
import runpy
import shutil
import hashlib
import io
import json
import os
import re
import subprocess
import tarfile
import tempfile
from pathlib import Path

TARGET_PLATFORM = os.environ.get("SPK_WORKER_TARGET_PLATFORM", "linux/amd64")
if TARGET_PLATFORM not in ("linux/amd64", "linux/arm64"):
    raise ValueError("Unsupported Compose export platform")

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


def verify_image_platform(source, item):
    config = source.getmember(item["Config"])
    if not config.isfile() or config.size > 4 * 1024 * 1024:
        raise ValueError("Invalid Docker image configuration")
    data = json.load(source.extractfile(config))
    if (not isinstance(data, dict) or data.get("os") != "linux"
            or data.get("architecture") != TARGET_PLATFORM.split("/")[1]):
        raise ValueError(f"Expected a {TARGET_PLATFORM} service image")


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
        verify_image_platform(source, item)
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
                    raise ValueError("Expected one image per service")
                item = entries[0]
                verify_image_platform(source, item)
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
    if (path.is_absolute() or ".." in path.parts or not re.fullmatch(r"[A-Za-z0-9_./-]+", text)
            or not path.resolve().is_relative_to(Path.cwd()) or not path.exists()):
        raise ValueError("Compose build paths must stay inside the approved working directory")
    return path


def build_bundle(file, digest, publish=None, *, map_data=False, preload=False, compatible=None,
                 parameters=(), include_data=(), persist_data=()):
    """Inside the client only. No Docker socket or container startup is required."""
    manifest = local_path(file)
    if (manifest.is_symlink() or not manifest.is_file() or manifest.stat().st_size > 65536):
        raise ValueError("Container file changed. Review the new manifest before packaging.")
    runpy.run_path(str(Path(__file__).with_name("sspks_recipe.py")))["verify"](manifest, digest, compatible)
    if file in ("Containerfile", "Dockerfile"):
        service = {"build": {"context": ".", "dockerfile": file}}
        if publish:
            if not re.fullmatch(r"[1-9][0-9]{0,4}:[1-9][0-9]{0,4}", publish) or max(map(int, publish.split(":"))) > 65535:
                raise ValueError("Expected a host:container port mapping")
            service["ports"] = [publish]
        spec = {"services": {"app": service}}
    else:
        spec = compose_config(file, parameters)
    # The approved legacy name is used only by the packaging step, never read from the build tree.
    package_services(spec, map_data=map_data, preload=preload, include_data=include_data,
                     persist_data=[item.split("=", 1)[0] for item in persist_data])


SENSITIVE = re.compile(r"PASS|TOKEN|SECRET|KEY|CREDENTIAL|AUTH|PROXY|BUILDKIT|SSH|COOKIE", re.I)
VARIABLE = re.compile(r"\$([a-zA-Z_][a-zA-Z0-9_]{0,63})|\$\{([a-zA-Z_][a-zA-Z0-9_]{0,63})(?:(:?[-+?])([^{}$\r\n]*))?\}")
PINNED_IMAGE = re.compile(r"[a-z0-9][a-zA-Z0-9_./:-]{0,220}@sha256:[a-f0-9]{64}")


def compose_defaults(text, parameters=()):
    pairs = {}
    for assignment in parameters:
        key, _, value = assignment.partition("=")
        if (key in pairs or len(pairs) >= 32 or SENSITIVE.search(key)
                or not re.fullmatch(r"[a-zA-Z_][a-zA-Z0-9_]{0,63}", key)
                or not re.fullmatch(r"[a-zA-Z0-9_./:+-]{0,128}", value)):
            raise ValueError("Expected unique public Compose parameters")
        pairs[key] = value

    def expand(match):
        key = match[1] or match[2]
        op, word = match[3] or "", match[4] or ""
        present = key in pairs and (not op.startswith(":") or bool(pairs[key]))
        if SENSITIVE.search(key):
            raise ValueError("Sensitive Compose parameter")
        if op.endswith("+"):
            result = word if present else ""
        elif present:
            result = pairs[key]
        elif op.endswith("-"):
            result = word
        else:
            # Carry unresolved nested expressions until we know whether their branch is selected.
            return "\x00"
        if "\x00" in result:
            return "\x00"
        if not re.fullmatch(r"[a-zA-Z0-9_./:+-]{0,256}", result):
            raise ValueError("Invalid public Compose value")
        return result

    for _ in range(8):
        if "$" not in text:
            break
        text = VARIABLE.sub(expand, text)
        if len(text) > 65536:
            raise ValueError("Expanded Compose input exceeds 64 KiB")
    if "\x00" in text:
        raise ValueError("Missing required public Compose parameter")
    if "$" in text:
        raise ValueError("Invalid or deeply nested Compose expression")
    return text


def compose_config(file, parameters=()):
    source = compose_defaults(Path(file).read_text(encoding="utf-8"), parameters)
    config = subprocess.run(["docker", "compose", "--env-file", "/dev/null", "-p", "spk", "-f", "-", "config",
                             "--no-interpolate", "--no-env-resolution", "--no-path-resolution", "--format", "json"],
                            input=source.encode(), capture_output=True, timeout=30)
    if config.returncode or len(config.stdout) > 262144:
        raise ValueError("Compose configuration validation failed. Check CLI version, service references and paths.")
    spec = json.loads(config.stdout)
    spec.pop("name", None)
    for group in ("networks", "volumes"):
        for name, resource in spec.get(group, {}).items():
            if resource and resource.get("name") == f"spk_{name}":
                resource.pop("name")
    return spec


def build_arguments(values):
    if isinstance(values, list):
        pairs = [value.partition("=")[::2] for value in values if isinstance(value, str)]
        if len(pairs) != len(values) or len(dict(pairs)) != len(pairs):
            raise ValueError("Expected unique, explicit Compose build arguments")
        values = dict(pairs)
    if not isinstance(values, dict) or len(values) > 32:
        raise ValueError("Expected up to 32 Compose build arguments")
    args = []
    for key, value in values.items():
        if isinstance(value, bool):
            value = str(value).lower()
        if (not re.fullmatch(r"[A-Za-z_][A-Za-z0-9_]{0,63}", key) or SENSITIVE.search(key)
                or not isinstance(value, (str, int)) or not re.fullmatch(r"[a-zA-Z0-9_./+:-]{1,256}", str(value))):
            raise ValueError("Use explicit, simple public build arguments. Secrets and inherited values are not supported.")
        args.extend(["--build-arg", f"{key}={value}"])
    return args


def map_volume(spec, mount, mapped):
    """Convert only empty project-relative data directories, never arbitrary host paths."""
    source = mount.get("source", "")
    if (mount.get("type") != "bind" or len(source) > 180
            or not re.fullmatch(r"\./[A-Za-z0-9_][A-Za-z0-9_.-]*(?:/[A-Za-z0-9_][A-Za-z0-9_.-]*)*", source)
            or set(mount) - {"source", "target", "type", "read_only", "bind"}
            or mount.get("bind") not in (None, {}, {"create_host_path": True})):
        raise ValueError("Only simple relative data directory mounts can become named volumes")
    path = Path(source)
    if path.resolve() != Path.cwd() / path or path.is_symlink() or (
            path.exists() and (not path.is_dir() or any(path.iterdir()))):
        raise ValueError("Cannot replace a linked or populated bind mount with an empty named volume")
    key = "sspks_data_" + hashlib.sha256(source.encode()).hexdigest()[:16]
    volumes = spec.setdefault("volumes", {})
    if key in volumes and mapped.get(key) != source:
        raise ValueError("Generated volume name conflicts with a declared volume")
    mapped[key] = source
    volumes[key] = {}
    mount.pop("bind", None)
    mount.update(type="volume", source=key)


GIT = re.compile(r"https://[a-zA-Z0-9][a-zA-Z0-9.-]*[.][a-zA-Z]{2,}/(?:[a-zA-Z0-9_][a-zA-Z0-9_.-]*/)+[a-zA-Z0-9_][a-zA-Z0-9_.-]*\.git#[0-9a-f]{40}(?::[a-zA-Z0-9_][a-zA-Z0-9_.-]*(?:/[a-zA-Z0-9_][a-zA-Z0-9_.-]*)*)?")


def contexts(value):
    if isinstance(value, list):
        entries = [entry.partition("=")[::2] for entry in value]
        if len(dict(entries)) != len(entries):
            raise ValueError("Duplicate additional context")
        value = dict(entries)
    if not isinstance(value, dict) or len(value) > 8:
        raise ValueError("Expected up to eight additional contexts")
    args = []
    for key, location in value.items():
        if not re.fullmatch(r"[a-zA-Z0-9_][a-zA-Z0-9_.-]{0,63}", key) or not isinstance(location, str):
            raise ValueError("Invalid additional context")
        if not GIT.fullmatch(location) and not (location.startswith("docker-image://")
                and PINNED_IMAGE.fullmatch(location[15:])):
            folder = local_path(location)
            if not folder.is_dir():
                raise ValueError("Expected a local directory or a pinned image or Git repository")
            location = "./" + str(folder)
        args.extend(["--build-context", key + "=" + location])
    return args


def approved_mount(mount, copies, persistent=False):
    name = mount["source"]
    if (mount.get("type") != "bind" or mount.get("read_only", False) is not (not persistent)
            or set(mount) - {"source", "target", "type", "read_only", "bind"}
            or mount.get("bind") not in (None, {}, {"create_host_path": True})
            or not re.fullmatch(r"\./[a-zA-Z0-9_][a-zA-Z0-9_.-]*(?:/[a-zA-Z0-9_][a-zA-Z0-9_.-]*)*", name)):
        raise ValueError("Compose mount must match the selected read-only or persistent data mode")
    source = Path(name) if persistent else local_path(name)
    if persistent and (source.parts[0] == "sspks-data" or source.exists() and not source.is_dir()):
        raise ValueError("Persistent inputs must be writable project directories")
    if source.is_symlink() or source.resolve() != Path.cwd() / source:
        raise ValueError("Linked Compose input")
    target = hashlib.sha256(name.encode()).hexdigest()[:16]
    copies[name] = target
    mount.pop("bind", None)
    mount.update(source="./persist/" + name[2:] if persistent else "./inputs/" + target)


def check_files(root):
    count = total = 0
    for item in (root, *root.parents):
        if item.is_symlink():
            raise ValueError("Invalid Compose input path")
    for path in (root.rglob("*") if root.is_dir() else [root]):
        count += 1
        if (path.name.startswith(".") or path.is_symlink() or path.stat().st_mode & 0o6000
                or not (path.is_dir() or path.is_file())):
            raise ValueError("Compose inputs must be regular, non-hidden project files")
        total += path.stat().st_size
        if count > 1024 or total > 16 * 1024 * 1024:
            raise ValueError("Compose input exceeds 1024 entries or 16 MiB")


def prepare_services(spec, map_data, preload, *, include_data=(), persist_data=(), copies=None):
    if set(persist_data).intersection(include_data) or len(include_data) + len(persist_data) > 16:
        raise ValueError("Expected at most 16 explicitly selected inputs")
    if copies is None:
        copies = {}
    services = spec["services"]
    if not 1 <= len(services) <= 16:
        raise ValueError("Expected 1 to 16 Compose services")
    if set(spec) - {"services", "networks", "volumes", "version"} or any(spec.get("volumes", {}).values()):
        raise ValueError("External Compose resources and volume drivers require an explicit runtime manifest")
    builds = []
    mapped = {}
    for name, service in services.items():
        if any(field in service for field in ("privileged", "network_mode", "devices", "volumes_from", "cap_add", "env_file", "secrets", "configs")):
            raise ValueError("Unsupported Compose host access or external resources")
        if service.get("platform", TARGET_PLATFORM) != TARGET_PLATFORM:
            raise ValueError(f"This build requires {TARGET_PLATFORM} services")
        for mount in service.get("volumes", []):
            if not isinstance(mount, dict):
                raise ValueError("Expected a normalized Compose volume")
            if mount.get("source") in include_data:
                approved_mount(mount, copies)
            elif mount.get("source") in persist_data:
                approved_mount(mount, copies, persistent=True)
            elif mount.get("type") != "volume":
                if not map_data:
                    raise ValueError("Confirm conversion of empty data paths to named volumes first")
                map_volume(spec, mount, mapped)
        env = service.get("environment") or {}
        if any(SENSITIVE.search(key.split("=", 1)[0]) or (
                env[key] is None if isinstance(env, dict) else "=" not in key) for key in env):
            raise ValueError("Remove inherited or sensitive environment variables from the distributed manifest")
        if "build" not in service:
            image = service.get("image")
            if not image:
                raise ValueError("Compose service needs an image or build")
            if not preload:
                continue
            if not PINNED_IMAGE.fullmatch(image):
                raise ValueError("Pin every external image by SHA-256 before embedding external services")
            builds.append((name, [], "-", f"FROM {image}\n".encode()))
            continue
        build = service.pop("build")
        if isinstance(build, str):
            build = {"context": build}
        if set(build) - {"context", "target", "dockerfile", "args", "additional_contexts"}:
            raise ValueError("Unsupported Compose build options")
        context = build.get("context", ".")
        dockerfile = build.get("dockerfile", "Dockerfile")
        if GIT.fullmatch(context):
            if not re.fullmatch(r"[A-Za-z0-9_][A-Za-z0-9_.-]*(?:/[A-Za-z0-9_][A-Za-z0-9_.-]*)*", dockerfile):
                raise ValueError("Invalid remote Dockerfile path")
        else:
            directory = local_path(context)
            dockerfile = local_path(str(directory / dockerfile))
            if not directory.is_dir() or not dockerfile.is_file():
                raise ValueError("Invalid build context or Dockerfile")
            context = "./" + str(directory)
        args = ["--file", str(dockerfile), *build_arguments(build.get("args", {})),
                *contexts(build.get("additional_contexts", {}))]
        if build.get("target"):
            if not re.fullmatch(r"[A-Za-z0-9_][A-Za-z0-9_.-]{0,63}", build["target"]):
                raise ValueError("Invalid Compose target")
            args.extend(["--target", build["target"]])
        builds.append((name, args, context, None))
    if set(include_data).union(persist_data) != set(copies):
        raise ValueError("Selected Compose input is missing")
    for source in copies:
        if source not in persist_data or Path(source).exists():
            check_files(Path(source))
    return builds


def package_services(spec, *, map_data=False, preload=False, include_data=(), persist_data=()):
    bundle = Path(BUNDLE)
    if bundle.is_symlink() or bundle.exists():
        raise ValueError("Reserved Compose output path already exists")
    copies = {}
    builds = prepare_services(spec, map_data, preload, include_data=include_data, persist_data=persist_data, copies=copies)
    services = spec["services"]
    images = []
    with tempfile.TemporaryDirectory(dir="/output") as directory:
        for name, options, context, source in builds:
            tag = image_tag(os.environ["SPK_PROJECT_SCOPE"], name, os.environ["SPK_SOURCE_COMMIT"])
            path = Path(directory) / f"{len(images)}.tar"
            args = ["--platform", TARGET_PLATFORM, *options, "--tag", tag, "--output", f"type=docker,dest={path}"]
            # Use the same exported Bash cache wrapper as native builds.
            print(f"Preparing Compose service {name} ({len(images) + 1}/{len(builds)})", flush=True)
            status = subprocess.run(["/bin/bash", "-ec", 'docker buildx build "$@"', "build", *args, context],
                                    input=source)
            if status.returncode:
                raise ValueError(f"Compose service {name} failed to build (exit {status.returncode})")
            services[name].update(image=tag, pull_policy="never")
            images.append((tag, path))
        bundle.mkdir()
        if copies:
            (bundle / "inputs").mkdir()
            for name, key in copies.items():
                target = bundle / "inputs" / key
                if name in persist_data and not Path(name).exists():
                    target.mkdir()
                elif Path(name).is_dir():
                    shutil.copytree(name, target)
                else:
                    shutil.copyfile(name, target)
        if images:
            merge_images(images, bundle / "image.tar.gz")
        (bundle / "compose.yaml").write_text(json.dumps(spec) + "\n")
        print(f"Compose ready: {len(services)} services, {len(images)} bundled images.")


if __name__ == "__main__":
    parser = argparse.ArgumentParser()
    parser.add_argument("file")
    parser.add_argument("digest")
    parser.add_argument("publish", nargs="?")
    parser.add_argument("--map-data", action="store_true")
    parser.add_argument("--preload", action="store_true")
    parser.add_argument("--compatible")
    parser.add_argument("--set", dest="parameters", action="append", default=[])
    parser.add_argument("--include-data", action="append", default=[])
    parser.add_argument("--persist-data", action="append", default=[])
    try:
        build_bundle(**vars(parser.parse_args()))
    except ValueError as error:
        raise SystemExit(str(error)) from None
