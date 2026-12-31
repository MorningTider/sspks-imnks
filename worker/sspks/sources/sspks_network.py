"""Immutable, content-addressed network authorizations shared by a platform and its local Worker."""
from __future__ import annotations

from contextlib import contextmanager
from contextvars import ContextVar
from dataclasses import dataclass
import hashlib
import ipaddress
import json
import os
from pathlib import Path
import re
import stat
from types import MappingProxyType

from sspks.runtime.sspks_core import DependencyArchiveError


_LIMIT = 64 * 1024
_ID = re.compile(r"[A-Za-z0-9_-]{1,64}")
_LABEL = re.compile(r"[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?")


class NetworkCatalogError(DependencyArchiveError):
    """Reject an unverifiable network snapshot before any project input or credentials are read."""


@dataclass(frozen=True, repr=False)
class NetworkCatalog:
    registries: frozenset[str]
    mirrors: MappingProxyType
    proxies: MappingProxyType
    by_route: MappingProxyType
    by_host: MappingProxyType


def _require(condition):
    if not condition:
        raise ValueError("Invalid network catalog")


def _unique(entries):
    result = dict(entries)
    _require(len(result) == len(entries))
    return result


def _hostname(host, *, public=True):
    labels = host.split(".")
    _require(len(host) <= 253 and all(_LABEL.fullmatch(label) for label in labels))
    if public:
        _require(len(labels) >= 2 and labels[-1][0].isalpha() and labels[-1] not in ("localhost", "local"))


def _port(port):
    _require(re.fullmatch("[1-9][0-9]{0,4}", port) and int(port) <= 65535)


def _proxy(url):
    match = re.fullmatch(r"http://(\[[a-f0-9:]+\]|[a-z0-9.-]+):([0-9]+)", url)
    _require(match)
    _port(match[2])
    if match[1].startswith("["):
        ipaddress.IPv6Address(match[1][1:-1])
    elif re.fullmatch("[0-9.]+", match[1]):
        ipaddress.IPv4Address(match[1])
    else:
        _hostname(match[1], public=False)


@contextmanager
def _catalog_directory():
    directory = Path(os.environ.get("SPK_NETWORK_CATALOG_DIR", ""))
    _require(directory.is_absolute() and ".." not in directory.parts)
    fd = os.open(directory, os.O_RDONLY | os.O_DIRECTORY | os.O_NOFOLLOW)
    try:
        state = os.fstat(fd)
        _require(state.st_uid == os.getuid() and stat.S_IMODE(state.st_mode) == 0o700)
        yield fd
    finally:
        os.close(fd)


def catalog_available():
    """Advertise directory support only when this Worker can open its private store."""
    try:
        with _catalog_directory():
            return True
    except (OSError, ValueError):
        return False


def read_snapshot(digest):
    """Load a bounded, private, content-addressed snapshot before validating its schema."""
    _require(re.fullmatch("[a-f0-9]{64}", digest))
    with _catalog_directory() as fd:
        handle = os.open(digest + ".json", os.O_RDONLY | os.O_NONBLOCK | os.O_NOFOLLOW, dir_fd=fd)
        with os.fdopen(handle, "rb") as source:
            info = os.fstat(handle)
            _require(stat.S_ISREG(info.st_mode) and stat.S_IMODE(info.st_mode) == 0o600 and info.st_nlink == 1
                     and info.st_uid == os.getuid() and 0 < info.st_size <= _LIMIT)
            data = source.read(_LIMIT + 1)
    _require(len(data) == info.st_size and hashlib.sha256(data).hexdigest() == digest)
    return json.loads(data.decode("utf-8"), object_pairs_hook=_unique)


def _parse(network):
    _require(network.keys() <= {"catalog", "git", "github", "dependency", "imageMirror"})
    data = read_snapshot(network["catalog"])
    _require(data.keys() == {"revision", "managed", "registries", "mirrors", "proxies"}
             and type(data["revision"]) is int and data["revision"] >= 1 and data["managed"] is True)
    for name in ("registries", "mirrors", "proxies"):
        _require(isinstance(data[name], list) and len(data[name]) <= 128)
    registries = frozenset(data["registries"])
    _require(registries and len(registries) == len(data["registries"]))
    for entry in registries:
        host, sep, port = entry.partition(":")
        _hostname(host)
        if sep:
            _port(port)

    mirrors, proxies, by_route, by_host = {}, {}, {}, {}
    for proxy in data["proxies"]:
        name = proxy["id"]
        _require(proxy.keys() == {"id", "url"} and _ID.fullmatch(name) and name not in proxies)
        _proxy(proxy["url"])
        proxies[name] = proxy["url"]
    for mirror in data["mirrors"]:
        name, host = mirror["id"], mirror["host"]
        _require(mirror.keys() <= {"id", "host", "cdnHost", "authHost", "fallbacks"}
                 and _ID.fullmatch(name) and name not in mirrors and host not in mirrors.values())
        _hostname(host)
        for key in ("authHost", "cdnHost"):
            if mirror.get(key) is not None:
                _hostname(mirror[key])
        mirrors[name] = host
    for mirror in data["mirrors"]:
        fallbacks = mirror["fallbacks"]
        _require(isinstance(fallbacks, list) and len(fallbacks) <= 8 and len(fallbacks) == len(set(fallbacks))
                 and mirror["id"] not in fallbacks and all(name in mirrors for name in fallbacks))
        by_route[mirror["id"]] = by_host[mirror["host"]] = tuple(mirrors[name] for name in fallbacks)
    for key in ("git", "github", "dependency"):
        _require(network.get(key) in (None, "@direct") or network[key] in proxies)
    _require(network.get("imageMirror") is None or network["imageMirror"] in mirrors)
    return NetworkCatalog(registries, MappingProxyType(mirrors), MappingProxyType(proxies),
                          MappingProxyType(by_route), MappingProxyType(by_host))


class LeasePolicy:
    """Keep private endpoints separate from the serializable policy; both follow copy_context."""

    def __init__(self):
        self._active = ContextVar("resource_policy", default=({}, None))

    def set(self, settings):
        try:
            routes = settings.get("network")
            _require(routes is None or isinstance(routes, dict))
            catalog = _parse(routes) if routes and "catalog" in routes else None
        except (OSError, AttributeError, KeyError, TypeError, ValueError, RecursionError):
            raise NetworkCatalogError("Worker network catalog unavailable or invalid.") from None
        return self._active.set((settings, catalog))

    def reset(self, token):
        self._active.reset(token)

    def get(self):
        return self._active.get()[0]

    @property
    def catalog(self):
        return self._active.get()[1]

    @contextmanager
    def bind(self, settings):
        token = self.set({} if settings is None else settings)
        try:
            yield
        finally:
            self.reset(token)
