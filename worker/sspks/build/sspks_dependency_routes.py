"""Resolve lease identifiers against the deployment and immutable platform source directories."""
from __future__ import annotations

from contextlib import contextmanager
from contextvars import ContextVar
from threading import Lock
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
from sspks.sources.sspks_network import read_snapshot
from sspks.sources.sspks_resources import POLICY, approved_proxy, selected_proxy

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
    public_mirror: bool = False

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
        return selected_proxy(self.proxy)


_NUGET = "api.nuget.org"
_FLAT_CONTAINER = "/v3-flatcontainer"
_METADATA = {"tool-npm", "tool-pypi", "tool-composer", "tool-packagist"}
_FIELDS = {"id", "base", "ecosystem", "credential", "kind"}


def _validate_repository(item, ecosystems):
    require(isinstance(item, dict) and item.keys() == _FIELDS and _IDENTIFIER.fullmatch(item["id"])
            and (item["ecosystem"] in ecosystems or item["ecosystem"] in _METADATA)
            and item["kind"] in ("DOMESTIC", "PRIVATE") and type(item["credential"]) is bool
            and (not item["credential"] or (item["kind"] == "PRIVATE" and item["ecosystem"] not in _METADATA))
            and len(item["base"]) <= 512 and _BASE.fullmatch(item["base"]))
    uri = urlsplit(item["base"])
    require(uri.hostname and all(re.fullmatch(r"[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?", part)
                                 for part in uri.hostname.split(".")) and (uri.port or 443) <= 65535)


def _managed(bundle, deployed, ecosystems):
    """A local deployment entry may only be switched on or off by the administrator."""
    snapshot = read_snapshot(bundle["managedCatalog"])
    require(snapshot.keys() == {"revision", "managed", "catalog", "repositories"} and snapshot["managed"] is True
            and type(snapshot["revision"]) is int and snapshot["revision"] > 0
            and snapshot["catalog"] == bundle["catalog"])
    rows = snapshot["repositories"]
    require(isinstance(rows, list) and len(deployed) <= len(rows) <= len(deployed) + 128)
    seen, selected = set(), {}
    addresses = {(item["ecosystem"], item["base"]) for item in deployed.values()}
    for row in rows:
        require(row.keys() == _FIELDS | {"builtin", "enabled"}
                and type(row["builtin"]) is bool and type(row["enabled"]) is bool)
        item = {field: row[field] for field in _FIELDS}
        _validate_repository(item, ecosystems)
        name = item["id"]
        require(name not in seen and row["builtin"] == (name in deployed))
        seen.add(name)
        if row["builtin"]:
            require(deployed[name] == item)
        else:
            address = item["ecosystem"], item["base"]
            require(address not in addresses)
            addresses.add(address)
        if row["enabled"] and item["ecosystem"] in ecosystems:
            selected[name] = item
    require(deployed.keys() <= seen)
    return selected


def ecosystems_for(config):
    """Include the platform protocol extensions without invalidating existing policy snapshots."""
    ecosystems = {entry["id"]: entry for entry in config["ecosystems"]}
    # Separate package mirrors can share the NuGet origin without changing the deployed fingerprint.
    ecosystems["nuget-files"] = dict(id="nuget-files", origin=_NUGET, prefix=_FLAT_CONTAINER)
    ecosystems["packagist"] = dict(id="packagist", origin="repo.packagist.org", prefix="")
    return ecosystems


def _catalog(bundle):
    data, extra = _read()
    fields = {"revision", "catalog", "groups"}
    require(set(bundle) in (fields, fields | {"managedCatalog"}) and type(bundle["revision"]) is int
            and bundle["revision"] > 0 and bundle["catalog"] == _digest(data, extra))
    config = json.loads(data, object_pairs_hook=_unique)
    ecosystems = ecosystems_for(config)
    repositories = {}
    additions = json.loads(extra, object_pairs_hook=_unique) if extra else []
    require(isinstance(additions, list) and len(additions) <= 128)
    # The platform's npm metadata entry mirrors the built-in file repository but is never downloadable.
    tools = [dict(row, id="tool-npm-cn", ecosystem="tool-npm")
             for row in config["repositories"] if row["id"] == "npm-cn"]
    for item in config["repositories"] + tools + additions:
        _validate_repository(item, ecosystems)
        require(item["id"] not in repositories)
        repositories[item["id"]] = item
    if "managedCatalog" in bundle:
        repositories = _managed(bundle, repositories, ecosystems)
    selected = {}
    require(isinstance(bundle["groups"], list) and 1 <= len(bundle["groups"]) <= len(ecosystems))
    for group in bundle["groups"]:
        require(set(group) == {"ecosystem", "routes"} and isinstance(group["routes"], list)
                and 1 <= len(group["routes"]) <= 8)
        ecosystem = ecosystems[group["ecosystem"]]
        origin = ecosystem["origin"]
        key = origin
        if ecosystem["id"] == "nuget-files":
            require("managedCatalog" in bundle)
            key += _FLAT_CONTAINER
        require(key not in selected)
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
                target = Destination(name, repo["base"], ecosystem["prefix"], proxy, repo["credential"],
                                     repo["kind"] == "DOMESTIC" and not repo["credential"])
            require(target not in destinations)
            target.proxy_url()
            destinations.append(target)
        selected[key] = destinations

    def hosts(key):
        origin = ecosystems[key]["origin"]
        return {urlsplit(d.base).hostname for d in selected[origin]} if origin in selected else {origin}

    require(hosts("maven").isdisjoint(hosts("maven-check")))
    return selected


@dataclass
class Endpoint:
    lock: object = field(default_factory=Lock, init=False, repr=False, compare=False)
    requests: int = 0
    successes: int = 0
    transient: int = 0
    received: int = 0
    elapsed: float = 0
    failures: int = 0
    retry_at: float = 0

    def unavailable(self):
        with self.lock:
            self.transient += 1
            self.failures = min(5, self.failures + 1)
            self.retry_at = _now() + min(300, 30 * 2 ** (self.failures - 1))

    def reachable(self, received):
        with self.lock:
            self.failures = 0
            self.retry_at = 0
            if received:
                self.successes += 1
                self.received += received

    def summary(self, origin, source, proxy, ecosystem):
        return {**({"ecosystem": ecosystem} if ecosystem else {}), "origin": origin, "source": source, "proxy": proxy, "requests": self.requests,
                "successes": self.successes, "transient": self.transient, "bytes": self.received,
                "elapsedMillis": int(self.elapsed * 1000), "cooling": self.retry_at > _now()}


@dataclass
class Policy:
    selected: dict
    scope: str
    reported: set = field(default_factory=set)
    endpoints: dict = field(default_factory=dict)
    incompatible: set = field(default_factory=set)
    repairs: dict = field(default_factory=dict)
    lock: object = field(default_factory=Lock)


@contextmanager
def bind(bundle):
    """Only the outer claim may bind a policy. Caller-provided lock URLs never add repositories."""
    try:
        policy = Policy({}, "")
        if bundle is not None:
            selected = _catalog(bundle)
            policy = Policy(selected, hashlib.sha256(json.dumps(bundle, sort_keys=True).encode()).hexdigest())
    except (TypeError, KeyError, ValueError, OSError, AttributeError, RecursionError):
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


def public_alternatives(origin):
    choices = destinations(origin) or ()
    return (len({d.base for d in choices}) > 1 and any(d.public_mirror for d in choices)
            and all(d.public_mirror or d.name == "@official" for d in choices))


def metadata_choices(choices):
    policy = _ACTIVE.get()
    with policy.lock:
        return [d for d in choices if d not in policy.incompatible]


def incompatible_metadata(origin, target, reason):
    """Only a systematic URL rewrite disqualifies a mirror for other metadata in this lease."""
    policy = _ACTIVE.get()
    with policy.lock:
        if reason == "rewritten-tarball":
            policy.incompatible.add(target)
        key = origin, target.name, reason
        policy.repairs[key] = policy.repairs.get(key, 0) + 1
        if policy.repairs[key] == 1:
            record_build_output(f"[dependency-repair] {origin} {target.name} {reason}\n".encode("ascii"))


def repair_summary():
    policy = _ACTIVE.get()
    if policy:
        with policy.lock:
            return [f"[dependency-repair] {origin} {source} {reason} requests={count}"
                    for (origin, source, reason), count in sorted(policy.repairs.items())]
    return []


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


def _key(origin, target, resource):
    source = target.name if target else "@official"
    proxy = target.proxy if target else "@inherit"
    if proxy == "@inherit":
        network = POLICY.get().get("network") or {}
        require(isinstance(network, dict))
        proxy = network.get("dependency")
        if proxy is None:
            proxy = "@inherit" if approved_proxy("dependency", "SPK_TOOLCHAIN_HTTPS_PROXY") else "@direct"
        require(isinstance(proxy, str) and (proxy in ("@inherit", "@direct") or _IDENTIFIER.fullmatch(proxy)))
    # These requests share an official host even when the file group inherits metadata routes.
    ecosystem = None
    if origin == _NUGET:
        ecosystem = "nuget-files" if resource.startswith(_FLAT_CONTAINER + "/") else "nuget"
    return origin, source, proxy, ecosystem


def ordered(origin, base, resource=""):
    """Probe recovered routes in policy order. Keep cooling routes as a last resort."""
    choices = destinations(origin)
    if base is None and origin == _NUGET and resource.startswith(_FLAT_CONTAINER + "/"):
        # An explicit private base always wins. Other V3 requests use the original metadata group.
        choices = destinations(_NUGET + _FLAT_CONTAINER) or choices
    if base is not None:
        choices = [d for d in choices or () if d.base == base]
        require(choices)
    if not choices:
        return []
    # An inherited proxy can resolve to the same ID as a second explicitly selected route.
    unique = {}
    for choice in choices:
        unique.setdefault(_key(origin, choice, resource), choice)
    endpoints = _ACTIVE.get().endpoints
    now = _now()

    def priority(key):
        state = endpoints.get(key)
        return state.retry_at if state and state.retry_at > now else 0

    return [unique[key] for key in sorted(unique, key=priority)]


@contextmanager
def attempt(origin, target, resource):
    """Count transport attempts only. A missing file does not imply a failing endpoint."""
    policy = _ACTIVE.get()
    endpoint = policy.endpoints.setdefault(_key(origin, target, resource), Endpoint()) if policy else Endpoint()
    with endpoint.lock:
        endpoint.requests += 1
    started = _now()
    try:
        yield endpoint
    finally:
        with endpoint.lock:
            endpoint.elapsed += _now() - started


def note_retry(origin, previous, following, resource):
    """Record each transition once per lease, without exposing request paths, addresses or headers."""
    policy = _ACTIVE.get()
    old, new = _key(origin, previous, resource), _key(origin, following, resource)
    transition = old, new
    if not policy:
        return
    with policy.lock:
        if transition in policy.reported:
            return
        policy.reported.add(transition)
        record_build_output((f"[dependency-retry] {old[3] or origin} {old[1]} ({old[2]}) -> "
                             f"{new[1]} ({new[2]})\n").encode("ascii"))
