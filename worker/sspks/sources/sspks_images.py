"""Docker image verification, offline import and preparation."""

from __future__ import annotations

import gzip
import hashlib
import io
import json
import os
import re
import shutil
import stat
import subprocess
import tarfile
import time
import zlib
from pathlib import Path, PurePosixPath

from sspks.sources.sspks_resources import Adapters, _approved, _route_id
from sspks.runtime.sspks_core import (
    worker_target_platform,
    PINNED_IMAGE,
    DependencyArchiveError,
)
from sspks.runtime.sspks_workspace import (
    minimum_workspace_bytes,
)


def _mirror_reference(image):
    """Keep the official namespace, repository and digest. Only the approved HTTPS origin may differ."""
    route = _route_id("imageMirror")
    if route is None or not image or not image.startswith("docker.io/library/") or not PINNED_IMAGE.fullmatch(image):
        return image
    url = _approved(route, "SPK_TOOLCHAIN_MIRRORS")
    host = url.removeprefix("https://")
    reference = host + image[len("docker.io"):]
    if (not url.startswith("https://") or not re.fullmatch("[a-z0-9.-]{1,253}", host)
            or not re.search(r"\.[a-z][a-z0-9-]*$", host) or host.endswith((".local", ".localhost"))
            or not PINNED_IMAGE.fullmatch(reference)):
        raise DependencyArchiveError("Invalid SPK_TOOLCHAIN_MIRRORS endpoint.")
    return reference


def inspect_cached_image(image, *, environment=None, timeout=15):
    """Prefer a verified official cache hit, then try the current approved mirror."""
    mirror = _mirror_reference(image)
    inspected = _inspect_local(image, environment, timeout)
    if mirror == image or (inspected and inspected[2] == worker_target_platform()):
        return inspected
    return _inspect_local(mirror, environment, timeout)


def image_reference(image, environment):
    """Use the same pinned reference for execution that passed local inspection."""
    mirror = _mirror_reference(image)
    if mirror == image:
        return image
    inspected = _inspect_local(image, environment, 10)
    return image if inspected and inspected[2] == worker_target_platform() else mirror


def _inspect_local(image, environment, timeout):
    """Read the cached image configuration, resolving an index to the selected target."""
    base = ["docker", "image", "inspect"]
    fields = ["--format", "{{.Id}} {{.Os}}/{{.Architecture}}", image]
    evidence_format = r"(sha256:[a-f0-9]{64}) (\w*/\w*)"
    checked = subprocess.run(
        base + fields, env=environment, capture_output=True, text=True, timeout=timeout,
    )
    if checked.returncode != 0:
        return None
    inspected = re.fullmatch(evidence_format, checked.stdout.strip())
    if inspected is None or inspected[2] == worker_target_platform():
        return inspected
    selected = subprocess.run(
        base + ["--platform", worker_target_platform()] + fields,
        env=environment, capture_output=True, text=True, timeout=timeout,
    )
    variant = re.fullmatch(evidence_format, selected.stdout.strip()) if selected.returncode == 0 else None
    if variant and variant[2] == worker_target_platform():
        return variant
    return None if inspected[2] == "/" else inspected


def offline_image_root():
    configured = os.environ.get("SPK_BUILD_IMAGE_ARCHIVES")
    if not configured:
        return None
    root = Path(configured)
    return root if root.is_absolute() and root.is_dir() and os.access(root, os.R_OK | os.X_OK) else None


class BoundedTarReader:
    def __init__(self, source):
        self.source = source

    def read(self, count=-1):
        if count < 0 or count > 4 * 1024 * 1024:
            raise tarfile.ReadError("Archive metadata exceeds the read limit")
        return self.source.read(count)

    def tell(self):
        return self.source.tell()

    def seek(self, offset, origin=0):
        return self.source.seek(offset, origin)


def docker_load_archive(snapshot, output, image, deadline):
    """Rebuild a one-image Docker archive, removing all submitted repository tags."""
    with tarfile.open(fileobj=BoundedTarReader(snapshot), mode="r:") as source:
        members = {}
        for count, entry in enumerate(source, start=1):
            name = PurePosixPath(entry.name)
            if count > 1024 or name.is_absolute() or ".." in name.parts:
                raise ValueError("Invalid Docker archive path")
            if entry.isdir():
                continue
            if not entry.isreg() or entry.issparse() or str(name) in members:
                raise ValueError("Invalid Docker archive entry")
            members[str(name)] = entry

        def member(path):
            name = PurePosixPath(path)
            if name.is_absolute() or ".." in name.parts:
                raise ValueError("Invalid Docker archive reference")
            return members[str(name)]

        def metadata(path):
            info = member(path)
            if info.size > 4 * 1024 * 1024:
                raise ValueError("Docker image metadata is too large")
            with source.extractfile(info) as content:
                return content.read()

        manifest = json.loads(metadata("manifest.json"))
        if not isinstance(manifest, list) or len(manifest) != 1 or not isinstance(manifest[0], dict):
            raise ValueError("Expected one image in Docker archive")
        primary = manifest[0]
        config_bytes = metadata(primary["Config"])
        if hashlib.sha256(config_bytes).hexdigest() != image.removeprefix("sha256:"):
            raise ValueError("Docker image configuration digest mismatch")
        config = json.loads(config_bytes)
        if config.get("os") != "linux" or config.get("architecture") != worker_target_platform().split("/")[1]:
            return "WRONG_PLATFORM"
        layers = primary["Layers"]
        digests = config["rootfs"]["diff_ids"]
        if (config["rootfs"]["type"] != "layers" or not isinstance(layers, list)
                or not isinstance(digests, list) or len(layers) != len(digests) or len(layers) > 128):
            raise ValueError("Invalid Docker image layers")
        entries = [member(path) for path in layers]
        free = shutil.disk_usage(output.parent).free - minimum_workspace_bytes()
        archive_size = sum(entry.size for entry in entries)
        remaining = free - archive_size
        if remaining < 0:
            return "ARCHIVE_SPACE"

        for entry, expected in zip(entries, digests):
            checksum = hashlib.sha256()
            with source.extractfile(entry) as raw:
                reader = gzip.GzipFile(fileobj=raw) if raw.peek(2).startswith(b"\x1f\x8b") else raw
                with reader:
                    while block := reader.read(1024 * 1024):
                        if time.monotonic() >= deadline:
                            return "PULL_TIMEOUT"
                        remaining -= len(block)
                        if remaining < 0:
                            return "ARCHIVE_SPACE"
                        checksum.update(block)
            if "sha256:" + checksum.hexdigest() != expected:
                raise ValueError("Docker image layer digest mismatch")

        names = [f"layers/{index}/layer.tar" for index in range(len(entries))]
        with tarfile.open(output, "w") as safe_archive:
            def add(name, content):
                item = tarfile.TarInfo(name)
                item.size = len(content)
                safe_archive.addfile(item, io.BytesIO(content))

            add("config.json", config_bytes)
            for name, entry in zip(names, entries):
                if time.monotonic() >= deadline:
                    return "PULL_TIMEOUT"
                item = tarfile.TarInfo(name)
                item.size = entry.size
                with source.extractfile(entry) as content:
                    safe_archive.addfile(item, content)
            add("manifest.json", json.dumps([{
                "Config": "config.json", "RepoTags": None, "Layers": names,
            }]).encode())
    return None


def import_offline_image(image, workspace):
    root = offline_image_root()
    if root is None or workspace is None:
        return {"failure": "ARCHIVE_MISSING"}
    deadline = time.monotonic() + 240
    path = root / (image.removeprefix("sha256:") + ".tar")
    try:
        descriptor = os.open(path, os.O_RDONLY | os.O_NOFOLLOW | os.O_NONBLOCK)
    except FileNotFoundError:
        return {"failure": "ARCHIVE_MISSING"}
    except OSError:
        return {"failure": "ARCHIVE_INVALID"}
    try:
        prepared = workspace / "image.tar"
        with os.fdopen(descriptor, "rb") as source:
            if not stat.S_ISREG(os.fstat(source.fileno()).st_mode):
                return {"failure": "ARCHIVE_INVALID"}
            failure = docker_load_archive(source, prepared, image, deadline)
        if failure is not None:
            return {"failure": failure}
    except (OSError, TypeError, ValueError, KeyError, EOFError, tarfile.TarError, zlib.error):
        return {"failure": "ARCHIVE_INVALID"}
    try:
        inspected = inspect_cached_image(image)
        if inspected is None:
            timeout = deadline - time.monotonic()
            if timeout <= 0:
                return {"failure": "PULL_TIMEOUT"}
            loaded = subprocess.run(
                ["docker", "image", "load", "--quiet", "--input", str(prepared)],
                stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL, timeout=timeout,
            )
            if loaded.returncode != 0:
                return {"failure": "LOAD_FAILED"}
            inspected = inspect_cached_image(image)
        if inspected is None or inspected[1] != image:
            return {"failure": "VERIFY_FAILED"}
        if inspected[2] != worker_target_platform():
            return {"failure": "WRONG_PLATFORM"}
        return {"actualImageId": image}
    except subprocess.TimeoutExpired:
        return {"failure": "PULL_TIMEOUT"}
    except (OSError, UnicodeError):
        return {"failure": "WORKER_ERROR"}


def _registry_image(image, workspace, *, timeout):
    """Verify a registry image by digest and target platform."""
    if not PINNED_IMAGE.fullmatch(image):
        return {"failure": "VERIFY_FAILED"}
    try:
        inspected = inspect_cached_image(image)
        if not inspected:
            pulled = subprocess.run(
                ["docker", "pull", "--platform", worker_target_platform(), _mirror_reference(image)],
                stdout=subprocess.DEVNULL, stderr=subprocess.PIPE, text=True, timeout=timeout,
            )
            if pulled.returncode != 0:
                response = pulled.stderr.lower()
                if any(word in response for word in ("unauthorized", "authentication required", "denied")):
                    return {"failure": "REGISTRY_AUTH"}
                if any(word in response for word in ("429", "too many requests", "timeout", "timed out",
                                                       "connection reset", "service unavailable", "bad gateway")):
                    return {"failure": "REGISTRY_UNAVAILABLE"}
                return {"failure": "PULL_FAILED"}
            inspected = inspect_cached_image(image)
        if not inspected:
            return {"failure": "VERIFY_FAILED"}
        if inspected[2] != worker_target_platform():
            return {"failure": "WRONG_PLATFORM"}
        return {"actualImageId": inspected[1]}
    except DependencyArchiveError:
        return {"failure": "MIRROR_UNAVAILABLE"}
    except subprocess.TimeoutExpired:
        return {"failure": "PULL_TIMEOUT"}
    except (OSError, UnicodeError):
        return {"failure": "WORKER_ERROR"}


IMAGES = Adapters({
    "oci": _registry_image,
    "offline": lambda image, workspace, **_: import_offline_image(image, workspace),
})


def prepare_image(image, workspace=None, *, timeout=240):
    kind = "offline" if re.fullmatch(r"sha256:[a-f0-9]{64}", image) else "oci"
    return IMAGES.acquire(kind, image, workspace, timeout=timeout)
