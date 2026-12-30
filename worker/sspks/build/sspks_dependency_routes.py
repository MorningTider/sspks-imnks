"""Resolve only deployment-approved dependency source and proxy IDs from the platform lease."""
from __future__ import annotations

from contextlib import contextmanager
from contextvars import ContextVar
from dataclasses import dataclass, field
import hashlib
import json
import os
from pathlib import Path
import re
import stat
from time import monotonic as _now
from urllib.parse import urlsplit

from sspks.runtime.sspks_core import DependencyArchiveError, record_build_output
from sspks.sources.sspks_resources import POLICY, approved_proxy

_CONFIG = Path(__file__).resolve().parents[1] / "config/dependency-sources.json"
_ACTIVE = ContextVar("dependency_sources", default=None)
_IDENTIFIER = re.compile(r"[a-zA-Z0-9_-]{1,64}")
_BASE = re.compile(r"https://[a-z0-9.-]{1,253}(?::[1-9][0-9]{0,4})?(?:/[A-Za-z0-9_~-][A-Za-z0-9_.~-]*)*")


class DependencyAccessError(DependencyArchiveError):
    """The selected route or repository is not authorized. Never try another source."""


def require(condition):
    if not condition:
        raise DependencyAccessError("Invalid or unavailable approved dependency source. Check platform and Worker settings.")


def _unique(entries):
    data = dict(entries)
    require(len(data) == len(entries))
    return data


def _read():
    return _CONFIG.read_bytes(), os.getenv("SPK_DEPENDENCY_REPOSITORIES", "").strip().encode()


def _digest(data, extra):
    return hashlib.sha256(data + b"\0" + extra).hexdigest()


def catalog_hash():
    return _digest(*_read())


@dataclass(frozen=True)
class Destination:
    name: str
    base: str
    strip: str
    proxy: str
    credential: bool

    def address(self, resource):
        require(not self.strip or resource.startswith(self.strip + "/"))
        uri = urlsplit(self.base)
        return uri.netloc, uri.path + resource[len(self.strip):]

    def headers(self):
        if not self.credential:
            return {}
        directory = Path(os.environ.get("SPK_DEPENDENCY_AUTH_DIRECTORY", ""))
        try:
            require(directory.is_absolute() and directory.resolve() == directory)
            mode = directory.stat()
            require(stat.S_ISDIR(mode.st_mode) and mode.st_uid == os.getuid() and not mode.st_mode & 0o077)
            fd = os.open(directory / (self.name + ".json"), os.O_RDONLY | os.O_NOFOLLOW | os.O_NONBLOCK)
            with os.fdopen(fd, "rb") as stream:
                info = os.fstat(fd)
                require(stat.S_ISREG(info.st_mode) and info.st_uid == os.getuid() and info.st_nlink == 1
                        and not info.st_mode & 0o077 and info.st_size < 16384)
                item = json.loads(stream.read(16384), object_pairs_hook=_unique)
            require(set(item) == {"base", "authorization"} and item["base"] == self.base
                    and re.fullmatch(r"(?:Bearer|Basic) [a-zA-Z0-9._~+/=-]{1,8192}", item["authorization"]))
            return {"Authorization": item["authorization"]}
        except (OSError, ValueError, TypeError, KeyError):
            raise DependencyAccessError("Worker dependency authorization unavailable.") from None

    def proxy_url(self):
        if self.proxy == "@inherit":
            return approved_proxy("dependency", "SPK_TOOLCHAIN_HTTPS_PROXY")
        token = POLICY.set({"network": {"dependency": self.proxy}})
        try:
            return approved_proxy("dependency", "")
        finally:
            POLICY.reset(token)


def _catalog(bundle):
    data, extra = _read()
    require(set(bundle) == {"revision", "catalog", "groups"} and type(bundle["revision"]) is int
            and bundle["revision"] > 0 and bundle["catalog"] == _digest(data, extra))
    config = json.loads(data, object_pairs_hook=_unique)
    ecosystems = {entry["id"]: entry for entry in config["ecosystems"]}
    repositories = {}
    additions = json.loads(extra, object_pairs_hook=_unique) if extra else []
    require(isinstance(additions, list) and len(additions) <= 128)
    for item in config["repositories"] + additions:
        # Platform metadata routes are outside the Worker download policy.
        require(isinstance(item, dict))
        if item.get("ecosystem") in ("tool-npm", "tool-pypi", "tool-composer", "tool-packagist"):
            continue
        require(set(item) == {"id", "base", "ecosystem", "credential", "kind"}
                and _IDENTIFIER.fullmatch(item["id"]) and item["id"] not in repositories
                and item["ecosystem"] in ecosystems and item["kind"] in ("DOMESTIC", "PRIVATE")
                and type(item["credential"]) is bool and (not item["credential"] or item["kind"] == "PRIVATE")
                and len(item["base"]) <= 512 and _BASE.fullmatch(item["base"]))
        uri = urlsplit(item["base"])
        require(uri.hostname and all(re.fullmatch(r"[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?", part)
                                     for part in uri.hostname.split(".")) and (uri.port or 443) <= 65535)
        repositories[item["id"]] = item
    selected = {}
    require(isinstance(bundle["groups"], list) and 1 <= len(bundle["groups"]) <= len(ecosystems))
    for group in bundle["groups"]:
        require(set(group) == {"ecosystem", "routes"} and isinstance(group["routes"], list)
                and 1 <= len(group["routes"]) <= 8)
        ecosystem = ecosystems[group["ecosystem"]]
        origin = ecosystem["origin"]
        require(origin not in selected)
        destinations = []
        for route in group["routes"]:
            require(set(route) == {"source", "proxy"})
            name, proxy = route["source"], route["proxy"]
            require(proxy in ("@inherit", "@direct") or _IDENTIFIER.fullmatch(proxy))
            if name == "@official":
                target = Destination(name, "https://" + origin, "", proxy, False)
            else:
                repo = repositories[name]
                require(repo["ecosystem"] == group["ecosystem"])
                target = Destination(name, repo["base"], ecosystem["prefix"], proxy, repo["credential"])
            require(target not in destinations)
            target.proxy_url()
            destinations.append(target)
        selected[origin] = destinations

    def hosts(key):
        origin = ecosystems[key]["origin"]
        return {urlsplit(d.base).hostname for d in selected[origin]} if origin in selected else {origin}

    require(hosts("maven").isdisjoint(hosts("maven-check")))
    return selected


@dataclass
class Endpoint:
    requests: int = 0
    successes: int = 0
    transient: int = 0
    received: int = 0
    elapsed: float = 0
    failures: int = 0
    retry_at: float = 0

    def unavailable(self):
        self.transient += 1
        self.failures = min(5, self.failures + 1)
        self.retry_at = _now() + min(300, 30 * 2 ** (self.failures - 1))

    def reachable(self, received):
        self.failures = 0
        self.retry_at = 0
        if received:
            self.successes += 1
            self.received += received

    def summary(self, origin, source, proxy):
        return {"origin": origin, "source": source, "proxy": proxy, "requests": self.requests,
                "successes": self.successes, "transient": self.transient, "bytes": self.received,
                "elapsedMillis": int(self.elapsed * 1000), "cooling": self.retry_at > _now()}


@dataclass
class Policy:
    selected: dict
    scope: str
    reported: set = field(default_factory=set)
    endpoints: dict = field(default_factory=dict)


@contextmanager
def bind(bundle):
    """Only the outer claim may bind a policy. Caller-provided lock URLs never add repositories."""
    try:
        policy = Policy({}, "")
        if bundle is not None:
            selected = _catalog(bundle)
            policy = Policy(selected, hashlib.sha256(json.dumps(bundle, sort_keys=True).encode()).hexdigest())
    except (TypeError, KeyError, ValueError, OSError, AttributeError):
        raise DependencyArchiveError("Cannot verify Worker dependency source policy.") from None
    stats = []
    token = _ACTIVE.set(policy)
    try:
        yield stats
    finally:
        _ACTIVE.reset(token)
        stats.extend(endpoint.summary(*key) for key, endpoint in policy.endpoints.items())


def cache_scope():
    policy = _ACTIVE.get()
    return ":sources:" + policy.scope if policy and policy.scope else ""


def destinations(origin):
    policy = _ACTIVE.get()
    return policy.selected.get(origin) if policy else None


def reference(origin, url):
    """Return a canonical resource and, for an explicitly selected private URL, its required base."""
    if isinstance(url, str):
        official = "https://" + origin
        bases = [d.base for d in destinations(origin) or () if d.base != official and url.startswith(d.base + "/")]
        if bases:
            base = max(bases, key=len)
            return url[len(base):], base
        if url.startswith(official + "/"):
            return url[len(official):], None
    return "", None


def _key(origin, target):
    source = target.name if target else "@official"
    proxy = target.proxy if target else "@inherit"
    if proxy == "@inherit":
        network = POLICY.get().get("network") or {}
        require(isinstance(network, dict))
        proxy = network.get("dependency")
        if proxy is None:
            proxy = "@inherit" if os.getenv("SPK_TOOLCHAIN_HTTPS_PROXY") else "@direct"
        require(isinstance(proxy, str) and (proxy in ("@inherit", "@direct") or _IDENTIFIER.fullmatch(proxy)))
    return origin, source, proxy


def ordered(origin, base):
    """Probe recovered routes in policy order. Keep cooling routes as a last resort."""
    choices = destinations(origin)
    if base is not None:
        choices = [d for d in choices or () if d.base == base]
        require(choices)
    if not choices:
        return []
    # An inherited proxy can resolve to the same ID as a second explicitly selected route.
    unique = {}
    for choice in choices:
        unique.setdefault(_key(origin, choice), choice)
    endpoints = _ACTIVE.get().endpoints
    now = _now()

    def priority(key):
        state = endpoints.get(key)
        return state.retry_at if state and state.retry_at > now else 0

    return [unique[key] for key in sorted(unique, key=priority)]


@contextmanager
def attempt(origin, target):
    """Count transport attempts only. A missing file does not imply a failing endpoint."""
    policy = _ACTIVE.get()
    endpoint = policy.endpoints.setdefault(_key(origin, target), Endpoint()) if policy else Endpoint()
    endpoint.requests += 1
    started = _now()
    try:
        yield endpoint
    finally:
        endpoint.elapsed += _now() - started


def note_retry(origin, previous, following):
    """Record each transition once per lease, without exposing request paths, addresses or headers."""
    policy = _ACTIVE.get()
    old, new = _key(origin, previous), _key(origin, following)
    transition = old, new
    if policy and transition not in policy.reported:
        policy.reported.add(transition)
        record_build_output((f"[dependency-retry] {origin} {old[1]} ({old[2]}) -> "
                             f"{new[1]} ({new[2]})\n").encode("ascii"))
