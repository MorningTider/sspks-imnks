"""Worker-local resource routing, retry policy and cache boundaries. No network listener."""
from __future__ import annotations

import hashlib
import os
import re
import stat
import time
from contextvars import ContextVar
from pathlib import Path
from types import MappingProxyType

from sspks.runtime.sspks_core import require_active_attempt, DependencyArchiveError


class Adapters:
    """Only trusted Worker code can bind a kind. A claim can never import code by name."""

    def __init__(self, handlers):
        if not handlers or any(not re.fullmatch(r"[a-z][a-z0-9-]*", name) or not callable(action)
                               for name, action in handlers.items()):
            raise ValueError("Invalid resource adapter")
        self.handlers = MappingProxyType(dict(handlers))

    def acquire(self, kind, *args, **kwargs):
        action = self.handlers.get(kind)
        if not action:
            raise ValueError("Unsupported resource type")
        return action(*args, **kwargs)


# A worker handling a legacy claim retains the existing default Git/registry behaviour.
POLICY = ContextVar("resource_policy", default={})
SOURCE = ContextVar("resource_source", default=None)


def claimed_inputs(task, claim):
    policy = {**(claim.get("gitFetchSettings") or {}), **(claim.get("resourceFetchSettings") or {})}
    return {**task, "releaseAssets": claim.get("releaseAssets"), "gitFetchSettings": policy or None,
            "resourceFetchSettings": claim.get("resourceFetchSettings"),
            "executionBudget": claim.get("executionBudget")}


def private_directory(path):
    if not path.is_absolute() or ".." in path.parts:
        raise ValueError("Resource cache must be an absolute directory")
    path.mkdir(mode=0o700, parents=True, exist_ok=True)
    info = path.lstat()
    if not stat.S_ISDIR(info.st_mode) or info.st_uid != os.getuid() or info.st_mode & 0o077:
        raise ValueError("Resource cache must be private and owned by the Worker")
    return path


def resource_cache_root():
    configured = os.environ.get("SPK_WORKER_RESOURCE_ROOT")
    root = private_directory(Path(configured) if configured is not None else Path.home() / ".cache" / "sspks" / "resources")
    if pool := os.environ.get("SPK_CACHE_POOL"):
        from sspks.runtime.sspks_monitor import host_id
        key = hashlib.sha256(f"{host_id()}:{pool}".encode()).hexdigest()
        return private_directory(root / ("pool-" + key))
    return root


def retry_transient(action, deadline, log, unavailable):
    """A single absolute deadline bounds every attempt, including all sleeps."""
    policy = POLICY.get()
    attempts = policy.get("maxAttempts", 3)
    if type(attempts) is not int or not 1 <= attempts <= 5:
        raise ValueError("Invalid download attempt count")
    for index in range(attempts):
        require_active_attempt()
        if time.monotonic() >= deadline:
            raise DependencyArchiveError("Automatic preparation exceeded the build deadline.")
        try:
            return action()
        except unavailable as error:
            delay = 2 ** index if policy.get("backoff", "exponential") == "exponential" else 1
            if index + 1 == attempts or time.monotonic() + delay >= deadline:
                raise
            log(f"{error} Retrying download {index + 1}/{attempts - 1} in {delay}s.")
            time.sleep(delay)
