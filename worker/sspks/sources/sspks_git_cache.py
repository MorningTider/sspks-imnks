"""One private, process-locked bare Git store per repository and access boundary."""

from __future__ import annotations

import fcntl
import hashlib
import json
import os
from pathlib import Path
import re
import shutil
import stat
import tempfile
import time
from contextlib import ExitStack, contextmanager

from sspks.sources.sspks_cache import account, byte_limit, managed
from sspks.runtime.sspks_core import require_active_attempt
from sspks.build.sspks_dependencies import dependency_log
from sspks.sources.sspks_resources import approved_proxy, private_directory, resource_cache_root
from sspks.runtime.sspks_workspace import minimum_workspace_bytes


def scope_key(task, access, policy):
    # Never store the credentials, proxy or even the repository URL in a path.
    identity = [
        task["repository"], task.get("projectId") if access or managed() else None,
        access and [access["username"], access["secret"]],
        approved_proxy("git", "SPK_GIT_HTTPS_PROXY"), os.getenv("SPK_GIT_CA_FILE"),
        None if policy.get("incremental", True) else task["commitSha"],
    ]
    return hashlib.sha256(json.dumps(identity, separators=(",", ":")).encode()).hexdigest()


@contextmanager
def partition_lock(root, key, deadline):
    # Lock files are outside evictable directories. The bounded set of lock
    # stripes cannot grow with the number of repositories or pinned commits.
    path = root / (key[:3] + ".lock")
    with os.fdopen(os.open(path, os.O_RDWR | os.O_CREAT | os.O_NOFOLLOW, 0o600), "r+b") as lock:
        while True:
            require_active_attempt()
            try:
                fcntl.flock(lock, fcntl.LOCK_EX | fcntl.LOCK_NB)
                break
            except BlockingIOError:
                if deadline is None:
                    yield False
                    return
                if time.monotonic() >= deadline:
                    raise TimeoutError("Timed out waiting for the Git object cache lock")
                time.sleep(0.15)
        yield True


def prune(root, byte_limit):
    """Evict whole repositories in LRU order. Never delete a live checkout."""
    entries = []
    for path in root.iterdir():
        if not re.fullmatch("[0-9a-f]{64}", path.name):
            continue
        try:
            info = path.lstat()
            if not stat.S_ISDIR(info.st_mode) or info.st_uid != os.getuid():
                continue
            size = sum((Path(parent) / name).lstat().st_size
                       for parent, _, names in os.walk(path) for name in names)
            entries.append((info.st_mtime_ns, path, size))
        except FileNotFoundError:
            continue  # Another worker completed a prune or moved a staging pack.
    total = sum(size for _, _, size in entries)
    for mtime, path, size in sorted(entries):
        if total <= byte_limit and shutil.disk_usage(root).free >= minimum_workspace_bytes():
            break
        with partition_lock(root, path.name, None) as acquired:
            if acquired and path.is_dir() and path.lstat().st_mtime_ns == mtime:
                shutil.rmtree(path)
                total -= size
                account(removed=size)


@contextmanager
def git_store(task, access, policy, workspace, deadline):
    """Return a repository directory inaccessible to build scripts and other identities."""
    if not policy.get("cacheEnabled", True) or task.get("replay") or "local-cache" not in policy["strategies"]:
        with tempfile.TemporaryDirectory(dir=workspace) as folder:
            yield Path(folder), False
        return

    key = scope_key(task, access, policy)
    log = workspace / "fetch-source.log"
    with ExitStack() as locks:
        try:
            root = private_directory(resource_cache_root() / "git")
            limit = byte_limit(policy.get("cacheMaxMiB", 4096) * 1024**2)
            locks.enter_context(partition_lock(root, key, deadline))
            directory = private_directory(root / key)
            private_directory(directory / "verified.git")
            partial = directory / ("partial-" + task["commitSha"] + ".git")
            if partial.exists() or partial.is_symlink():
                private_directory(partial)
            # A crash can leave unpublished packs or a half-initialized bare repository.
            for stale in directory.glob("scratch-*"):
                if stale.is_dir() and not stale.is_symlink():
                    shutil.rmtree(stale)
        except TimeoutError:
            raise
        except (OSError, ValueError):
            locks.close()
            dependency_log(log, "Git cache unavailable or not private. Using an isolated temporary workspace.")
            with tempfile.TemporaryDirectory(dir=workspace) as folder:
                yield Path(folder), False
            return
        try:
            yield directory, True
        finally:
            # The job has its own verified checkout by now. Even an oversized
            # repository can be evicted without breaking a build in progress.
            try:
                os.utime(directory, None)
                locks.close()
                prune(root, limit)
            except OSError:
                dependency_log(log, "Git cache cleanup deferred.")
