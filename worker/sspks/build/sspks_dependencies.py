"""Content-addressed dependency staging with disk and time limits."""

from __future__ import annotations

import hashlib
import os
import re
import shutil
import stat
import tarfile
import tempfile
import time
import zlib
from pathlib import Path

from sspks.runtime.sspks_core import (
    DependencyArchiveError,
    record_build_output,
    require_active_attempt,
)
from sspks.runtime.sspks_workspace import (
    minimum_workspace_bytes,
)


def stage_dependency_directory(workspace, index, digest, environment, deadline):
    if not re.fullmatch(r"[a-f0-9]{64}", digest):
        raise DependencyArchiveError("Invalid dependency archive SHA-256.")
    sources = []
    if managed := environment.get("SPK_BUILD_DEPENDENCY_ARCHIVES"):
        sources.append(Path(managed).resolve() / f"{digest}.tar.gz")
    if configured := environment.get("SPK_WORKER_DEPENDENCY_ROOT"):
        root = Path(configured).resolve()
        archives = (root / "archives").resolve()
        if not archives.is_relative_to(root):
            raise DependencyArchiveError("Dependency archives must be inside the configured cache.")
        sources.append(archives / f"{digest}.tar.gz")
    if not sources:
        raise DependencyArchiveError("Worker dependency cache is not configured.")
    destination = workspace / f"stage-{index}-dependencies"
    limit = shutil.disk_usage(workspace).free - minimum_workspace_bytes()
    checksum = hashlib.sha256()
    copied = 0
    for source_path in sources:
        try:
            descriptor = os.open(source_path, os.O_RDONLY | os.O_NOFOLLOW | os.O_NONBLOCK)
            break
        except FileNotFoundError:
            continue
        except OSError as error:
            raise DependencyArchiveError("The pinned dependency archive cannot be opened.") from error
    else:
        raise DependencyArchiveError("The pinned dependency archive is missing.")

    def require_budget():
        require_active_attempt()
        if time.monotonic() >= deadline:
            raise DependencyArchiveError("The dependency archive exceeded the build deadline.")

    try:
        with os.fdopen(descriptor, "rb") as source, tempfile.TemporaryFile(dir=workspace) as snapshot:
            source_stat = os.fstat(source.fileno())
            if not stat.S_ISREG(source_stat.st_mode):
                raise DependencyArchiveError("The pinned dependency archive must be a regular file.")
            if source_stat.st_size > limit:
                raise DependencyArchiveError("Insufficient space to verify the dependency archive.")
            while block := source.read(1024 * 1024):
                require_budget()
                copied += len(block)
                if copied > limit:
                    raise DependencyArchiveError("Insufficient space to verify the dependency archive.")
                checksum.update(block)
                snapshot.write(block)
            if checksum.hexdigest() != digest:
                raise DependencyArchiveError("Dependency archive SHA-256 mismatch.")
            snapshot.seek(0)
            destination.mkdir()
            remaining = shutil.disk_usage(workspace).free - minimum_workspace_bytes()
            block_size = os.statvfs(workspace).f_frsize

            def bounded_data(member, path):
                nonlocal remaining
                require_budget()
                entry = tarfile.data_filter(member, path)
                remaining -= ((max(1, entry.size) + block_size - 1) // block_size) * block_size
                if remaining < 0:
                    raise DependencyArchiveError("Insufficient space to extract the dependency archive.")
                return entry

            with tarfile.open(fileobj=snapshot, mode="r:gz") as archive:
                archive.extractall(destination, filter=bounded_data)
    except (OSError, EOFError, tarfile.TarError, zlib.error) as error:
        raise DependencyArchiveError("The pinned dependency archive could not be read or extracted.") from error
    return destination


def dependency_log(log_path, message):
    output = (message + "\n").encode()
    with log_path.open("ab") as log:
        log.write(output)
    record_build_output(output)
