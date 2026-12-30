"""Recover only immutable image identities. Backups never restore a repository tag."""
from __future__ import annotations

import gzip
import os
from pathlib import Path
import re
import shutil
import stat
import subprocess
import tarfile
import tempfile
import time
import zlib

from sspks.runtime.sspks_core import PINNED_IMAGE, require_active_attempt, worker_target_platform
from sspks.runtime.sspks_workspace import minimum_workspace_bytes
from sspks.sources.sspks_cache import lease
from sspks.sources.sspks_images import (
    docker_load_archive, import_offline_image, inspect_cached_image, offline_image_root, prepare_image,
)
from sspks.sources.sspks_resources import private_directory, resource_cache_root, retry_transient

IMAGE_ID = re.compile(r"sha256:[a-f0-9]{64}")
_RECOVERY_ERRORS = (OSError, ValueError, KeyError, TypeError, AttributeError, EOFError, tarfile.TarError, zlib.error, subprocess.SubprocessError)


def backup_root():
    return private_directory(resource_cache_root() / "image-backups")


def remember_origin(reference, image_id):
    """Only a separate successful image preparation lease establishes a source."""
    if not PINNED_IMAGE.fullmatch(reference) or not IMAGE_ID.fullmatch(image_id):
        return
    try:
        folder = backup_root()
        origin = folder / (image_id[7:] + ".origin")
        handle = lease(origin)
        if handle:
            with handle, tempfile.TemporaryDirectory(dir=folder) as tmp:
                staged = Path(tmp) / "source"
                staged.write_text(reference, encoding="ascii")
                staged.replace(origin)
    except _RECOVERY_ERRORS:
        pass  # Losing an optional source mapping cannot change the preparation result.


def _approved_source(reference, folder, environment):
    if environment.get("SPK_WORKER_REPLAY") or os.getenv("SPK_TOOLCHAIN_PUBLIC_ENABLED", "true").lower() != "true":
        return None
    # Even a previously approved preparation may use only a still-authorized registry.
    registries = {name.strip() for name in os.getenv("SPK_BUILD_IMAGE_REGISTRIES", "").split(",")}
    if IMAGE_ID.fullmatch(reference):
        origin = folder / (reference[7:] + ".origin")
        try:
            with os.fdopen(os.open(origin, os.O_RDONLY | os.O_NOFOLLOW | os.O_NONBLOCK), "r", encoding="ascii") as info:
                entry = os.fstat(info.fileno())
                if not stat.S_ISREG(entry.st_mode) or entry.st_uid != os.getuid() or entry.st_nlink != 1 or entry.st_size > 512:
                    return None
                reference = info.read(513)
        except FileNotFoundError:
            return None
    elif PINNED_IMAGE.fullmatch(reference):
        # A pipeline may not authorize a new registry pull. Look for the exact prewarmed digest.
        for item in folder.glob("*.origin"):
            if re.fullmatch(r"[a-f0-9]{64}\.origin", item.name) and _approved_source(
                    "sha256:" + item.stem, folder, environment) == reference:
                return reference
        return None
    if PINNED_IMAGE.fullmatch(reference) and reference.partition("/")[0] in registries:
        return reference
    return None


def _recover(image, environment, workspace, deadline, log):
    folder = backup_root()
    bare = IMAGE_ID.fullmatch(image)
    if bare:
        archive = folder / (image[7:] + ".tar")
        with lease(archive, deadline):
            for source, root in (("trusted backup", folder), ("offline archive", offline_image_root())):
                if root is None:
                    continue
                require_active_attempt()
                with tempfile.TemporaryDirectory(dir=workspace) as tmp:
                    outcome = import_offline_image(image, Path(tmp), root=root, deadline=deadline, environment=environment)
                if outcome.get("actualImageId") == image:
                    log(f"restored {image} from {source}.")
                    return True
                if outcome.get("failure") != "ARCHIVE_MISSING":
                    log(f"{source} rejected ({outcome['failure']}).")
                    return False
    reference = _approved_source(image, folder, environment)
    if not reference:
        log("no approved recovery source for the missing image.")
        return False

    return _pull(reference, image if bare else None, workspace, deadline, log)


def download_candidate(reference, image, environment, workspace, deadline, log):
    """Only a frozen, doubly pinned entry can authorize a first pull without prewarming."""
    registries = {x.strip() for x in os.getenv("SPK_BUILD_IMAGE_REGISTRIES", "").split(",")}
    if (environment.get("SPK_WORKER_REPLAY") or os.getenv("SPK_TOOLCHAIN_PUBLIC_ENABLED", "true").lower() != "true"
            or not IMAGE_ID.fullmatch(image) or not PINNED_IMAGE.fullmatch(reference)
            or reference.partition("/")[0] not in registries):
        log("candidate not authorized by this worker.")
        return False
    require_active_attempt()
    if not _pull(reference, image, workspace, deadline, log):
        return False
    log(f"downloaded verified candidate {image}.")
    return True


def _pull(reference, expected, workspace, deadline, log):
    def pull():
        require_active_attempt()
        if time.monotonic() >= deadline:
            raise TimeoutError("Image preparation deadline exhausted.")
        result = prepare_image(reference, workspace, timeout=min(90, max(1, int(deadline - time.monotonic()))))
        if result.get("failure") in ("PULL_TIMEOUT", "REGISTRY_UNAVAILABLE"):
            raise TimeoutError(result["failure"])
        return result

    try:
        result = retry_transient(pull, deadline, log, TimeoutError)
    except TimeoutError:
        log("registry recovery retry budget exhausted.")
        return False
    if not result.get("actualImageId") or (expected and result["actualImageId"] != expected):
        log(f"registry recovery rejected ({result.get('failure', 'VERIFY_FAILED')}).")
        return False
    log("restored the exact approved registry digest.")
    return True


def recover(image, environment, workspace, deadline, log):
    if not (IMAGE_ID.fullmatch(image) or PINNED_IMAGE.fullmatch(image)):
        return False
    try:
        return _recover(image, environment, workspace, deadline, log)
    except _RECOVERY_ERRORS:
        log("could not verify a recovery source.")
        return False


def _save(image, environment, archive, deadline):
    """Require headroom for save plus verification, and never evict a known-good backup."""
    size = subprocess.run(["docker", "image", "inspect", "--format", "{{.Size}}", image],
                          capture_output=True, text=True, check=True, timeout=5, env=environment).stdout.strip()
    limit = int(os.getenv("SPK_WORKER_IMAGE_BACKUP_MIB", "4096")) * 1024**2
    used = sum(item.lstat().st_size for item in archive.parent.glob("*.tar") if item != archive)
    free = shutil.disk_usage(archive.parent).free - minimum_workspace_bytes()
    if not size.isdecimal() or not 0 < int(size) <= min(limit - used, free // 3):
        return "skipped backup due to disk reserve or capacity limit."
    with tempfile.TemporaryDirectory(dir=archive.parent) as tmp:
        staged = Path(tmp) / "verified.tar"
        with tempfile.TemporaryFile(dir=tmp) as raw:
            subprocess.run(["docker", "image", "save", image], stdout=raw, stderr=subprocess.DEVNULL, check=True,
                           env=environment, timeout=max(1, deadline - time.monotonic()))
            require_active_attempt()
            raw.seek(0)
            failure = docker_load_archive(raw, staged, image, deadline)
            if failure or staged.stat().st_size > limit - used:
                return "backup rejected by archive checks or capacity limit."
        staged.chmod(0o600)
        staged.replace(archive)
        _mark_checked(archive)
    return f"saved verified backup for {image}."


def _fingerprint(archive):
    entry = archive.lstat()
    if (not stat.S_ISREG(entry.st_mode) or entry.st_nlink != 1 or entry.st_uid != os.getuid()
            or entry.st_mode & 0o022):
        raise ValueError("Unsafe backup path.")
    return f"{entry.st_ino}:{entry.st_size}:{entry.st_mtime_ns}:{entry.st_ctime_ns}"


def _mark_checked(archive):
    with tempfile.TemporaryDirectory(dir=archive.parent) as tmp:
        staged = Path(tmp) / "check"
        staged.write_text(f"{int(time.time())} {_fingerprint(archive)}", encoding="ascii")
        staged.replace(archive.with_suffix(".checked"))


def _last_checked(archive):
    fingerprint = _fingerprint(archive)
    try:
        stamp = archive.with_suffix(".checked")
        _fingerprint(stamp)
        if stamp.lstat().st_size <= 200:
            checked, _, recorded = stamp.read_text(encoding="ascii").partition(" ")
            if recorded == fingerprint and checked.isdecimal() and int(checked) <= time.time():
                return int(checked)
    except (OSError, ValueError):
        pass
    return 0


def _audit(image, archive, deadline, log):
    """Return false only for an invalid archive, never on a timeout or a concurrent write."""
    previous = _fingerprint(archive)
    try:
        with os.fdopen(os.open(archive, os.O_RDONLY | os.O_NOFOLLOW | os.O_NONBLOCK), "rb") as src:
            failure = docker_load_archive(src, archive, image, deadline, verify_only=True)
    except (ValueError, KeyError, TypeError, AttributeError, EOFError, tarfile.TarError, zlib.error, gzip.BadGzipFile):
        failure = "ARCHIVE_INVALID"
    if previous != _fingerprint(archive) or failure in ("PULL_TIMEOUT", "ARCHIVE_SPACE"):
        log("backup verification deferred.")
        return True
    if failure:
        log(f"backup rejected for {image}: {failure}.")
        return False
    _mark_checked(archive)
    log(f"verified existing backup for {image}.")
    return True


def backup(image, environment, deadline, log):
    if not IMAGE_ID.fullmatch(image):
        return
    try:
        archive = backup_root() / (image[7:] + ".tar")
        if os.path.lexists(archive) and time.time() - _last_checked(archive) < 86400:
            return
        deadline = min(deadline - 10, time.monotonic() + 120)
        if deadline <= time.monotonic():
            log("skipped backup to preserve the build time budget.")
            return
        writer = lease(archive.parent / "writer")
        if not writer:
            log("another backup is in progress, deferring this backup.")
            return
        with writer:
            lock = lease(archive)
            if lock:
                with lock:
                    if os.path.lexists(archive):
                        if _audit(image, archive, deadline, log):
                            return
                        local = inspect_cached_image(image, environment=environment)
                        if not local or local[1] != image or local[2] != worker_target_platform():
                            log("backup repair unavailable: original image missing.")
                            return
                    log(_save(image, environment, archive, deadline))
    except _RECOVERY_ERRORS:
        log("backup unavailable, keeping the verified local image.")


def audit_backups():
    """One due archive per maintenance pass. Rotate failed attempts so they cannot starve healthy IDs."""
    folder = backup_root()
    due = []
    for archive in folder.glob("*.tar"):
        if not re.fullmatch("[0-9a-f]{64}", archive.stem):
            continue
        try:
            if time.time() - _last_checked(archive) >= 86400:
                last = archive.with_suffix(".attempt")
                due.append((last.lstat().st_mtime if os.path.lexists(last) else 0, archive))
        except (OSError, ValueError):
            print("Environment recovery: unsafe backup path, audit skipped.", flush=True)
    if due:
        _, archive = min(due)
        with tempfile.TemporaryDirectory(dir=folder) as tmp:
            mark = Path(tmp) / "at"
            mark.touch()
            mark.replace(archive.with_suffix(".attempt"))
        backup("sha256:" + archive.stem, os.environ.copy(), time.monotonic() + 130,
               lambda message: print("Environment recovery: " + message, flush=True))


def maintain_builder():
    """Off the pool heartbeat path, repair a locally configured builder before admission."""
    try:
        audit_backups()
    except _RECOVERY_ERRORS:
        print("Environment recovery: backup audit unavailable.", flush=True)
    image = os.getenv("SPK_BUILDKIT_IMAGE")
    if not image or not (IMAGE_ID.fullmatch(image) or PINNED_IMAGE.fullmatch(image)):
        return
    deadline = time.monotonic() + 120
    environment = os.environ.copy()

    def log(message):
        print(f"Environment recovery: {message}", flush=True)

    inspected = inspect_cached_image(image)
    if not inspected:
        with tempfile.TemporaryDirectory() as tmp:
            if not recover(image, environment, Path(tmp), deadline, log):
                return
        inspected = inspect_cached_image(image)
    if inspected and inspected[2] == worker_target_platform() and (inspected[1] == image or PINNED_IMAGE.fullmatch(image)):
        from sspks.runtime.sspks_inventory import record_builder_use
        record_builder_use(environment, inspected[1])
        if inspected[1] == image:
            backup(image, environment, deadline, log)
