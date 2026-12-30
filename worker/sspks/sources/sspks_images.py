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

from sspks.sources.sspks_resources import Adapters, POLICY, _approved, _route_id, allowed_registries
from sspks.runtime.sspks_core import (
    require_active_attempt,
    worker_target_platform,
    PINNED_IMAGE,
    REGISTRY_HOST,
    DependencyArchiveError,
)
from sspks.runtime.sspks_workspace import (
    minimum_workspace_bytes,
)


def _mirror_host(route):
    url = _approved(route, "SPK_TOOLCHAIN_MIRRORS")
    host = url.removeprefix("https://")
    if (not url.startswith("https://") or not re.fullmatch("[a-z0-9.-]{1,253}", host)
            or not re.search(r"\.[a-z][a-z0-9-]*$", host) or host.endswith((".local", ".localhost"))
            or not re.fullmatch(REGISTRY_HOST, host)):
        raise DependencyArchiveError("Invalid SPK_TOOLCHAIN_MIRRORS endpoint.")
    return host


def _fallback_hosts(host, route=None):
    """Use each authorized mirror once, without traversing a fallback's own policy."""
    if POLICY.catalog is not None:
        return POLICY.catalog.by_host.get(host, ()) if route is None else POLICY.catalog.by_route[route]
    pairs = os.getenv("SPK_TOOLCHAIN_MIRROR_FALLBACKS", "").strip()
    if not pairs:
        return ()
    by_route, by_host = {}, {}
    for entry in pairs.split(","):
        first, _, second = entry.strip().partition("=")
        primary, secondary = _mirror_host(first), _mirror_host(second)
        if primary == secondary or primary in by_host:
            raise DependencyArchiveError("Invalid SPK_TOOLCHAIN_MIRROR_FALLBACKS pairing.")
        by_route[first] = by_host[primary] = (secondary,)
    return by_host.get(host, ()) if route is None else by_route.get(route, ())


def _mirror_references(image):
    """Resolve approved mirrors in order. Never change the repository or digest."""
    if not image or not PINNED_IMAGE.fullmatch(image):
        return (image,)
    host, _, path = image.partition("/")
    if host == "docker.io":
        route = _route_id("imageMirror")
        if not path.startswith("library/") or route is None:
            return (image,)
        host = _mirror_host(route)
        backups = _fallback_hosts(host, route)
    else:
        # A manually named registry may only fail over to another approved manual registry.
        allowed = allowed_registries()
        if host not in allowed:
            return (image,)
        backups = tuple(site for site in _fallback_hosts(host) if site in allowed)
    return tuple(site + "/" + path for site in (host, *backups))


def _cached_reference(image, references, environment, deadline):
    for reference in dict.fromkeys((image, *references)):
        inspected = _inspect_local(reference, environment, deadline)
        if inspected:
            return reference, inspected
    return references[0], None


def inspect_cached_image(image, *, environment=None, timeout=15):
    """Prefer the original pin, including images cached before the mirror was configured."""
    return _cached_reference(image, _mirror_references(image), environment, time.monotonic() + timeout)[1]


def image_reference(image, environment):
    """Use the same pinned reference for execution that passed local inspection."""
    references = _mirror_references(image)
    if references == (image,):
        return image
    return _cached_reference(image, references, environment, time.monotonic() + 10)[0]


def _remaining(deadline):
    seconds = deadline - time.monotonic()
    if seconds <= 0:
        raise subprocess.TimeoutExpired("docker", 0)
    return seconds


def _inspect_local(image, environment, deadline):
    """Read the cached image configuration, resolving an index to the selected target."""
    base = ["docker", "image", "inspect"]
    fields = ["--format", "{{.Id}} {{.Os}}/{{.Architecture}}", image]
    evidence_format = r"(sha256:[a-f0-9]{64}) (\w*/\w*)"
    checked = subprocess.run(
        base + fields, env=environment, capture_output=True, text=True, timeout=_remaining(deadline),
    )
    if checked.returncode != 0:
        return None
    inspected = re.fullmatch(evidence_format, checked.stdout.strip())
    if inspected is None or inspected[2] == worker_target_platform():
        return inspected
    selected = subprocess.run(
        base + ["--platform", worker_target_platform()] + fields,
        env=environment, capture_output=True, text=True, timeout=_remaining(deadline),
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


def _oci_snapshot(image, primary, config_bytes, member, metadata):
    """Some engines identify an image by its OCI manifest, not its configuration."""
    manifest_types = {"application/vnd.oci.image.manifest.v1+json",
                      "application/vnd.docker.distribution.manifest.v2+json"}
    config_types = {"application/vnd.oci.image.config.v1+json", "application/vnd.docker.container.image.v1+json"}
    layer_types = {"application/vnd.oci.image.layer.v1.tar", "application/vnd.oci.image.layer.v1.tar+gzip",
                   "application/vnd.docker.image.rootfs.diff.tar", "application/vnd.docker.image.rootfs.diff.tar.gzip"}

    def digest(blob):
        return "sha256:" + hashlib.sha256(blob).hexdigest()

    def path(value):
        if not isinstance(value, str) or not re.fullmatch("sha256:[a-f0-9]{64}", value):
            raise ValueError("Invalid OCI digest")
        return "blobs/sha256/" + value[7:]

    def descriptor(info, types):
        if (not isinstance(info, dict) or info.get("mediaType") not in types or "urls" in info or "data" in info
                or type(info.get("size")) is not int or member(path(info["digest"])).size != info["size"]):
            raise ValueError("Invalid OCI descriptor")
        return info["digest"]

    try:
        manifest = metadata(path(image))
    except KeyError as error:
        raise ValueError("Docker image configuration digest mismatch") from error
    if digest(manifest) != image:
        raise ValueError("Invalid OCI manifest digest")
    obj = json.loads(manifest)
    if not isinstance(obj, dict):
        raise ValueError("Invalid pinned OCI document")
    root_type = obj.get("mediaType")
    verified = {path(image): manifest}

    def nested(entry, types):
        key = descriptor(entry, types)
        data = metadata(path(key))
        if digest(data) != key:
            raise ValueError("Corrupt OCI index child")
        verified[path(key)] = data
        return data

    def child(entry):
        result = json.loads(nested(entry, manifest_types))
        if (not isinstance(result, dict) or result.get("schemaVersion") != 2 or "subject" in result
                or result.get("mediaType") != entry["mediaType"]):
            raise ValueError("Invalid OCI index child")
        return result

    if root_type == "application/vnd.oci.image.index.v1+json":
        # Buildx pins the complete index when provenance or an SBOM is attached. Retain its exact bytes,
        # a single runnable platform and only checked attestations that explicitly reference that platform.
        entries = obj.get("manifests")
        if (obj.get("schemaVersion") != 2 or "subject" in obj or not isinstance(entries, list)
                or not 1 <= len(entries) <= 64 or not all(isinstance(e, dict) for e in entries)):
            raise ValueError("Invalid pinned OCI index")
        platform = worker_target_platform().split("/")[1]
        # The registry pins an index for all architectures. containerd may only have pulled
        # the selected platform. Preserve the index digest, never fetch foreign descriptors.
        runnable, attestations, seen = {}, [], set()
        for entry in entries:
            dd = entry.get("digest")
            path(dd)
            variant = entry.get("platform")
            annotations = entry.get("annotations", {})
            if (dd in seen or not isinstance(variant, dict) or not isinstance(annotations, dict)
                    or entry.get("mediaType") not in manifest_types or "urls" in entry or "data" in entry
                    or type(entry.get("size")) is not int or not 0 < entry["size"] <= 4 * 1024**2):
                raise ValueError("Invalid OCI index descriptor")
            seen.add(dd)
            if variant == {"os": "unknown", "architecture": "unknown"}:
                if annotations.get("vnd.docker.reference.type") != "attestation-manifest":
                    raise ValueError("Unknown OCI attachment")
                attestations.append(entry)
            elif (variant.get("os") == "linux" and re.fullmatch(r"[a-z0-9_]+", variant.get("architecture", ""))
                  and "vnd.docker.reference.type" not in annotations):
                runnable[dd] = entry
            else:
                raise ValueError("Invalid OCI platform")
        targets = [e for e in runnable.values() if e["platform"]["architecture"] == platform]
        if len(targets) != 1:
            raise ValueError("Expected exactly one runnable platform")
        target = targets[0]
        obj = child(target)
        for entry in attestations:
            binding = entry["annotations"].get("vnd.docker.reference.digest")
            if binding not in runnable:
                raise ValueError("OCI attestation is not bound to a platform")
            if binding != target["digest"]:
                continue
            if len(runnable) > 1:
                try:
                    member(path(entry["digest"]))
                except KeyError:
                    # A sparse export omits unattached blobs. Present proofs must always verify.
                    continue
            proof = child(entry)
            info = json.loads(nested(proof["config"], config_types))
            if (not isinstance(info, dict) or info.get("os") != "unknown" or info.get("architecture") != "unknown"
                    or not isinstance(proof.get("layers"), list) or not 1 <= len(proof["layers"]) <= 8):
                raise ValueError("Invalid OCI attestation config")
            for layer in proof["layers"]:
                nested(layer, {"application/vnd.in-toto+json"})
    if (not isinstance(obj, dict) or obj.get("schemaVersion") != 2 or obj.get("mediaType") not in manifest_types
            or "subject" in obj or not isinstance(obj.get("layers"), list) or len(obj["layers"]) > 128):
        raise ValueError("Expected a single pinned OCI image")
    config_id = descriptor(obj["config"], config_types)
    layers = [descriptor(layer, layer_types) for layer in obj["layers"]]
    if (config_id != digest(config_bytes) or primary["Config"] != path(config_id)
            or primary["Layers"] != [path(item) for item in layers]):
        raise ValueError("Docker and OCI archive references disagree")
    # Never restore names from the submitted index, including containerd ref annotations.
    index = {"schemaVersion": 2, "mediaType": "application/vnd.oci.image.index.v1+json",
             "manifests": [{"mediaType": root_type, "digest": image, "size": len(manifest)}]}
    return {"index.json": json.dumps(index).encode(), "oci-layout": b'{"imageLayoutVersion":"1.0.0"}',
            **verified}, layers


def docker_load_archive(snapshot, output, image, deadline, *, verify_only=False):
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
        oci, compressed = {}, []
        if "sha256:" + hashlib.sha256(config_bytes).hexdigest() != image:
            oci, compressed = _oci_snapshot(image, primary, config_bytes, member, metadata)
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
        remaining = (32 * 1024**3 if verify_only else free - archive_size)
        if remaining < 0:
            return "ARCHIVE_SPACE"

        for position, (entry, expected) in enumerate(zip(entries, digests)):
            if oci:
                checksum = hashlib.sha256()
                with source.extractfile(entry) as raw:
                    while block := raw.read(1024 * 1024):
                        if time.monotonic() >= deadline:
                            return "PULL_TIMEOUT"
                        checksum.update(block)
                if "sha256:" + checksum.hexdigest() != compressed[position]:
                    raise ValueError("OCI layer blob digest mismatch")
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

        if verify_only:
            return None
        names = layers if oci else [f"layers/{index}/layer.tar" for index in range(len(entries))]
        config_name = primary["Config"] if oci else "config.json"
        with tarfile.open(output, "w") as safe_archive:
            def add(name, content):
                item = tarfile.TarInfo(name)
                item.size = len(content)
                safe_archive.addfile(item, io.BytesIO(content))

            for filename, data in oci.items():
                add(filename, data)
            add(config_name, config_bytes)
            for name, entry in dict(zip(names, entries)).items():
                if time.monotonic() >= deadline:
                    return "PULL_TIMEOUT"
                item = tarfile.TarInfo(name)
                item.size = entry.size
                with source.extractfile(entry) as content:
                    safe_archive.addfile(item, content)
            add("manifest.json", json.dumps([{
                "Config": config_name, "RepoTags": None, "Layers": names,
            }]).encode())
    return None


def import_offline_image(image, workspace, *, root=None, deadline=None, environment=None):
    if root is None:
        root = offline_image_root()
    if root is None or workspace is None:
        return {"failure": "ARCHIVE_MISSING"}
    if deadline is None:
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
    except (OSError, TypeError, ValueError, KeyError, AttributeError, EOFError, tarfile.TarError, zlib.error):
        return {"failure": "ARCHIVE_INVALID"}
    try:
        inspected = inspect_cached_image(image, environment=environment)
        if inspected is None:
            timeout = deadline - time.monotonic()
            if timeout <= 0:
                return {"failure": "PULL_TIMEOUT"}
            loaded = subprocess.run(
                ["docker", "image", "load", "--quiet", "--input", str(prepared)],
                stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL, timeout=timeout, env=environment,
            )
            if loaded.returncode != 0:
                return {"failure": "LOAD_FAILED"}
            inspected = inspect_cached_image(image, environment=environment)
        if inspected is None or inspected[1] != image:
            return {"failure": "VERIFY_FAILED"}
        if inspected[2] != worker_target_platform():
            return {"failure": "WRONG_PLATFORM"}
        return {"actualImageId": image}
    except subprocess.TimeoutExpired:
        return {"failure": "PULL_TIMEOUT"}
    except (OSError, UnicodeError):
        return {"failure": "WORKER_ERROR"}


def _registry_failure(stderr):
    """Never return raw daemon messages (they can include credentials and signed URLs)."""
    message = stderr.lower()
    if re.search(r"\b(unauthorized|forbidden|authentication required|denied|401|403|407)\b", message):
        return "REGISTRY_AUTH"
    if re.search(r"\b(tls|x509|certificate|invalid checksum|digest mismatch|checksum mismatch|"
                 r"failed size validation|failed to verify|manifest unknown|no matching manifest|404)\b", message):
        return "PULL_FAILED"
    if re.search(r"\b(429|5[0-9]{2}|too many requests|toomanyrequests|timeout|timed out|deadline exceeded|"
                 r"connection (?:reset|refused|aborted)|network is unreachable|no such host|"
                 r"temporary failure in name resolution|service unavailable|bad gateway|unexpected eof)\b", message):
        return "REGISTRY_UNAVAILABLE"
    return "PULL_FAILED"


def buildkit_reference(image, deadline):
    """Select a pinned FROM before running any user command, never replay a completed script."""
    references = _mirror_references(image)
    if len(references) == 1:
        return references[0]
    for index, reference in enumerate(references):
        require_active_attempt()
        timeout = min(15, (deadline - time.monotonic()) / (len(references) - index))
        if timeout <= 0:
            break
        try:
            manifest = subprocess.run(
                ["docker", "buildx", "imagetools", "inspect", "--raw", reference],
                capture_output=True, timeout=timeout,
            )
        except subprocess.TimeoutExpired:
            continue
        except OSError as error:
            raise DependencyArchiveError("Cannot inspect the pinned BuildKit manifest.") from error
        if manifest.returncode == 0:
            if "sha256:" + hashlib.sha256(manifest.stdout).hexdigest() != image.partition("@")[2]:
                raise DependencyArchiveError("BuildKit mirror manifest digest mismatch.")
            return reference
        message = manifest.stderr.decode(errors="replace").lower()
        # Some workers ship buildx only inside the approved client image.
        if ("'buildx' is not a docker command" in message or "unknown command: docker buildx" in message
                or "unknown flag: --raw" in message):
            return references[0]
        if _registry_failure(message) != "REGISTRY_UNAVAILABLE":
            raise DependencyArchiveError("Cannot verify the pinned BuildKit manifest.")
    raise DependencyArchiveError("No approved BuildKit mirror is available.")


def _pull_registry(references, deadline):
    for index, reference in enumerate(references):
        require_active_attempt()
        # Divide the remaining lease among untried sites, reusing time from fast failures.
        timeout = _remaining(deadline) / (len(references) - index)
        try:
            pulled = subprocess.run(
                ["docker", "pull", "--platform", worker_target_platform(), reference],
                stdout=subprocess.DEVNULL, stderr=subprocess.PIPE, text=True, timeout=timeout,
            )
        except subprocess.TimeoutExpired:
            failure = "PULL_TIMEOUT"
            continue
        if pulled.returncode == 0:
            inspected = _inspect_local(reference, None, min(deadline, time.monotonic() + 15))
            return inspected, None if inspected else "VERIFY_FAILED"
        failure = _registry_failure(pulled.stderr)
        if failure != "REGISTRY_UNAVAILABLE":
            break
    return None, failure


def _registry_image(image, workspace, *, timeout):
    """Verify a registry image by digest and target platform."""
    if not PINNED_IMAGE.fullmatch(image):
        return {"failure": "VERIFY_FAILED"}
    if POLICY.catalog is not None and image.partition("/")[0] not in allowed_registries():
        return {"failure": "MIRROR_UNAVAILABLE"}
    try:
        deadline = time.monotonic() + timeout
        references = _mirror_references(image)
        _, inspected = _cached_reference(image, references, None, min(deadline, time.monotonic() + 15))
        if not inspected:
            inspected, failure = _pull_registry(references, deadline)
            if failure:
                return {"failure": failure}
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
