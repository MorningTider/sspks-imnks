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
from sspks.sources.sspks_network import LeasePolicy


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
POLICY = LeasePolicy()
SOURCE = ContextVar("resource_source", default=None)


def allowed_registries():
    if POLICY.catalog is not None:
        return POLICY.catalog.registries
    return {v.strip() for v in os.getenv("SPK_BUILD_IMAGE_REGISTRIES", "").split(",") if v.strip()}


def _route_id(kind):
    routes = POLICY.get().get("network") or {}
    if not isinstance(routes, dict):
        raise DependencyArchiveError("Invalid network policy.")
    return routes.get(kind)


def _approved(identifier, variable):
    if not isinstance(identifier, str) or not re.fullmatch("[a-zA-Z0-9_-]{1,64}", identifier):
        raise DependencyArchiveError("Invalid network route name.")
    catalog = POLICY.catalog
    if catalog is not None:
        if variable == "SPK_APPROVED_PROXIES" and identifier in catalog.proxies:
            return catalog.proxies[identifier]
        if variable == "SPK_TOOLCHAIN_MIRRORS" and identifier in catalog.mirrors:
            return "https://" + catalog.mirrors[identifier]
        raise DependencyArchiveError("Unapproved Worker network route.")
    values = [item.strip().partition("=")[2] for item in os.getenv(variable, "").split(",")
              if item.strip().partition("=")[0] == identifier]
    if len(values) != 1 or not values[0]:
        raise DependencyArchiveError(f"Missing or ambiguous Worker route in {variable}.")
    return values[0]


def approved_proxy(kind, default):
    """Resolve the lease identifier locally. A missing approved route must not fall back to direct."""
    selected = _route_id(kind)
    if selected is None:
        return os.getenv(default, "") if default else ""
    return selected_proxy(selected)


def selected_proxy(selected):
    """Resolve a source-specific override in the same lease as its parent route."""
    if selected == "@direct":
        return ""
    address = _approved(selected, "SPK_APPROVED_PROXIES")
    match = re.fullmatch(r"http://(?:[A-Za-z0-9.-]+|\[[0-9a-fA-F:]+\]):([0-9]{1,5})", address)
    if not match or not 1 <= int(match[1]) <= 65535:
        raise DependencyArchiveError("Invalid SPK_APPROVED_PROXIES endpoint.")
    return address


def claimed_inputs(task, claim):
    policy = {**(claim.get("gitFetchSettings") or {}), **(claim.get("resourceFetchSettings") or {})}
    return {**task, **({"environmentPlan": claim["environmentPlan"]} if claim.get("environmentPlan") else {}),
            "releaseAssets": claim.get("releaseAssets"), "gitFetchSettings": policy or None,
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
