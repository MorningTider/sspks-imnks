"""Stage digest-pinned public dependencies without running project code on the Worker."""
from __future__ import annotations

import base64
from contextlib import contextmanager
from concurrent.futures import ThreadPoolExecutor
from contextvars import ContextVar, copy_context
from threading import RLock, local
from dataclasses import dataclass
from datetime import datetime, timezone
import gzip
import hashlib
import http.client
import io
import ipaddress
import json
import os
from pathlib import Path, PurePosixPath
import re
import shutil
import ssl
import stat
import subprocess
import tarfile
import tempfile
import time
from urllib.parse import urlsplit
import xml.etree.ElementTree as ET
import zipfile
import zlib

from sspks.sources.sspks_cache import account, byte_limit, lease, managed, prune_kind, trust_scope, ttl
from sspks.runtime.sspks_core import COMMIT, DependencyArchiveError, require_active_attempt
from sspks.build import sspks_dependency_routes as routes
from sspks.build.sspks_dependency_routes import DependencyAccessError
from sspks.build.sspks_dependencies import dependency_log
from sspks.sources.sspks_images import BoundedTarReader
from sspks.build.sspks_composer import resolve_packages
from sspks.build.sspks_maven import MavenResolver, xml
from sspks.runtime.sspks_workspace import minimum_workspace_bytes
from sspks.sources.sspks_resources import Adapters, POLICY, SOURCE, resource_cache_root, approved_proxy, retry_transient


class DependencyFetchUnavailable(DependencyArchiveError):
    """A transient transport failure. Policy and integrity failures are not retryable."""


class DependencySpaceError(DependencyArchiveError):
    """The Worker needs additional free space before it may stage more files."""


class DependencyNotFound(DependencyArchiveError):
    """An explicit route lacks this file. Other files may be present."""


class MirrorMetadataError(DependencyArchiveError):
    """A public mirror cannot supply canonical metadata for this request."""


class DependencyIntegrityError(DependencyArchiveError):
    """A downloaded file does not match the trusted identity, size or digest."""


MiB = 1024 ** 2
MAX_LOCK = 12 * MiB
MAX_METADATA = 32 * MiB
# A full history with thousands of releases can exceed the ordinary JSON bound.
# Only the disk-backed, incremental pnpm index reader consumes this larger response.
PNPM_INDEX_FACTOR = 4
MAX_BLOB = 128 * MiB
MAX_TOTAL = 1024 * MiB
MAX_CACHE = 2048 * MiB
MAX_FILES = 4096
MAX_ENTRIES = 60000
NPM = "registry.npmjs.org"
WHEELS = "files.pythonhosted.org"
CENTRAL = "repo.maven.apache.org"
CENTRAL_MIRROR = "maven-central.storage-download.googleapis.com"
GO = "proxy.golang.org"
COMPOSER = "getcomposer.org"
PACKAGIST = "repo.packagist.org"
CODELOAD = "codeload.github.com"
GITHUB = "api.github.com"
PUBLIC = {NPM, WHEELS, CENTRAL, CENTRAL_MIRROR, GO, "pypi.org", "static.crates.io", "api.nuget.org",
          COMPOSER, PACKAGIST, CODELOAD, GITHUB}
NAME = r"[A-Za-z0-9_][A-Za-z0-9_.-]{0,179}"
NPM_NAME = rf"(?:@{NAME}/)?{NAME}"
VERSION = r"[0-9][a-zA-Z0-9.+_-]{0,119}"
GITHUB_REF = r"(?:[a-f0-9]{40}|v?[0-9]+[.][0-9]+[.][0-9]+(?:-[a-zA-Z0-9.-]+)?)"
HEX = re.compile("[a-f0-9]{64}")
WHEEL_PIN = re.compile(r"([a-zA-Z0-9](?:[a-zA-Z0-9._-]{0,178}[a-zA-Z0-9])?)==([0-9]+(?:\.[0-9]+)*(?:\.post[0-9]+)?)")
TEMPORARY_HTTP = (408, 429, 500, 502, 503, 504)


def check(ok, reason):
    if not ok:
        raise DependencyArchiveError(reason)


def remaining(deadline):
    require_active_attempt()
    seconds = deadline - time.monotonic()
    check(seconds > 0, "Automatic dependency preparation exceeded the step deadline.")
    return min(15, seconds)


def read_lock(workspace, tree, directory, name, environment, deadline):
    """Read only literal regular files from the pinned tree, never the mutable checkout."""
    path = str(PurePosixPath(directory) / name)
    env = {"PATH": environment["PATH"], "HOME": str(workspace), "GIT_CONFIG_NOSYSTEM": "1",
           "GIT_CONFIG_GLOBAL": "/dev/null", "GIT_LITERAL_PATHSPECS": "1", "GIT_NO_REPLACE_OBJECTS": "1"}

    def git(*args):
        return subprocess.check_output(["git", "-C", str(workspace), "-c", "protocol.allow=never", *args],
                                       stderr=subprocess.DEVNULL, env=env, timeout=remaining(deadline))

    item = git("ls-tree", "-z", "-l", tree, "--", path)
    if not item:
        return None
    head, _, actual = item.partition(b"\t")
    check(actual == path.encode() + b"\0" and head.startswith((b"100644 blob ", b"100755 blob ")),
          f"{name} must be a regular file in the pinned source tree.")
    _, _, oid, size = head.split()
    check(int(size) <= MAX_LOCK, f"{name} exceeds the lock file limit.")
    body = git("cat-file", "blob", oid.decode("ascii"))
    check(len(body) == int(size), "The locked source blob changed.")
    return body.decode("utf-8")


def toml(text):
    try:
        import tomllib
    except ImportError as error:
        raise DependencyArchiveError("TOML locks require Python 3.11 or newer on the Worker.") from error
    return tomllib.loads(text)


def integrity(value):
    match = re.fullmatch(r"(sha256|sha384|sha512)-([A-Za-z0-9+/]+={0,2})", value)
    check(match, "A dependency is missing a supported integrity digest.")
    algorithm, encoded = match.groups()
    raw = base64.b64decode(encoded, validate=True)
    check(len(raw) == hashlib.new(algorithm).digest_size, "Invalid dependency digest length.")
    return algorithm, raw.hex()


@dataclass(frozen=True)
class Blob:
    path: str
    origin: str
    resource: str
    digest: str
    algorithm: str = "sha256"
    size: int | None = None
    base: str | None = None


def public_path(origin, resource):
    if origin == GITHUB:
        check(re.fullmatch(rf"/repos/{NAME}/{NAME}/git/trees/[a-f0-9]{{40}}\?recursive=1", resource),
              "Only pinned public GitHub trees are supported.")
        return
    if origin == CODELOAD:
        check(re.fullmatch(rf"/{NAME}/{NAME}/(?:zip/{NAME}|legacy[.]tar[.]gz/{GITHUB_REF})", resource),
              "Invalid public GitHub archive reference.")
    if origin == PACKAGIST:
        check(re.fullmatch(rf"/p2/{NAME}/{NAME}[.]json", resource), "Invalid Packagist package path.")
    if origin == COMPOSER:
        check(re.fullmatch(r"/download/[0-9]+[.][0-9]+[.][0-9]+/composer[.]phar", resource),
              "Invalid Composer distribution path.")
    check(origin in PUBLIC and re.fullmatch(r"/[A-Za-z0-9!@+_./%-]{1,1000}", resource)
          and not any(p in ("", ".", "..") for p in resource[1:].replace("%2F", "/").split("/"))
          and "%" not in resource.replace("%2F", ""),
          "Only canonical public registry paths are supported.")


STREAMING_INDEX = ContextVar("streaming_pnpm_metadata", default=False)
CONNECTIONS = ContextVar("dependency_connections", default=None)
MISSING_ROUTES = ContextVar("dependency_missing_routes", default=None)


@contextmanager
def registry_connections():
    """Keep TLS connections only for this step and close them before invoking the build."""
    clients = {}
    token = CONNECTIONS.set(clients)
    try:
        yield
    finally:
        CONNECTIONS.reset(token)
        for client in clients.values():
            client.close()


def https_client(origin, deadline, *, kind="dependency", proxy=None):
    """Only the Worker's optional HTTP CONNECT proxy may relay end-to-end TLS."""
    address = approved_proxy(kind, "SPK_TOOLCHAIN_HTTPS_PROXY") if proxy is None else proxy
    options = {"timeout": remaining(deadline), "context": ssl.create_default_context()}
    if not address:
        return http.client.HTTPSConnection(origin, **options)
    message = "SPK_TOOLCHAIN_HTTPS_PROXY must be an HTTP proxy host and port without credentials."
    try:
        check(re.fullmatch(r"http://(?:[A-Za-z0-9.-]+|\[[0-9a-fA-F:]+\])(?::[0-9]{1,5})?/?", address), message)
        proxy = urlsplit(address)
        host, port = proxy.hostname, proxy.port
        check(host and len(host) <= 253 and port != 0, message)
        if ":" in host:
            ipaddress.IPv6Address(host)
        else:
            check(all(re.fullmatch("[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?", part)
                      for part in host.split(".")), message)
    except ValueError:
        raise DependencyArchiveError(message) from None
    client = http.client.HTTPSConnection(host, port or 80, **options)
    destination = urlsplit("https://" + origin)
    client.set_tunnel(destination.hostname, destination.port or 443)
    return client


def registry_download(origin, resource, deadline, limit, write, *, base=None):
    def acquire(target, site_deadline, last):
        if last:
            return _download(origin, resource, site_deadline, limit, write, target)
        with tempfile.SpooledTemporaryFile(max_size=MiB) as pending:
            received = _download(origin, resource, site_deadline, limit, pending.write, target)
            pending.seek(0)
            while chunk := pending.read(128 * 1024):
                remaining(deadline)
                write(chunk)
            return received

    return _try_routes(origin, resource, deadline, acquire, base=base)


def _try_routes(origin, resource, deadline, acquire, *, base=None, metadata=False):
    """Try each approved route once. A missing file is distinct from an unreachable source."""
    public_path(origin, resource)
    choices = routes.ordered(origin, base, resource)
    if metadata:
        check(base is None and routes.public_alternatives(origin), "Metadata recovery requires public routes.")
        choices = routes.metadata_choices(choices)
        check(choices, "No compatible metadata source remains in this lease.")
    if not choices:
        return acquire(None, deadline, True)
    missing = MISSING_ROUTES.get()
    if missing:
        choices = [target for target in choices if target not in missing]
        if not choices:
            raise DependencyNotFound(f"HTTP 404 from {origin}.")
    transient = None
    for index, target in enumerate(choices):
        last = index == len(choices) - 1
        try:
            remaining(deadline)
            # A stalled site must leave time for the remaining sites in this lease.
            now = time.monotonic()
            site_deadline = now + (deadline - now) / (len(choices) - index)
            return acquire(target, site_deadline, last)
        except (DependencyNotFound, DependencyFetchUnavailable, MirrorMetadataError) as error:
            if isinstance(error, MirrorMetadataError):
                if not metadata or not target.public_mirror:
                    raise
                routes.incompatible_metadata(origin, target, str(error))
            if isinstance(error, DependencyFetchUnavailable):
                transient = error
            elif missing is not None:
                missing.add(target)
            if last:
                # A 404 from a lagging mirror cannot rule out a release on the unreachable origin.
                raise transient or error
            routes.note_retry(origin, target, choices[index + 1], resource)


def _download(origin, resource, deadline, limit, write, target, *, review=None):
    with routes.attempt(origin, target, resource) as endpoint:
        try:
            received = _transfer(origin, resource, deadline, limit, write, target)
            result = review(received) if review else received
        except DependencyNotFound:
            endpoint.reachable(0)
            raise
        except DependencyFetchUnavailable:
            endpoint.unavailable()
            raise
        endpoint.reachable(received)
        return result


def _transfer_timeout(deadline):
    require_active_attempt()
    seconds = deadline - time.monotonic()
    if seconds <= 0:
        raise DependencyFetchUnavailable("Dependency source timed out.")
    return min(15, seconds)


def _go_storage_path(resource, location):
    """Bind the Go proxy's large-module object to that exact locked zip and bucket."""
    message = "Unexpected Go module storage location."
    module, _, archive = resource.removeprefix("/").partition("/@v/")
    check(module and archive.endswith(".zip") and "/" not in archive, message)
    suffix = module.replace("/", ":") + "-" + archive
    check(isinstance(location, str) and len(location) <= 8192 and re.fullmatch(
        r"https://storage[.]googleapis[.]com/proxy-golang-org-prod/[0-9a-f]{16,64}-"
        + re.escape(suffix) + r"[?][a-zA-Z0-9@._~%+=&/-]+", location), message)
    return location.removeprefix("https://storage.googleapis.com")


def _transfer(origin, resource, deadline, limit, write, target, *, go_storage=None):
    if go_storage is None:
        destination, path = target.address(resource) if target else (origin, resource)
        headers = target.headers() if target else {}
    else:
        destination, path = "storage.googleapis.com", _go_storage_path(resource, go_storage)
        headers = {}
    key = (destination, target)
    clients = CONNECTIONS.get()
    client = clients.pop(key, None) if clients is not None else None
    if client is None:
        client = https_client(destination, deadline, proxy=target.proxy_url() if target else None)
    metadata = ((origin == NPM and not resource.endswith(".tgz")) or
                (origin == "pypi.org" and resource.endswith("/json")) or
                (origin == "api.nuget.org" and resource.endswith(".json")))
    try:
        client.timeout = _transfer_timeout(deadline)
        if client.sock:
            client.sock.settimeout(client.timeout)
        client.request("GET", path, headers={"Accept-Encoding": "gzip" if metadata else "identity",
                                             "User-Agent": "SSPKS-Worker/1", **headers})
        with client.getresponse() as response:
            if (response.status == 302 and origin == destination == GO and resource.endswith(".zip")
                    and (not target or target.official) and not headers):
                # A separate client retains only the approved transport. The
                # downloaded bytes still pass the normal go.sum h1 check.
                return _transfer(origin, resource, deadline, limit, write, target,
                                 go_storage=response.getheader("Location", ""))
            if response.status == 404:
                raise DependencyNotFound(f"HTTP 404 from {origin}.")
            if response.status in (401, 403, 407):
                raise DependencyAccessError(f"Dependency authorization rejected by {origin} (HTTP {response.status}).")
            if response.status in TEMPORARY_HTTP:
                raise DependencyFetchUnavailable(f"Temporary HTTP {response.status} from {origin}.")
            encoding = response.getheader("Content-Encoding", "identity")
            check(response.status == 200 and (encoding == "identity" or (metadata and encoding == "gzip")),
                  f"Public registry {origin} rejected a pinned file (HTTP {response.status}). Redirects are blocked.")
            decoder = zlib.decompressobj(16 + zlib.MAX_WBITS) if encoding == "gzip" else None
            expanded = 0
            streaming = origin == NPM and metadata and STREAMING_INDEX.get()
            expanded_limit = MAX_METADATA * (PNPM_INDEX_FACTOR if streaming else 1)
            length = response.getheader("Content-Length")
            if length is not None:
                check(length.isdecimal() and 0 < int(length) <= limit, "Dependency size exceeds the limit.")
            received = 0
            while True:
                timeout = _transfer_timeout(deadline)
                if client.sock:
                    client.sock.settimeout(timeout)
                chunk = response.read1(min(128 * 1024, limit - received + 1))
                if not chunk:
                    break
                received += len(chunk)
                check(received <= limit, "Dependency size exceeds the limit.")
                try:
                    if not decoder:
                        write(chunk)
                        continue
                    while chunk:
                        segment = decoder.decompress(chunk, min(256 * 1024, expanded_limit - expanded + 1))
                        expanded += len(segment)
                        check(expanded <= expanded_limit and not decoder.unused_data,
                              "Oversized or invalid registry metadata.")
                        write(segment)
                        chunk = decoder.unconsumed_tail
                except OSError as error:
                    raise DependencyArchiveError("Cannot write the temporary dependency file.") from error
            if not received or (length and received != int(length)) or (decoder and not decoder.eof):
                raise DependencyFetchUnavailable(f"Incomplete response from {origin}.")
        if clients is not None and client.sock:
            clients[key] = client
        return received
    except (ssl.SSLEOFError, ssl.SSLZeroReturnError) as error:
        # The peer closed before a complete response. Retry with a new,
        # fully verified connection and an empty destination.
        raise DependencyFetchUnavailable(f"TLS connection interrupted for {origin}.") from error
    except ssl.SSLCertVerificationError as error:
        raise DependencyAccessError(f"Certificate verification failed for {origin}.") from error
    except ssl.SSLError as error:
        raise DependencyAccessError(f"TLS negotiation failed for {origin}.") from error
    except (OSError, http.client.IncompleteRead) as error:
        tunnel = re.match(r"Tunnel connection failed: ([0-9]{3})\b", str(error))
        if isinstance(error, PermissionError) or (tunnel and int(tunnel[1]) not in TEMPORARY_HTTP):
            raise DependencyAccessError(f"Dependency connection rejected for {origin}.") from None
        raise DependencyFetchUnavailable(f"Cannot reach public registry {origin}.") from error
    except http.client.HTTPException as error:
        raise DependencyArchiveError(f"Invalid HTTP response from {origin}.") from error
    finally:
        if clients is None or key not in clients:
            client.close()


REGISTRIES = Adapters({"registry-https": registry_download})


def fetch(origin, resource, deadline, limit, write, *, base=None):
    return REGISTRIES.acquire("registry-https", origin, resource, deadline, limit, write, base=base)


class Stage:
    """Verify each dependency under its cache lease before staging an independent copy."""

    def __init__(self, directory, cache, deadline, namespace="tools", *, shared=False, log=None, composer_tree=None):
        self.composer_tree = composer_tree
        self.directory = directory
        self.log = log or (lambda message: None)
        # Keep transient files outside the mount even when the operator disables reuse.
        policy = POLICY.get()
        reuse = policy.get("cacheEnabled", True) and not (SOURCE.get() or {}).get("replay")
        self.shared = shared and reuse
        self.cache = cache if reuse else directory.parent / "transient-dependencies"
        self.cache_limit = min(MAX_CACHE, policy.get("cacheMaxMiB", MAX_CACHE // MiB) * MiB)
        if self.shared:
            self.cache_limit = byte_limit(self.cache_limit)
        self.deadline = deadline
        self.namespace = namespace + routes.cache_scope()
        self.platform = "linux/amd64"
        self.left = MAX_TOTAL
        self.entries = MAX_ENTRIES
        self.space_checked = False
        self.metadata_left = 4 * MAX_TOTAL
        self.hits = 0
        self.pnpm_metadata_hits = 0
        self.lock = RLock()
        self.plan = {}
        self.generated = {}
        self.ready = set()
        self._maven_writes = {}
        self.versions = {}
        self.cache.mkdir(mode=0o700, exist_ok=True)
        info = self.cache.lstat()
        check(stat.S_ISDIR(info.st_mode) and info.st_uid == os.getuid() and not info.st_mode & 0o077,
              "Use a private Worker dependency cache.")
        self.prune()

    def prune(self):
        if self.shared:
            prune_kind(self.cache, self.cache_limit, MAX_ENTRIES)
            return
        size = 0
        files = []
        for entry in self.cache.iterdir():
            remaining(self.deadline)
            info = entry.lstat()
            check(stat.S_ISREG(info.st_mode) and info.st_nlink == 1 and HEX.fullmatch(entry.name),
                  "Unsafe Worker dependency cache entry.")
            files.append((info.st_mtime, entry, info.st_size))
        for index, (_, entry, length) in enumerate(sorted(files, reverse=True)):
            if size + length > self.cache_limit or index >= MAX_ENTRIES:
                entry.unlink()
            else:
                size += length

    def add(self, blob):
        public_path(blob.origin, blob.resource)
        path = PurePosixPath(blob.path)
        check(not path.is_absolute() and ".." not in path.parts and str(path) == blob.path,
              "Invalid dependency destination.")
        check(blob.size is None or (type(blob.size) is int and 0 < blob.size <= MAX_BLOB),
              "Invalid locked dependency size.")
        check(self.plan.setdefault(blob.path, blob) == blob, "Conflicting files in dependency lock.")
        check(len(self.plan) <= MAX_FILES, "Too many locked dependency files.")

    def budget(self):
        with self.lock:
            return self._available()

    def _available(self):
        remaining(self.deadline)
        free = shutil.disk_usage(self.directory).free - minimum_workspace_bytes()
        if self.left <= 0:
            raise DependencyArchiveError("Dependency size exceeds the step budget.")
        if free <= 0 and self.shared and not self.space_checked:
            # Reuse the normal retirement policy and locks, never evict a live entry or widen the budget.
            self.space_checked = True
            self.prune()
            remaining(self.deadline)
            free = shutil.disk_usage(self.directory).free - minimum_workspace_bytes()
            self.log("[dependency-repair] cache policy reapplied; disk reserve " +
                     ("restored." if free > 0 else "still insufficient."))
        if free <= 0:
            raise DependencySpaceError("Insufficient free space for dependency staging.")
        return min(self.left, free)

    def retry_file(self, action):
        # A 404 excludes that route only for this file, not for later packages or leases.
        token = MISSING_ROUTES.set(set())
        try:
            return retry_transient(action, self.deadline, self.log, DependencyFetchUnavailable)
        finally:
            MISSING_ROUTES.reset(token)

    def download(self, host, path, limit, stream, *, base=None):
        """Reset the destination on every transient retry, without restarting the dependency plan."""
        def attempt():
            stream.seek(0)
            stream.truncate(0)
            return fetch(host, path, self.deadline, min(self.budget(), limit), stream.write, base=base)

        return self.retry_file(attempt)

    def reviewed_metadata(self, path, read):
        """Charge every response, including rejected mirrors, before accepting its contents."""
        def review(stream, size, target):
            with self.lock:
                self.left -= size
                self.metadata_left -= stream.tell()
                check(self.metadata_left >= 0 and self.left >= 0, "Registry metadata exceeds budget.")
            remaining(self.deadline)
            stream.seek(0)
            return read(stream, target)

        def acquire(target, site_deadline, last):
            with self.lock:
                check(self.metadata_left > 0, "Registry metadata exceeds budget.")
                limit = min(self._available(), MAX_LOCK)
            with tempfile.SpooledTemporaryFile(max_size=MiB, dir=self.directory) as pending:
                return _download(NPM, path, site_deadline, limit, pending.write, target,
                                 review=lambda size: review(pending, size, target))

        return self.retry_file(lambda: _try_routes(NPM, path, self.deadline, acquire, metadata=True))

    def metadata(self, host, path, *, base=None, inspect=None):
        if inspect and base is None and host == NPM and routes.public_alternatives(host):
            def read(stream, target):
                doc = json.load(stream)
                if target.public_mirror:
                    inspect(doc, target)
                return doc

            return self.reviewed_metadata(path, read)
        with io.BytesIO() as stream:
            received = self.download(host, path, MAX_LOCK, stream, base=base)
            data = stream.getvalue()
        self.left -= received or len(data)
        self.metadata_left -= len(data)
        check(self.metadata_left >= 0, "Registry metadata exceeds decompression budget.")
        return json.loads(data)

    def pnpm_metadata(self, name, selected):
        from sspks.build.sspks_npm import selected_releases, inspect_index

        if isinstance(selected, dict) and routes.public_alternatives(NPM):
            def read(stream, target):
                with io.TextIOWrapper(stream, encoding="utf-8") as text:
                    data = selected_releases(text, selected, name=name)
                inspect_index(data, name, selected, target)
                return data

            token = STREAMING_INDEX.set(True)
            try:
                return self.reviewed_metadata("/" + name.replace("/", "%2F"), read)
            finally:
                STREAMING_INDEX.reset(token)
        with tempfile.TemporaryFile(dir=self.directory) as stream:
            token = STREAMING_INDEX.set(True)
            try:
                received = self.download(NPM, "/" + name.replace("/", "%2F"), MAX_LOCK, stream)
            finally:
                STREAMING_INDEX.reset(token)
            with self.lock:
                self.left -= received or stream.tell()
                self.metadata_left -= stream.tell()
                check(self.metadata_left >= 0 and self.left >= 0, "Registry metadata exceeds budget.")
            stream.seek(0)
            with io.TextIOWrapper(stream, encoding="utf-8") as text:
                return selected_releases(text, selected)

    def pnpm_cache_scope(self):
        """Bind public metadata to the same project, toolchain and routes as the archives."""
        if not self.shared or not self.cache_limit:
            return None
        targets = routes.destinations(NPM) or ()
        if any(t.credential or not (t.official or t.public_mirror) for t in targets):
            return None  # Private coordinates require a live registry authorization.
        proxies = [t.proxy_url() for t in targets] or [approved_proxy("dependency", "SPK_TOOLCHAIN_HTTPS_PROXY")]
        material = json.dumps(["pnpm-metadata-v1", self.namespace, self.platform, proxies])
        return hashlib.sha256(material.encode()).hexdigest(), min(86400, ttl())

    @staticmethod
    def _pnpm_dates_valid(dates, pins, checked):
        if not isinstance(dates, dict) or dates.keys() != pins.keys():
            return False
        for date in dates.values():
            if not isinstance(date, str) or not re.fullmatch(
                    r"[0-9]{4}-[0-9]{2}-[0-9]{2}T[0-9]{2}:[0-9]{2}:[0-9]{2}(?:[.][0-9]{1,9})?Z", date):
                return False
            try:
                stamp = datetime.fromisoformat(date[:19]).replace(tzinfo=timezone.utc)
            except ValueError:
                return False
            if stamp.timestamp() + float("0" + date[19:-1]) > checked:
                return False
        return True

    def _pnpm_cached_dates(self, entry, pins, lifetime):
        try:
            info = entry.lstat()
        except FileNotFoundError:
            return None
        check(stat.S_ISREG(info.st_mode) and info.st_nlink == 1 and info.st_uid == os.getuid()
              and not info.st_mode & 0o077, "Unsafe pnpm metadata cache entry.")
        now = time.time()
        limit = min(MAX_LOCK, self.cache_limit, 192 + sum(len(v) + len(sri) + 64 for v, sri in pins.items()))
        if info.st_size <= limit and 0 <= now - info.st_mtime < lifetime:
            with self.lock:
                check(info.st_size <= min(self._available(), self.metadata_left), "Registry metadata exceeds budget.")
                self.left -= info.st_size
                self.metadata_left -= info.st_size
            fd = os.open(entry, os.O_RDONLY | os.O_NOFOLLOW | os.O_NONBLOCK)
            with os.fdopen(fd, "rb") as stream:
                check(os.path.samestat(info, os.fstat(fd)), "pnpm metadata changed while opening.")
                checksum, _, raw = stream.read(info.st_size + 1).partition(b"\n")
            if checksum == hashlib.sha256(entry.name.encode() + raw).hexdigest().encode():
                try:
                    record = json.loads(raw)
                except (ValueError, RecursionError):
                    record = None
                if isinstance(record, dict) and record.keys() == {"checked", "integrity", "time"}:
                    checked = record["checked"]
                    # A hit must never extend the registry's original verification time.
                    if (type(checked) in (int, float) and now - lifetime < checked <= now
                            and record["integrity"] == pins and self._pnpm_dates_valid(record["time"], pins, checked)):
                        return record["time"]
        entry.unlink()
        account(removed=info.st_size)
        return None

    def pnpm_dates(self, name, selected, scope):
        """Only publication dates for the exact locked releases can be reused. Never persist an index or its URLs."""
        pins = {version: value[0] for version, value in selected.items()}

        def acquire():
            metadata = self.pnpm_metadata(name, selected)
            checked = time.time()
            releases = metadata.get("versions", {})
            dates = metadata.get("time")
            check(releases.keys() == pins.keys()
                  and all(releases[v]["dist"]["integrity"] == sri for v, sri in pins.items())
                  and self._pnpm_dates_valid(dates, pins, checked),
                  "pnpm registry metadata does not match the lock.")
            return dates, checked

        if scope is None:
            return acquire()[0]
        namespace, lifetime = scope
        key = hashlib.sha256(json.dumps([namespace, name, pins], sort_keys=True).encode()).hexdigest()
        entry = self.cache / key
        with lease(entry, self.deadline):
            remaining(self.deadline)
            dates = self._pnpm_cached_dates(entry, pins, lifetime)
            if dates is not None:
                with self.lock:
                    self.pnpm_metadata_hits += 1
                account(hits=1)
                return dates
            account(misses=1)
            dates, checked = acquire()
            raw = json.dumps({"checked": checked, "time": dates, "integrity": pins}, separators=(",", ":")).encode()
            if len(raw) + 65 <= min(MAX_LOCK, self.cache_limit, self.budget()):
                checksum = hashlib.sha256(key.encode() + raw).hexdigest().encode()
                pending = entry.with_suffix(".stage")
                pending.unlink(missing_ok=True)
                try:
                    fd = os.open(pending, os.O_WRONLY | os.O_CREAT | os.O_EXCL | os.O_NOFOLLOW, 0o600)
                    with os.fdopen(fd, "wb") as stream:
                        stream.write(checksum + b"\n" + raw)
                    pending.replace(entry)
                finally:
                    pending.unlink(missing_ok=True)
            return dates

    def maven_file(self, path):
        """Verify an immutable release against two public origins when no project checksum exists."""
        remaining(self.deadline)
        if path in self.ready:
            return self.directory / path
        check(re.fullmatch(rf"(?:{NAME}/){{3,}}{NAME}\.(?:jar|pom|aar)", path), "Invalid Maven Central path.")
        resource = "/maven2/" + path
        limit = 4 * MiB if path.endswith(".pom") else MAX_BLOB

        def independent_digest():
            digest = hashlib.sha256()

            def compare(chunk):
                digest.update(chunk)
                with self.lock:
                    self.left -= len(chunk)
                    check(self.left >= 0, "Maven metadata and downloads exceed the step budget.")

            fetch(CENTRAL_MIRROR, resource, self.deadline, min(limit, self.budget()), compare)
            return digest.hexdigest()

        expected = self.retry_file(independent_digest)
        blob = Blob(path, CENTRAL, resource, expected)
        with self.lock:
            self.add(blob)
            # Identical bytes may be requested under two distinct Maven coordinates.
            # Protect the local digest cache as well as the managed lease path.
            writer = self._maven_writes.setdefault(expected, RLock())
        with writer:
            self.materialize(blob)
        with self.lock:
            self.ready.add(path)
            if len(self.ready) % 100 == 0:
                self.log(f"Verified {len(self.ready)} Central paths against both origins so far.")
        return self.directory / path

    def checksum(self, path, blob):
        if blob.algorithm.startswith("go-"):
            actual = go_hash(path, blob, self)
        else:
            checksum = hashlib.new(blob.algorithm)
            with path.open("rb") as source:
                while chunk := source.read(256 * 1024):
                    remaining(self.deadline)
                    checksum.update(chunk)
            actual = checksum.hexdigest()
        if actual != blob.digest:
            return False
        if blob.size is not None and path.stat().st_size != blob.size:
            raise DependencyIntegrityError(f"Dependency size differs from lock for {blob.origin}.")
        return True

    def materialize(self, blob):
        key = hashlib.sha256(f"{self.namespace}:{blob.algorithm}:{blob.digest}".encode("utf-8")).hexdigest()
        entry = self.cache / key
        if not self.shared:
            return self._stage_blob(blob, entry)
        with lease(entry, self.deadline):
            self._stage_blob(blob, entry)

    def _stage_blob(self, blob, entry):
        limit = min(MAX_BLOB, self.budget())
        if entry.exists() or entry.is_symlink():
            # A digest match with a conflicting locked size must remain terminal.
            # Recheck even an oversized entry if its replacement would fit and no decompression is needed.
            info = entry.lstat()
            check(stat.S_ISREG(info.st_mode) and info.st_nlink == 1 and info.st_uid == os.getuid(),
                  "Unsafe Worker dependency cache entry.")
            can_repair = (blob.size is not None and blob.size <= limit and info.st_size <= MAX_BLOB
                          and not blob.algorithm.startswith("go-"))
            check(info.st_size <= limit or can_repair, "Cached dependency exceeds the step budget.")
            try:
                invalid = not self.checksum(entry, blob)
            except (zipfile.BadZipFile, zlib.error):
                # A corrupt cached Go module may be downloaded again. Never retry a bad response.
                invalid = True
            if invalid:
                remaining(self.deadline)
                entry.unlink()
                if self.shared:
                    account(removed=info.st_size)
                self.log("[dependency-repair] invalid cache entry removed; rechecking locked download.")
            else:
                with self.lock:
                    self.hits += 1
                os.utime(entry)
        if self.shared:
            if entry.exists():
                account(hits=1)
            else:
                account(misses=1)
        if not entry.exists():
            # The temporary file stays in the attempt, so interrupted fetches never become cache hits.
            with tempfile.TemporaryDirectory(dir=self.directory) as attempt:
                temporary = Path(attempt) / "download"
                with temporary.open("xb") as stream:
                    self.download(blob.origin, blob.resource, limit, stream, base=blob.base)
                try:
                    valid = self.checksum(temporary, blob)
                except (zipfile.BadZipFile, zlib.error) as error:
                    raise DependencyIntegrityError(f"Invalid dependency archive from {blob.origin}.") from error
                if not valid:
                    raise DependencyIntegrityError(f"Dependency checksum mismatch from {blob.origin}.")
                if temporary.stat().st_dev != self.cache.stat().st_dev:
                    pending = entry.with_suffix(".stage")
                    pending.unlink(missing_ok=True)
                    with temporary.open("rb") as source, pending.open("xb") as target:
                        shutil.copyfileobj(source, target)
                    temporary = pending
                temporary.replace(entry)
        size = entry.stat().st_size
        with self.lock:
            check(0 < size <= self.budget(), "Dependency is empty or exceeds available disk.")
            self.left -= size
        if blob.path.endswith(".crate"):
            vendor_crate(entry, blob, self)
            return
        dest = self.directory / blob.path
        dest.parent.mkdir(parents=True, exist_ok=True)
        with entry.open("rb") as source, dest.open("xb") as target:
            while block := source.read(256 * 1024):
                remaining(self.deadline)
                target.write(block)

    def registry_batches(self, items, action, parallel):
        """Run bounded waves in request order. One connection pool per isolated context."""
        lanes = [copy_context() for _ in range(4)]
        for lane in lanes:
            lane.run(CONNECTIONS.set, {})
        results = []
        try:
            with ThreadPoolExecutor(max_workers=len(lanes), thread_name_prefix="spk-pinned") as workers:
                for offset in range(0, len(items), len(lanes)):
                    wave = items[offset:offset + len(lanes)]
                    if not parallel(wave):
                        results.extend(action(item) for item in wave)
                        continue
                    pending = [workers.submit(lane.run, action, item) for lane, item in zip(lanes, wave)]
                    results.extend(future.result() for future in pending)
        finally:
            for lane in lanes:
                for client in lane.get(CONNECTIONS).values():
                    client.close()
        return results

    def locked_downloads(self, blobs):
        def parallel(wave):
            # Reserve for both temporary and staged copies. Do not race two copies of one digest.
            free = shutil.disk_usage(self.directory).free - minimum_workspace_bytes()
            return (len(set(b.digest for b in wave)) == len(wave)
                    and self.budget() >= MAX_BLOB * len(wave) and free >= 2 * MAX_BLOB * len(wave))

        self.registry_batches(blobs, self.materialize, parallel)

    def finish(self, tool):
        pending = [b for b in self.plan.values() if b.path not in self.ready]
        if tool in ("npm", "pnpm", "yarn") and len(pending) >= 16:
            self.locked_downloads(pending)
        else:
            for blob in pending:
                remaining(self.deadline)
                self.materialize(blob)
        if tool == "cmake":
            for blob in self.plan.values():
                path = self.directory / blob.path
                if blob.path.endswith(".whl"):
                    root = self.directory / "cmake"
                    unpack_zip(self, path, root, cmake=True)
                    check((root / "bin/cmake").is_file(), "CMake binary is missing from the wheel.")
                else:
                    unpack_zip(self, path, path.with_suffix(""))
                path.unlink()
        if tool == "composer":
            (self.directory / "tools/composer").chmod(0o755)
        if self.ready:
            self.generated[".sspks-central.sha256"] = "".join(
                f"{self.plan[path].digest}  {path}\n" for path in sorted(self.ready))
        for path, text in self.generated.items():
            body = text.encode("utf-8")
            check(len(body) <= self.budget(), "Generated dependency metadata exceeds the limit.")
            self.left -= len(body)
            output = self.directory / path
            output.parent.mkdir(parents=True, exist_ok=True)
            with output.open("xb") as stream:
                stream.write(body)
        (self.directory / ".sspks-auto-v1").write_text(tool + "\n", encoding="ascii")
        self.prune()


def npm_tarball(url, *, yarn=False):
    parsed = urlsplit(url)
    hosts = {NPM, "registry.yarnpkg.com"} if yarn else {NPM}
    path = parsed.path
    if parsed.netloc not in hosts:
        # Never leak coordinates from a nonpublic lock URL to a fallback host or a different tenant.
        bases = {target.base for target in routes.destinations(NPM) or ()}
        check(len(bases) == 1, "Nonpublic npm lock URLs require a single approved registry base.")
        base = urlsplit(bases.pop())
        check(base.netloc == parsed.netloc and path.startswith(base.path + "/"),
              "The npm lock URL does not match the selected registry.")
        path = path[len(base.path):]
    match = re.fullmatch(rf"/({NPM_NAME})/-/({NAME}\.tgz)", path)
    check(parsed.scheme == "https" and not parsed.query and match
          and (not parsed.fragment or (yarn and re.fullmatch("[a-f0-9]{40}", parsed.fragment))),
          "Only canonical HTTPS tarballs from approved npm registries are allowed.")
    return path, match[1], match[2]


def npm_lock(stage, text):
    lock = json.loads(text)
    check(lock.get("lockfileVersion") in (2, 3) and isinstance(lock.get("packages"), dict)
          and isinstance(lock["packages"].get(""), dict), "Use npm package-lock.json v2 or v3.")
    for key, item in lock["packages"].items():
        if "node_modules/" not in key or item.get("link") or item.get("inBundle"):
            continue
        check(isinstance(item.get("resolved"), str) and item["resolved"],
              "npm lock omits resolved. Regenerate with registry URLs or supply an offline archive.")
        check(isinstance(item.get("integrity"), str) and item["integrity"],
              "npm lock omits integrity. Supply an HTTPS tarball with SHA-256, SHA-384 or SHA-512 integrity.")
        algorithm, digest = integrity(item["integrity"])
        github = re.fullmatch(rf"https://github[.]com/({NAME}/{NAME})/tarball/({GITHUB_REF})", item["resolved"])
        if github:
            # Use the archive route directly. Never forward registry credentials or follow a URL redirect.
            origin, path = CODELOAD, f"/{github[1]}/legacy.tar.gz/{github[2]}"
        else:
            origin = NPM
            path, _, _ = npm_tarball(item["resolved"])
        cache = f"_cacache/content-v2/{algorithm}/{digest[:2]}/{digest[2:4]}/{digest[4:]}"
        stage.add(Blob(cache, origin, path, digest, algorithm))


def yarn_lock(stage, text):
    check("# yarn lockfile v1" in text, "Use a Yarn Classic v1 lock with strong integrity fields.")
    package = None
    for line in text.splitlines() + ["end:"]:
        if not line.strip() or line.startswith("#"):
            continue
        if not line[0].isspace():
            if package is not None:
                path, name, filename = npm_tarball(package["resolved"], yarn=True)
                algorithm, digest = integrity(package["integrity"])
                scope = name.split("/")[0] + "-" if "/" in name else ""
                stage.add(Blob("mirror/" + scope + filename, NPM, path, digest, algorithm))
            package = {}
        elif line.startswith(("  resolved ", "  integrity ")):
            key, value = line.strip().split(" ", 1)
            package[key] = value.strip('"')


def pnpm_resolution(lines, index):
    """Accept a single integrity field, including a formatter's wrapped YAML flow map."""
    parts = [lines[index].split(":", 1)[1].strip()]
    for offset in range(index + 1, len(lines)):
        continuation = lines[offset]
        if not continuation.strip() or continuation.lstrip().startswith("#"):
            continue
        if not continuation.startswith(("     ", "    \t")):
            break
        check(continuation.startswith("      "), "Unsupported pnpm resolution indentation.")
        check(len(parts) < 4, "Unsupported pnpm resolution. Supply an offline archive.")
        parts.append(continuation.strip())
    # Match the entire mapping. Never ignore a second field, especially a custom tarball.
    value = " ".join(parts).strip()
    if value.startswith("{") and value.endswith("}"):
        value = value[1:-1].strip().removesuffix(",").strip()
    else:
        check(len(parts) == 2 and not parts[0], "Expected a single pnpm integrity declaration.")
    field = re.fullmatch(r"integrity: +([^, }]+)", value)
    check(field, "Only standard pnpm tarballs with integrity are supported.")
    integrity(field[1])
    return field[1]


def pnpm_packages(text):
    """Read pnpm 6.0 and 9.0 lock formats without evaluating YAML tags or project code."""
    parsed = {}
    check(text.strip() and "lockfileVersion:" in text, "Missing pnpm lock version.")
    for document in re.split(r"^---[ \t]*\r?$", text, flags=re.M):
        if not document.strip():
            continue
        versions = re.findall(r"^lockfileVersion:(.*)$", document, re.M)
        version = len(versions) == 1 and re.fullmatch(r""" (['"]?)([69]\.0)\1\r?""", versions[0])
        check(version, "Use a canonical pnpm 6.0 or 9.0 lock.")
        # v6 stores peer sets on the package key. They select the dependency graph,
        # not another tarball. Require a complete resolution on every variant.
        coordinate = rf"({NPM_NAME})@({VERSION})"
        if version[2] == "6.0":
            coordinate = rf"/{coordinate}(?:\({NPM_NAME}@{VERSION}\))*"
        key_pattern = re.compile(rf"""  (['"]?){coordinate}\1:""")
        current = None
        resolved = False
        packages = False
        seen = False
        lines = document.splitlines()
        for index, line in enumerate(lines):
            if not line.strip() or line.lstrip().startswith("#"):
                continue
            if not line.startswith(" "):
                check(current is None or resolved, "Missing pnpm resolution.")
                current = None
                packages = line.startswith("packages:")
                if packages:
                    check(not seen and line.strip() in ("packages:", "packages: {}"), "Unexpected pnpm package map.")
                    seen = True
                continue
            if not packages:
                continue
            if not line.startswith("    "):
                check(current is None or resolved, "Missing pnpm resolution.")
                key = key_pattern.fullmatch(line)
                check(key, "Unsupported pnpm package key. Use an offline archive for custom sources.")
                current = parsed.setdefault((key[2], key[3]), {})
                resolved = False
                check(len(parsed) <= MAX_FILES, "Too many locked pnpm packages.")
                continue
            if line.startswith("    resolution:"):
                check(current is not None and not resolved, "Missing package or duplicate pnpm resolution.")
                resolved = True
                digest = pnpm_resolution(lines, index)
                check(current.setdefault("integrity", digest) == digest, "Conflicting pnpm package digests.")
            if line.startswith(("    os:", "    cpu:")):
                value = re.fullmatch(r"    (os|cpu): \[([a-zA-Z0-9_, !'\"-]+)\]", line)
                check(current is not None and value, "Unsupported pnpm platform list.")
                options = {part.strip(" '\"") for part in value[2].split(",")}
                check(current.setdefault(value[1], options) == options, "Conflicting pnpm platform requirements.")
        check(current is None or resolved, "Missing pnpm resolution.")
        check(seen or ("resolution:" not in document and "dependencies:" not in document), "Missing pnpm package map.")
    check(all("integrity" in data for data in parsed.values()), "Every pnpm package needs a public integrity digest.")
    return parsed


def pnpm_lock(stage, text):
    versions = {}
    cpu = {"linux/amd64": "x64", "linux/arm64": "arm64"}[stage.platform]
    for (name, version), data in pnpm_packages(text).items():
        def matches(key, actual):
            options = data.get(key, set())
            allowed = {v for v in options if not v.startswith("!")}
            return "!" + actual not in options and (not allowed or actual in allowed or "any" in allowed)

        sri = data["integrity"]
        algorithm, digest = integrity(sri)
        resource = f"/{name}/-/{name.split('/')[-1]}-{version}.tgz"
        # pnpm checks release ages across the entire lock, even for optional packages
        # from other platforms. Only materialize archives installable on this target.
        if matches("os", "linux") and matches("cpu", cpu):
            stage.add(Blob("registry" + resource, NPM, resource, digest, algorithm))
        versions.setdefault(name, {})[version] = (sri, resource)
    # Newer pnpm checks release age even with a frozen lock. Verify registry integrity first,
    # then publish only the selected versions and timestamps on the isolated loopback mirror.
    scope = stage.pnpm_cache_scope() if versions else None

    def document(name):
        selected = versions[name]
        dates = stage.pnpm_dates(name, selected, scope)
        doc = {"name": name, "versions": {}, "time": dates, "dist-tags": {}}
        for version, (sri, path) in selected.items():
            doc["versions"][version] = {"name": name, "version": version, "dist": {"integrity": sri, "tarball": path}}
        return doc

    def parallel(wave):
        expanded = MAX_METADATA * PNPM_INDEX_FACTOR * len(wave)
        free = shutil.disk_usage(stage.directory).free - minimum_workspace_bytes()
        return stage.budget() >= MAX_LOCK * len(wave) and stage.metadata_left >= expanded and free >= 2 * expanded

    packages = dict(zip(versions, stage.registry_batches(list(versions), document, parallel)))
    if packages:
        stage.generated["registry.json"] = json.dumps(packages, separators=(",", ":"))
        if scope is not None:
            stage.log(f"pnpm registry metadata: {stage.pnpm_metadata_hits} cache hits for {len(packages)} packages.")


def wheel_blob(stage, name, version, url, checksum, size, arch):
    resource, base = routes.reference(WHEELS, url)
    match = re.fullmatch(r"/packages/[A-Fa-f0-9]{2}/[A-Fa-f0-9]{2}/[A-Fa-f0-9]{60}/([a-zA-Z0-9_+.\-]+\.whl)", resource)
    check(match and HEX.fullmatch(checksum), "Use SHA-256 pinned PyPI wheel files only.")
    filename = match[1]
    parts = filename[:-4].split("-")
    check(len(parts) in (5, 6) and re.sub("[-_.]+", "-", parts[0].lower()) == re.sub("[-_.]+", "-", name.lower())
          and parts[1] == version, "Wheel name or version differs from lock.")
    if not any(p == "any" or (p.startswith(("linux_", "manylinux", "musllinux")) and p.endswith("_" + arch))
               for p in parts[-1].split(".")):
        return None
    target = stage.versions.get("python", "").split(".")
    minor = int(target[1]) if len(target) >= 2 and target[0] == "3" else None

    def compatible(tag):
        if tag == "py3":
            return True
        match = re.fullmatch(r"(py|cp)3(\d{1,2})", tag)
        return match and (minor is None or int(match[2]) == minor or
                          (int(match[2]) <= minor and (match[1] == "py" or parts[-2] == "abi3")))

    if minor is not None and not {"none", "abi3", f"cp3{minor}"}.intersection(parts[-2].split(".")):
        return None
    if not any(compatible(p) for p in parts[-3].split(".")):
        return None
    return Blob(filename, WHEELS, resource, checksum, size=size, base=base)


def wheel(stage, name, version, url, checksum, size, arch):
    blob = wheel_blob(stage, name, version, url, checksum, size, arch)
    if blob is None:
        return False
    stage.add(blob)
    return True


def python_lock(stage, filename, text, arch):
    if filename == "uv.lock":
        doc = toml(text)
        check(doc["version"] == 1, "Use uv.lock v1 with pinned public wheels.")
        for package in doc["package"]:
            source = package["source"]
            if any(key in source for key in ("virtual", "editable", "directory")):
                continue
            check(source.get("registry", "").rstrip("/") == "https://pypi.org/simple",
                  "Only the public PyPI registry is supported.")
            found = False
            for artifact in package.get("wheels", []):
                found |= wheel(stage, package["name"], package["version"], artifact["url"],
                               artifact["hash"].removeprefix("sha256:"), artifact.get("size"), arch)
            check(found, "No compatible Linux wheel in uv.lock. Use a prepared offline archive.")
        return
    for line in re.sub(r"\\\r?\n", " ", text).splitlines():
        spec = line.partition("#")[0].strip()
        if not spec:
            continue
        match = re.fullmatch(rf"({NAME})==({VERSION})((?:\s+--hash=sha256:[a-f0-9]{{64}})+)", spec)
        check(match, "Use exact requirements with --hash=sha256 or provide uv.lock.")
        name, version, hashes = match.groups()
        allowed = set(re.findall(r"sha256:([a-f0-9]{64})", hashes))
        files = stage.metadata("pypi.org", f"/pypi/{name}/{version}/json")["urls"]
        found = False
        for item in files:
            sha = item["digests"]["sha256"]
            if item.get("packagetype") == "bdist_wheel" and sha in allowed:
                found |= wheel(stage, name, version, item["url"], sha, item.get("size"), arch)
        check(found, "No matching SHA-256 pinned Linux wheel in the requested PyPI release.")


class PythonResolver:
    """Resolve declarative PEP 508 requirements for a Linux CPython target, never the Worker host."""

    def __init__(self, stage):
        try:
            from packaging.requirements import Requirement
            from packaging.specifiers import SpecifierSet
            from packaging.version import Version
        except ImportError:
            try:
                from pip._vendor.packaging.requirements import Requirement
                from pip._vendor.packaging.specifiers import SpecifierSet
                from pip._vendor.packaging.version import Version
            except ImportError as error:
                raise DependencyArchiveError("Install packaging on the Worker to resolve pyproject.toml.") from error
        self.Requirement, self.SpecifierSet, self.Version = Requirement, SpecifierSet, Version
        self.stage = stage
        self.arch = {"linux/amd64": "x86_64", "linux/arm64": "aarch64"}[stage.platform]
        target = stage.versions.get("python", "")
        check(re.fullmatch(r"3\.\d{1,2}(?:\.\d{1,3})?", target), "Lock the Python minor version for pyproject.toml.")
        full = target if target.count(".") == 2 else target + ".0"
        self.environment = {
            "implementation_name": "cpython", "implementation_version": full,
            "os_name": "posix", "platform_machine": self.arch, "platform_python_implementation": "CPython",
            "platform_system": "Linux", "platform_release": "", "platform_version": "", "sys_platform": "linux",
            "python_full_version": full, "python_version": full.rsplit(".", 1)[0],
        }
        self.constraints = {}
        self.extras = {}
        self.selected = {}
        self.queue = []
        self.remaining = 4096
        self.locked = {}
        for filename in stage.plan:
            name, version = filename.split("-")[:2]
            self.locked.setdefault(self.normalize(name), set()).add(version)

    @staticmethod
    def normalize(name):
        return re.sub("[-_.]+", "-", name.lower())

    def compatible(self, requires_python):
        check(requires_python is None or (isinstance(requires_python, str) and len(requires_python) <= 512),
              "Invalid Python version requirement.")
        return not requires_python or self.environment["python_full_version"] in self.SpecifierSet(requires_python)

    def require(self, expression, extras=(), *, locked=False, explicit=False, allow_bare=False):
        self.remaining -= 1
        check(self.remaining >= 0 and isinstance(expression, str) and 0 < len(expression) <= 1024,
              "Unsupported or excessive Python requirements.")
        req = self.Requirement(expression)
        check(not req.url and re.fullmatch(NAME, req.name), "Python dependencies must use public PyPI names, not links.")
        if req.marker:
            check(not re.search(r"\bplatform_(release|version)\b", str(req.marker)),
                  "Kernel-specific Python markers need a prepared archive.")
            if not any(req.marker.evaluate({**self.environment, "extra": extra}) for extra in ("", *extras)):
                return
        name = self.normalize(req.name)
        if locked:
            check(any(version in req.specifier for version in self.locked.get(name, ())),
                  f"The Python lock does not satisfy {name}. Regenerate the lock for this target.")
            return
        if explicit:
            check((allow_bare and not req.specifier) or
                  any(item.operator in ("==", "~=", ">", ">=", "<", "<=") for item in req.specifier),
                  f"Pin or constrain Python runtime dependency {name} or provide a lock.")
        specs = self.constraints.setdefault(name, set())
        specs.add(req.specifier)
        check(len(self.constraints) <= 256 and len(specs) <= 64, "Too many Python dependency constraints.")
        if name in self.selected:
            check(self.selected[name][0] in req.specifier, f"Conflicting Python versions for {name}. Provide a lock.")
        current = self.extras.setdefault(name, set())
        if name not in self.selected or not current.issuperset(req.extras):
            current.update(req.extras)
            if name not in self.queue:
                self.queue.append(name)

    def candidates(self, name, version, files):
        result = []
        for item in files:
            if item.get("packagetype") != "bdist_wheel" or item.get("yanked") or not self.compatible(item.get("requires_python")):
                continue
            blob = wheel_blob(self.stage, name, version, item["url"], item["digests"]["sha256"], item.get("size"), self.arch)
            if blob and (name not in self.locked or blob.path in self.stage.plan):
                result.append(blob)
        return result

    def choose(self, name):
        specs = self.constraints[name]
        exact = {spec.version for group in specs for spec in group if spec.operator == "==" and "*" not in spec.version}
        releases = None
        if name in self.locked:
            versions = self.locked[name]
        elif exact:
            versions = exact
        else:
            releases = self.stage.metadata("pypi.org", f"/pypi/{name}/json")["releases"]
            versions = releases.keys()
        valid = []
        for index, key in enumerate(versions):
            if index % 128 == 0:
                remaining(self.stage.deadline)
            if not re.fullmatch(VERSION, key):
                continue
            try:
                version = self.Version(key)
            except ValueError:
                continue
            if not version.is_prerelease and not version.local and all(version in group for group in specs):
                valid.append((version, key))
        for _, key in sorted(valid, reverse=True):
            remaining(self.stage.deadline)
            if releases is not None and not self.candidates(name, key, releases[key]):
                continue
            return key
        raise DependencyArchiveError(f"No compatible stable PyPI wheel for {name}. Check constraints and target Python.")

    def resolve(self, text, *, locked):
        doc = toml(text)
        project = doc.get("project", {})
        check(self.compatible(project.get("requires-python")), "The locked Python version does not satisfy requires-python.")
        check("dependencies" not in project.get("dynamic", []),
              "Dynamic Python dependencies require a prepared archive.")
        check(locked or "poetry" not in doc.get("tool", {}) or "dependencies" in project,
              "Supply a verified lock for Poetry-specific dependencies.")
        build = doc.get("build-system", {"requires": ["setuptools>=40.8.0"]})
        check(isinstance(build.get("requires"), list) and build.get("requires") and not build.get("backend-path"),
              "Use static build-system.requires from PyPI.")
        dependencies = project.get("dependencies", [])
        check(isinstance(dependencies, list), "Expected a Python project dependency list.")
        for expression in build["requires"]:
            self.require(expression)
        # A complete PEP 621 project can declare bare runtime names. Resolve those
        # through the same SHA-256 wheel plan as build and transitive dependencies.
        # Never use index resolution to repair an incomplete explicit lock.
        allow_bare = bool(re.fullmatch(NAME, project.get("name", "")) and
                          (project.get("version") or "version" in project.get("dynamic", [])))
        for expression in dependencies:
            self.require(expression, locked=locked, explicit=True, allow_bare=allow_bare)
        self.resolve_queue()

    def resolve_queue(self, *, pins=None):
        while self.queue:
            remaining(self.stage.deadline)
            # Resolve versioned consumers before unconstrained names so their
            # Requires-Dist bounds participate in the first release selection.
            position = next((i for i, key in enumerate(self.queue) if any(self.constraints[key])), 0)
            name = self.queue.pop(position)
            if pins is not None:
                check(name in pins, f"Add an exact version for {name} to the Python wheel declaration.")
            if name not in self.selected:
                version = self.choose(name) if pins is None else pins[name]
                if pins is not None:
                    check(all(version in constraint for constraint in self.constraints[name]),
                          f"The declared wheel version conflicts with requirements for {name}.")
                data = self.stage.metadata("pypi.org", f"/pypi/{name}/{version}/json")
                info = data["info"]
                check(self.normalize(info["name"]) == name and info["version"] == version and not info.get("yanked")
                      and self.compatible(info.get("requires_python")), f"Invalid or incompatible PyPI release for {name}.")
                candidates = self.candidates(name, version, data["urls"])
                check(candidates, f"No compatible wheel for {name} in the selected PyPI release.")
                for blob in candidates:
                    if blob.path in self.stage.plan:
                        if self.stage.plan[blob.path].digest != blob.digest:
                            raise DependencyIntegrityError(f"PyPI digest differs from lock for {name}.")
                    else:
                        self.stage.add(blob)
                deps = info.get("requires_dist") or []
                check(isinstance(deps, list), "Invalid PyPI dependency metadata.")
                self.selected[name] = (version, deps)
                # Older setuptools requests wheel dynamically via get_requires_for_build_wheel.
                if name == "setuptools" and self.Version(version) < self.Version("70.1"):
                    self.require("wheel")
            for expression in self.selected[name][1]:
                self.require(expression, self.extras[name])
        self.manifest()

    def manifest(self):
        self.stage.generated[".sspks-python.sha256"] = "".join(
            f"{blob.digest}  {blob.path}\n" for blob in sorted(self.stage.plan.values(), key=lambda item: item.path))


def _wheel_snapshot(stage, pins):
    """Only exact releases may use short-lived metadata. Authenticated repositories must reauthorize."""
    if not POLICY.get().get("cacheEnabled", True):
        return None
    proxies = []
    for origin in ("pypi.org", WHEELS):
        for route in routes.destinations(origin) or [None]:
            if route and route.credential:
                return None
            proxies.append(route.proxy_url() if route else approved_proxy("dependency", "SPK_TOOLCHAIN_HTTPS_PROXY"))
    material = json.dumps(["wheels-v1", stage.namespace, stage.versions, pins, proxies], sort_keys=True)
    return stage.cache / hashlib.sha256(material.encode()).hexdigest()


def _restore_wheels(entry, resolver, pins):
    if entry is None:
        return False
    stage = resolver.stage
    with lease(entry, stage.deadline):
        try:
            info = entry.lstat()
        except FileNotFoundError:
            return False
        check(stat.S_ISREG(info.st_mode) and info.st_nlink == 1 and info.st_uid == os.getuid()
              and info.st_size <= MAX_LOCK, "Unsafe Python wheel cache entry.")
        if not 0 <= time.time() - info.st_mtime < min(ttl(), 3600):
            return False
        digest, _, data = entry.read_bytes().partition(b"\n")
        if hashlib.sha256(entry.name.encode() + data).hexdigest().encode() != digest:
            entry.unlink()
            return False
    # Only approved wheel references and checksums are cached, never index responses or credentials.
    found = set()
    for url, checksum, size in json.loads(data):
        name, version, *_ = url.rsplit("/", 1)[-1].split("-")
        key = resolver.normalize(name)
        check(pins.get(key) == version and wheel(stage, key, version, url, checksum, size, resolver.arch),
              "Python wheel snapshot does not match the target or declared versions.")
        found.add(key)
    check(found == pins.keys(), "Incomplete Python wheel snapshot.")
    resolver.manifest()
    return True


def _save_wheels(entry, stage):
    if entry is None:
        return
    data = json.dumps([[(blob.base or "https://" + blob.origin) + blob.resource, blob.digest, blob.size]
                       for blob in stage.plan.values()]).encode()
    digest = hashlib.sha256(entry.name.encode() + data).hexdigest().encode()
    if len(data) + 65 > min(MAX_LOCK, stage.cache_limit):
        return
    with lease(entry, stage.deadline):
        pending = entry.with_suffix(".stage")
        pending.unlink(missing_ok=True)
        try:
            with pending.open("xb") as stream:
                stream.write(digest + b"\n" + data)
            pending.replace(entry)
        finally:
            pending.unlink(missing_ok=True)
    stage.prune()


def stage_python_wheels(workspace, index, step, commit, environment, deadline, log_path, *, requirements, python_version):
    """Prepare an approved BuildKit wheelhouse without executing upstream code or resolving floating versions."""
    check(step.get("executor") == "buildkit-shell" and step.get("dependencyArchiveSha256") is None
          and step.get("dependencyInput") is None and environment.get("SPK_WORKER_CACHE_SCOPE")
          and not (SOURCE.get() or {}).get("replay") and isinstance(commit, str) and COMMIT.fullmatch(commit)
          and re.fullmatch(r"[0-9]+", str(index)), "Python wheels require an independent approved BuildKit step.")
    check(os.getenv("SPK_TOOLCHAIN_PUBLIC_ENABLED", "true").lower() == "true",
          "Public toolchain discovery is disabled on this Worker.")
    platform = environment.get("SPK_WORKER_TARGET_PLATFORM")
    check(platform in ("linux/amd64", "linux/arm64") and isinstance(python_version, str)
          and re.fullmatch(r"3\.[1-9][0-9]?", python_version)
          and isinstance(requirements, list) and 1 <= len(requirements) <= 32,
          "Declare a supported CPython 3.x target and 1-32 exact wheel versions.")
    pins = {}
    for pin in requirements:
        match = isinstance(pin, str) and WHEEL_PIN.fullmatch(pin)
        check(match and len(match[2]) <= 120, "Declare Python wheel versions as name==version only.")
        name = PythonResolver.normalize(match[1])
        check(name not in pins, "Duplicate Python wheel declaration.")
        pins[name] = match[2]
    destination = workspace / f"stage-{index}-dependencies"
    check(not destination.exists() and not destination.is_symlink(), "Dependency mount already exists.")

    def log(message):
        dependency_log(log_path, message)

    try:
        remaining(deadline)
        with registry_connections(), tempfile.TemporaryDirectory(prefix="python-wheels-", dir=workspace) as tmp:
            staged = Path(tmp) / "mount"
            staged.mkdir()
            # A cached body must not bypass a repository's access check after credential revocation.
            authenticated = any(route.credential for route in routes.destinations(WHEELS) or ())
            shared = managed() and POLICY.get().get("cacheEnabled", True) and not authenticated
            root = resource_cache_root() if shared else (Path(tmp) if authenticated else workspace.parent)
            namespace = f"buildkit-wheels:{trust_scope(environment)}:{step.get('toolchainLock', '')}"
            stage = Stage(staged, root / "auto-dependencies", deadline, namespace, shared=shared, log=log)
            stage.platform = platform
            stage.versions = {"python": python_version}
            resolver = PythonResolver(stage)
            for name, version in pins.items():
                resolver.require(f"{name}=={version}", explicit=True)
            entry = _wheel_snapshot(stage, pins)
            cached = _restore_wheels(entry, resolver, pins)
            if not cached:
                resolver.resolve_queue(pins=pins)
            stage.finish("pip")
            if not cached:
                _save_wheels(entry, stage)
            digest = hashlib.sha256(stage.generated[".sspks-python.sha256"].encode()).hexdigest()
            log(f"Verified {len(stage.plan)} CPython {python_version} wheels for {platform}, "
                f"{stage.hits} cache hits, metadata {'cached' if cached else 'checked'}. Manifest SHA-256 {digest}.")
            remaining(deadline)
            staged.rename(destination)
            return destination
    except DependencyArchiveError:
        raise
    except (KeyError, TypeError, AttributeError, IndexError, ValueError, RecursionError, OSError, zlib.error) as error:
        raise DependencyArchiveError("Cannot prepare Python wheels. Check release metadata and disk space.") from error


def nuget_lock(stage, text):
    doc = json.loads(text.removeprefix("\ufeff"))
    check(doc["version"] in (1, 2), "Unsupported NuGet lock version.")
    host = "api.nuget.org"
    requested = {}
    signed = []
    for target in doc["dependencies"].values():
        for name, package in target.items():
            if package["type"].lower() == "project":
                continue
            version = package["resolved"].lower()
            name = name.lower()
            check(re.fullmatch(NAME, name) and re.fullmatch(VERSION, version), "Invalid NuGet package coordinates.")
            _, content_hash = integrity("sha512-" + package["contentHash"])
            file = f"{name}.{version}.nupkg"
            key = (name, version, content_hash)
            if file in requested:
                check(requested[file] == key, "Conflicting NuGet package or content hash across targets.")
                continue
            requested[file] = key
            # The signed .nupkg and the SDK's locked package content can have different hashes.
            # Verify the complete download against its approved catalog record before mounting.
            source = f"/v3-flatcontainer/{name}/{version}/{file}"
            registration = stage.metadata(host, f"/v3/registration5-gz-semver2/{name}/{version}.json")
            package_path, package_base = routes.reference(host, registration.get("packageContent"))
            catalog_url = registration.get("catalogEntry")
            entry, catalog_base = routes.reference(host, catalog_url)
            # An explicit private reference pins the pair to one repository, including on retries.
            base = package_base or catalog_base
            check(package_path == source and (not catalog_base or catalog_base == base) and
                  re.fullmatch(r"/v3/catalog0/data/[0-9.]{10,32}/" + re.escape(f"{name}.{version}.json"), entry),
                  "Untrusted NuGet catalog reference.")
            record = stage.metadata(host, entry, base=base)
            check(record.get("@id") == catalog_url and record["id"].lower() == name and record["version"].lower() == version
                  and record["packageHashAlgorithm"].upper() == "SHA512", "Unexpected NuGet package identity.")
            _, digest = integrity("sha512-" + record["packageHash"])
            stage.add(Blob("nuget/" + file, host, source, digest, "sha512", record["packageSize"], base=base))
            if content_hash != digest:
                signed.append(file + " " + package["contentHash"] + "\n")
    if signed:
        stage.generated[".sspks-nuget-content"] = "".join(signed)


def dependency_free_gradle(text, *, settings=False):
    """Recognize a narrow literal subset of the Groovy and Kotlin DSLs. Never evaluate scripts."""
    check(len(text) <= 128 * 1024, "Provide a lock for large Gradle scripts.")
    core = r"(?:java|java-library|java-platform|application|base|groovy|scala|war|ear|distribution)"
    value = r"""['"][a-zA-Z0-9_.+/-]+['"]"""
    plugin = rf"""(?:id\s*(?:\(\s*)?['"](?:org\.gradle\.)?{core}['"]\s*\)?|{core}|`{core}`)"""
    statements = {
        "settings": rf"rootProject\.name\s*=\s*{value}",
        "project": rf"""(?:(?:group|version|description)\s*(?:=\s*)?{value}|apply\s+plugin:\s*['"]{core}['"])""",
        "plugins": plugin,
        "repositories": r"mavenCentral\(\s*\)",
        "dependencies": r"(?!)",
        "application": rf"mainClass(?:Name)?\s*(?:=\s*|\.set\(\s*){value}\s*\)?",
    }
    section = "settings" if settings else "project"
    script = re.sub(r"/\*.*?\*/|//[^\n]*", "", text, flags=re.S)
    for token in re.split(r"[\n;]", script.replace("{", "{\n").replace("}", "\n}\n")):
        line = token.strip()
        if not line:
            continue
        if section == "project" and line.endswith("{") and line[:-1].strip() in (
                "plugins", "repositories", "dependencies", "application"):
            section = line[:-1].strip()
        elif line == "}" and section not in ("settings", "project"):
            section = "project"
        else:
            check(re.fullmatch(statements[section], line),
                  "Gradle requires a dependency lock or checksums for external plugins, dependencies or dynamic scripts.")
    check(section in ("project", "settings"), "Incomplete Gradle script. Provide verification metadata.")


def jvm_lock(stage, filename, text):
    def add(path, digest):
        check(re.fullmatch(rf"(?:{NAME}/){{3,}}{NAME}\.(?:jar|pom|module|aar)", path)
              and HEX.fullmatch(digest), "Expected a Maven Central relative path and SHA-256.")
        stage.add(Blob(path, CENTRAL, "/maven2/" + path, digest))

    if filename.endswith(".sha256"):
        for line in text.splitlines():
            if line.strip() and not line.startswith("#"):
                sha, path = line.split()
                add(path, sha)
        return
    root = xml(text)
    check(root.tag == "verification-metadata", "Expected Gradle verification metadata.")
    for component in root.findall("./{*}components/{*}component"):
        group = component.attrib["group"].replace(".", "/")
        module = component.attrib["name"]
        version = component.attrib["version"]
        for item in component.findall("./{*}artifact"):
            artifact = item.attrib["name"]
            sha = item.find("./{*}sha256")
            check(sha is not None and artifact.startswith(module + "-" + version),
                  "Every Gradle artifact needs SHA-256 verification metadata.")
            add(f"{group}/{module}/{version}/{artifact}", sha.attrib["value"])
    check(stage.plan, "Gradle verification metadata contains no pinned artifacts.")


def _go_requirements(manifest):
    """A Go 1.17+ main module lists all build imports, including indirects."""
    if not manifest:
        return None
    requirements = set()
    pruning = block = False
    for raw in manifest.splitlines():
        line = raw.partition("//")[0].strip()
        if not line:
            continue
        if block and line == ")":
            block = False
            continue
        if not block:
            parts = line.split(maxsplit=1)
            if len(parts) != 2 or parts[0] not in ("module", "go", "toolchain", "require"):
                return None
            if parts[0] == "go":
                release = re.fullmatch(r"1[.](\d{1,3})(?:[.]\d+)?", parts[1])
                pruning = bool(release and int(release[1]) >= 17)
            if parts[0] != "require":
                continue
            line = parts[1]
            if line == "(":
                block = True
                continue
        module = line.split()
        if len(module) != 2 or not re.fullmatch(rf"{NAME}(?:/{NAME})*", module[0]) or not re.fullmatch("v" + VERSION, module[1]):
            return None
        requirements.add(tuple(module))
    return requirements if pruning and not block and requirements else None


def go_lock(stage, text, *, required=None):
    for line in text.splitlines():
        if not line.strip():
            continue
        module, key, value = line.split()
        version = key.removesuffix("/go.mod")
        check(re.fullmatch(rf"{NAME}(?:/{NAME})*", module) and "." in module.split("/")[0]
              and re.fullmatch("v" + VERSION, version) and value.startswith("h1:"),
              "Go dependencies require a public module path, exact version and h1 checksum.")
        _, checksum = integrity("sha256-" + value[3:])
        escaped = re.sub("[A-Z]", lambda m: "!" + m[0].lower(), module + "/@v/" + version)
        extension = ".mod" if key.endswith("/go.mod") else ".zip"
        if extension == ".zip" and required is not None and (module, version) not in required:
            continue
        stage.add(Blob("go/" + escaped + extension, GO, "/" + escaped + extension, checksum, "go" + "-" + extension[1:]))
        stage.generated["go/" + escaped + ".info"] = json.dumps({"Version": version})


def go_hash(path, blob, stage):
    """Compute the Go h1 digest over canonical file names and uncompressed file hashes."""
    if blob.algorithm == "go-mod":
        raw = hashlib.sha256()
        with path.open("rb") as stream:
            while block := stream.read(128 * 1024):
                remaining(stage.deadline)
                raw.update(block)
        return hashlib.sha256(f"{raw.hexdigest()}  go.mod\n".encode()).hexdigest()
    prefix = re.sub(r"!([a-z])", lambda m: m[1].upper(), blob.resource[1:-4]).replace("/@v/", "@") + "/"
    checksum = hashlib.sha256()
    with zipfile.ZipFile(path) as archive:
        names = archive.namelist()
        check(0 < len(names) <= stage.entries and len(set(names)) == len(names), "Invalid Go module archive.")
        stage.entries -= len(names)
        for name in sorted(names):
            remaining(stage.deadline)
            info = archive.getinfo(name)
            check(not info.flag_bits & 1 and info.compress_type in (zipfile.ZIP_STORED, zipfile.ZIP_DEFLATED)
                  and name.startswith(prefix) and ".." not in name.split("/") and not re.search(r"[\\\r\n]", name),
                  "Unsafe Go module entry.")
            digest = hashlib.sha256()
            with archive.open(name) as source:
                while block := source.read(128 * 1024):
                    remaining(stage.deadline)
                    stage.left -= len(block)
                    check(stage.left >= 0, "Go module exceeds decompression budget.")
                    digest.update(block)
            checksum.update(f"{digest.hexdigest()}  {name}\n".encode("utf-8"))
    return checksum.hexdigest()


def cargo_lock(stage, text):
    doc = toml(text)
    check(doc["version"] in (3, 4), "Use Cargo.lock v3 or v4.")
    for item in doc["package"]:
        if "source" not in item:
            continue
        name, version = item["name"], item["version"]
        check(item["source"] == "registry+https://github.com/rust-lang/crates.io-index"
              and re.fullmatch(NAME, name) and re.fullmatch(VERSION, version) and HEX.fullmatch(item["checksum"]),
              "Use crates.io packages pinned by SHA-256.")
        filename = f"{name}-{version}.crate"
        stage.add(Blob(filename, "static.crates.io", f"/crates/{name}/{filename}", item["checksum"]))


def vendor_crate(path, blob, stage):
    prefix = blob.path.removesuffix(".crate")
    root = stage.directory / "vendor" / prefix
    files = {}
    # Stream only regular file contents and generate Cargo's directory-source checksums.
    # Never copy permissions, links, devices or ownership from an upstream archive.
    max_offset = stage.left + MAX_BLOB
    with gzip.open(path, "rb") as compressed:
        with tarfile.open(fileobj=BoundedTarReader(compressed), mode="r:") as archive:
            for item in archive:
                stage.entries -= 1
                check(stage.entries >= 0 and archive.offset <= max_offset,
                      "Crate exceeds expansion limits.")
                remaining(stage.deadline)
                parts = item.name.split("/")
                check(parts[0] == prefix and not any(p in ("", ".", "..") for p in parts) and "\\" not in item.name,
                      "Unsafe crate path.")
                if item.isdir():
                    continue
                check(len(parts) > 1 and item.isreg() and not item.issparse() and 0 <= item.size <= stage.budget(),
                      "Unsafe or oversized crate member.")
                stage.left -= item.size
                dest = root.joinpath(*parts[1:])
                dest.parent.mkdir(parents=True, exist_ok=True)
                digest = hashlib.sha256()
                with archive.extractfile(item) as content, dest.open("xb") as stream:
                    while chunk := content.read(128 * 1024):
                        remaining(stage.deadline)
                        digest.update(chunk)
                        stream.write(chunk)
                files["/".join(parts[1:])] = digest.hexdigest()
    check("Cargo.toml" in files, "Crate does not contain Cargo.toml.")
    stage.generated[f"vendor/{prefix}/.cargo-checksum.json"] = json.dumps({"package": blob.digest, "files": files})


def unpack_zip(stage, path, root, *, cmake=False, commit=None, tree=None):
    """Copy regular entries into a new isolated directory and discard ownership and special bits."""
    prefix = "cmake/data/" if cmake else None
    with zipfile.ZipFile(path) as archive:
        if commit:
            check(archive.comment == commit.encode("ascii"), "Composer archive commit differs from its lock.")
        for item in archive.infolist():
            stage.entries -= 1
            remaining(stage.deadline)
            check(stage.entries >= 0, "Too many ZIP members.")
            if prefix is None:
                prefix = item.filename.split("/")[0] + "/"
            if cmake and not item.filename.startswith(prefix):
                continue
            check(item.filename.startswith(prefix) and "\0" not in item.orig_filename,
                  "Invalid ZIP archive layout.")
            if item.is_dir():
                continue
            name = item.filename[len(prefix):]
            mode = item.external_attr >> 16
            check(name and not any(p in ("", ".", "..", ".git") for p in name.split("/"))
                  and "\\" not in name and not item.flag_bits & 1
                  and stat.S_IFMT(mode) in (0, stat.S_IFREG) and 0 <= item.file_size <= stage.budget(),
                  "Unsafe or oversized ZIP member.")
            dest = root / name
            dest.parent.mkdir(parents=True, exist_ok=True)
            stage.left -= item.file_size
            if tree is not None:
                digest = hashlib.sha1(f"blob {item.file_size}\0".encode("ascii"), usedforsecurity=False)
            with archive.open(item) as source, dest.open("xb") as target:
                while chunk := source.read(128 * 1024):
                    remaining(stage.deadline)
                    if tree is not None:
                        digest.update(chunk)
                    target.write(chunk)
            check(dest.stat().st_size == item.file_size, "Short ZIP member.")
            if tree is not None:
                check(tree.get(name) == digest.hexdigest(), "Composer archive differs from the pinned Git tree.")
            if cmake and name in ("bin/cmake", "bin/ctest", "bin/cpack"):
                dest.chmod(0o755)


def cmake_tool(stage):
    version = stage.versions["cmake"]
    checksum = stage.versions["sha256"]
    arch = "aarch64" if stage.platform == "linux/arm64" else "x86_64"
    files = stage.metadata("pypi.org", f"/pypi/cmake/{version}/json")["urls"]
    for item in files:
        if item.get("yanked") or item["digests"]["sha256"] != checksum:
            continue
        blob = wheel_blob(stage, "cmake", version, item["url"], checksum, item.get("size"), arch)
        if blob and blob.path.endswith("_" + arch + ".whl") and "-manylinux" in blob.path:
            stage.add(blob)
            return
    raise DependencyArchiveError("No compatible CMake wheel matches the locked SHA-256.")


def cmake_inputs(stage, text):
    """Use only fixed public GitHub ZIPs with a project-provided URL_HASH. Never evaluate CMake."""
    source = re.sub(r"(?m)#.*$", "", text)
    unsupported = "CMake project downloads cannot be verified. Supply a prepared offline archive."
    check(not re.search(r"ExternalProject|CPMAddPackage|file\s*\(\s*DOWNLOAD", source, re.I), unsupported)
    declarations = re.findall(r"\bFetchContent_Declare\s*\(([^()]*)\)", source, re.I)
    if re.search(r"FetchContent", source, re.I):
        check(declarations and len(declarations) == len(re.findall(r"\bFetchContent_Declare\s*\(", source, re.I)),
              unsupported)
    for arguments in declarations:
        match = re.fullmatch(rf'\s*([a-z0-9_]+)\s+URL\s+"?https://github[.]com/({NAME})/({NAME})/archive/'
                             rf'(?:refs/tags/)?({NAME})[.]zip"?\s+URL_HASH\s+"?SHA256=([0-9a-f]{{64}})"?\s*',
                             arguments, re.I | re.ASCII)
        check(match, unsupported)
        name, owner, repo, ref, digest = match.groups()
        stage.add(Blob(f"sources/{name.upper()}.zip", CODELOAD, f"/{owner}/{repo}/zip/{ref}", digest.lower()))
    if "sha256" in stage.versions:
        cmake_tool(stage)


def composer_package(stage, package):
    """Fetch a fixed release once, verify every file against the public commit, and install as a local mirror."""
    error = "Composer requires a pinned GitHub distribution or a SHA-256 verified offline archive."
    dist = package.get("dist") or {}
    name = package.get("name", "")
    commit = dist.get("reference", "")
    url = re.fullmatch(rf"https://api[.]github[.]com/repos/({NAME}/{NAME})/zipball/([a-f0-9]{{40}})", dist.get("url", ""))
    check(re.fullmatch(rf"{NAME}/{NAME}", name) and url and url[2] == commit and dist.get("type") == "zip"
          and package.get("source", {}).get("reference") == commit, error)
    repo = url[1]
    if stage.composer_tree is not None:
        tree = stage.composer_tree(repo, commit)
    else:
        response = stage.metadata(GITHUB, f"/repos/{repo}/git/trees/{commit}?recursive=1")
        check(response.get("sha") == commit and response.get("truncated") is False and isinstance(response.get("tree"), list),
              "Incomplete Git tree for locked Composer release.")
        tree = {item["path"]: item["sha"] for item in response["tree"]
                if item["type"] == "blob" and item["mode"] in ("100644", "100755")}
    check(isinstance(tree, dict) and tree, "Missing Git object checksums for Composer release.")
    root = stage.directory / "composer" / name
    check(not root.exists(), "Duplicate Composer package.")
    with tempfile.NamedTemporaryFile(dir=stage.directory) as archive:
        stage.download(CODELOAD, f"/{repo}/zip/{commit}", MAX_BLOB, archive)
        stage.left -= archive.tell()
        archive.seek(0)
        unpack_zip(stage, archive, root, commit=commit, tree=tree)
    check((root / "composer.json").is_file(), "Composer distribution has no package manifest.")
    package.pop("source", None)
    package["dist"] = {"type": "path", "url": "/dependency-cache/composer/" + name, "reference": commit}
    package["transport-options"] = {"symlink": False}


def composer_inputs(stage, filename, text):
    doc = json.loads(text)
    if filename == "composer.json":
        if any("/" in name for name in doc.get("require", {})) or (doc.get("require-dev") and "sha256" in stage.versions):
            check("sha256" in stage.versions, "A verified Composer toolchain is required to resolve packages.")
            packages = resolve_packages(doc, stage.versions.get("php"),
                                        lambda name: stage.metadata(PACKAGIST, f"/p2/{name}.json"))
            for package in packages:
                composer_package(stage, package)
                manifest = stage.directory / "composer" / package["name"] / "composer.json"
                verified = json.loads(manifest.read_bytes())
                check(verified["name"] == package["name"] and verified.get("type", "library") == "library"
                      and verified.get("require", {}) == package.get("require", {}),
                      "Composer metadata differs from the verified package.")
                # Use autoload paths from the verified Git tree. Do not import repository options,
                # scripts, unrelated metadata or plugin settings from Packagist.
                keep = {key: package[key] for key in ("name", "version", "dist", "transport-options")}
                keep.update({key: verified[key] for key in ("require", "autoload", "conflict", "bin")
                             if key in verified})
                package.clear()
                package.update(keep)
            # Use only the production graph. The actual Composer solver validates PHP, extensions and
            # target package versions against local repositories in the isolated build container.
            local = {k: doc[k] for k in ("name", "type", "version", "autoload", "require") if k in doc}
            local["repositories"] = [{"packagist.org": False}]
            if packages:
                local["repositories"].insert(0, {"type": "package", "package": packages})
            body = json.dumps(local, separators=(",", ":"), sort_keys=True)
            stage.generated[".sspks-composer.json"] = body
            stage.log(f"Verified {len(packages)} Composer releases. Production manifest SHA-256 " +
                      hashlib.sha256(body.encode()).hexdigest() + ".")
    else:
        packages = doc["packages"]
        check(isinstance(packages, list) and len(packages) <= 256, "Too many Composer dependencies.")
        for package in packages:
            if package.get("type") != "metapackage":
                composer_package(stage, package)
        # The template builds with --no-dev. Keep all solver metadata, but never fetch dev packages.
        if packages:
            stage.generated["composer.lock"] = json.dumps(doc, separators=(",", ":"))
    if "sha256" in stage.versions:
        version = stage.versions["composer"]
        stage.add(Blob("tools/composer", COMPOSER, f"/download/{version}/composer.phar", stage.versions["sha256"]))


def standalone_dotnet(workspace, tree, directory, environment, deadline):
    """No restore from remote feeds in the absence of a lock. Accept a single dependency-free project."""
    prefix = "" if directory in ("", ".") else str(PurePosixPath(directory)) + "/"
    env = {"PATH": environment["PATH"], "HOME": str(workspace), "GIT_CONFIG_NOSYSTEM": "1",
           "GIT_CONFIG_GLOBAL": "/dev/null", "GIT_LITERAL_PATHSPECS": "1", "GIT_NO_REPLACE_OBJECTS": "1"}
    names = subprocess.check_output(["git", "-C", str(workspace), "ls-tree", "-z", "--name-only", tree, "--", prefix or "."],
                                    env=env, stderr=subprocess.DEVNULL, timeout=remaining(deadline))
    candidates = [name.decode()[len(prefix):] for name in names.split(b"\0") if name.endswith(b".csproj")]
    if len(candidates) != 1 or not re.fullmatch(r"[a-zA-Z0-9_.-]+\.csproj", candidates[0]):
        return False
    body = read_lock(workspace, tree, directory, candidates[0], environment, deadline)
    return (bool(body) and not re.search(r"\b(?:PackageReference|PackageDownload|ProjectReference|Import)\b", body, re.I)
            and xml(body).tag == "Project")


LOCKS = {
    "npm": ("npm-shrinkwrap.json", "package-lock.json"),
    "pnpm": ("pnpm-lock.yaml",),
    "yarn": ("yarn.lock",),
    "maven": (".mvn/dependencies.sha256", "maven-lock.sha256", "pom.xml"),
    "gradle": ("gradle/verification-metadata.xml", "gradle/dependencies.sha256", "gradle.lockfile", "build.gradle", "build.gradle.kts"),
    "python": ("uv.lock", "requirements.lock", "requirements.txt", "pyproject.toml"),
    "pip": ("requirements.lock", "requirements.txt", "uv.lock"),
    "dotnet": ("packages.lock.json",),
    "go": ("go.sum",),
    "cargo": ("Cargo.lock",),
    "composer": ("composer.lock", "composer.json"),
    "cmake": ("CMakeLists.txt",),
}


def python_dependencies(stage, filename, text, platform):
    if filename == "pyproject.toml":
        PythonResolver(stage).resolve(text, locked=False)
        return
    check(platform in ("linux/amd64", "linux/arm64"), "Unsupported wheel target platform.")
    python_lock(stage, filename, text, "x86_64" if platform == "linux/amd64" else "aarch64")


@contextmanager
def maven_downloads(fetch_file):
    """Verify siblings concurrently while keeping POM traversal and selection single-threaded."""
    state = local()
    pools = []
    pending = {}
    failures = []

    def initialize():
        state.clients = {}
        pools.append(state.clients)

    def download(path):
        if failures:
            raise DependencyArchiveError("Stopped Maven preparation after a failed download.") from failures[0]
        CONNECTIONS.set(state.clients)
        try:
            return fetch_file(path)
        except Exception as error:
            failures.append(error)
            raise

    def schedule(path):
        if failures:
            raise failures[0]
        if path not in pending:
            check(len(pending) < MAX_FILES, "Too many Maven files.")
            pending[path] = executor.submit(copy_context().run, download, path)
        return pending[path]

    def read(path):
        return schedule(path).result()

    executor = ThreadPoolExecutor(max_workers=4, thread_name_prefix="spk-central", initializer=initialize)
    try:
        yield read, schedule
        for task in pending.values():
            task.result()
    finally:
        executor.shutdown(wait=True, cancel_futures=True)
        for clients in pools:
            for client in clients.values():
                client.close()


def jvm_dependencies(stage, filename, text, platform):
    if filename == "pom.xml":
        with maven_downloads(stage.maven_file) as (read, schedule):
            resolver = MavenResolver(read, jdk=stage.versions.get("jdk"), schedule=schedule)
            stage.generated.update(resolver.project(text, stage.versions.get("maven")))
    elif filename in ("build.gradle", "build.gradle.kts"):
        dependency_free_gradle(text)
    elif filename == "gradle.lockfile":
        MavenResolver(stage.maven_file).gradle(text)
    else:
        jvm_lock(stage, filename, text)


def simple_lock(parse):
    return lambda stage, filename, text, platform: parse(stage, text)


MANAGERS = Adapters({
    "npm": simple_lock(npm_lock), "pnpm": simple_lock(pnpm_lock), "yarn": simple_lock(yarn_lock),
    "dotnet": simple_lock(nuget_lock), "cargo": simple_lock(cargo_lock), "go": simple_lock(go_lock),
    "python": python_dependencies, "pip": python_dependencies, "maven": jvm_dependencies,
    "gradle": jvm_dependencies, "cmake": simple_lock(cmake_inputs),
    "composer": lambda stage, filename, text, platform: composer_inputs(stage, filename, text),
})


def plan(stage, tool, filename, text, platform):
    MANAGERS.acquire(tool, stage, filename, text, platform)


def stage_auto_dependencies(workspace, index, step, commit, environment, deadline, log_path, *, composer_tree=None):
    """Prepare a read-only /dependency-cache directory from the exact tree for one build step."""
    tool = step.get("autoToolchain") or step.get("executor")
    check(tool in LOCKS, "Unsupported automatic dependency manager. Supply an offline archive.")
    check(step.get("executor") != "buildkit-shell", "BuildKit cannot use automatic project dependencies.")
    check(not step.get("dependencyArchiveSha256") and environment.get("SPK_WORKER_EMPTY_SOURCE") != "1",
          "Automatic dependencies require a Git source and cannot overwrite a fixed archive.")
    tree = environment.get("SPK_WORKER_VERIFIED_TREE") or commit
    directory = step.get("workDirectory", ".")
    check(COMMIT.fullmatch(tree) and not PurePosixPath(directory).is_absolute()
          and ".." not in PurePosixPath(directory).parts and "\0" not in directory and "\\" not in directory
          and re.fullmatch(r"[0-9]+", str(index)), "Invalid automatic dependency source.")
    destination = workspace / f"stage-{index}-dependencies"
    check(not destination.exists() and not destination.is_symlink(), "Dependency mount already exists.")
    filename = LOCKS[tool][0]
    try:
        npm_project = None
        filenames = LOCKS[tool]
        if tool == "npm" and step.get("command") == "sspks:package":
            raw_project = read_lock(workspace, tree, directory, "package.json", environment, deadline)
            check(raw_project, "npm packaging requires package.json.")
            package = json.loads(raw_project)
            if "sspks:package" not in package.get("scripts", {}):
                npm_project = package
                filenames += ("package.json",)
        for filename in filenames:
            body = read_lock(workspace, tree, directory, filename, environment, deadline)
            if body is not None:
                break
        else:
            if tool == "dotnet" and standalone_dotnet(workspace, tree, directory, environment, deadline):
                dependency_log(log_path, "No package references in the standalone .NET project. Restore remains offline.")
                return None
            if tool == "go":
                mod = read_lock(workspace, tree, directory, "go.mod", environment, deadline)
                if mod and not re.search(r"^\s*(require|replace)\s", mod, re.M):
                    dependency_log(log_path, "No remote dependencies declared by go.mod.")
                    return None
            raise DependencyArchiveError(f"Automatic {tool} requires {' or '.join(LOCKS[tool])} in the step directory.")
        fingerprint = hashlib.sha256(body.encode("utf-8")).hexdigest()
        dependency_log(log_path, f"Automatic {tool}: {filename} SHA-256 {fingerprint}.")
        with registry_connections(), tempfile.TemporaryDirectory(prefix="auto-deps-", dir=workspace) as tmp:
            staged = Path(tmp) / "mount"
            staged.mkdir()
            platform = environment.get("SPK_WORKER_TARGET_PLATFORM", "linux/amd64")
            project = environment.get("SPK_PROJECT_SCOPE") or tree
            shared = managed() and POLICY.get().get("cacheEnabled", True) and not (SOURCE.get() or {}).get("replay")
            root = resource_cache_root() if shared else workspace.parent
            namespace = f"{project}:{platform}:{tool}"
            if shared:
                namespace += ":" + trust_scope(environment) + ":" + (step.get("toolchainLock") or "")
            stage = Stage(staged, root / "auto-dependencies", deadline, namespace, shared=shared, composer_tree=composer_tree,
                          log=lambda message: dependency_log(log_path, message))
            stage.platform = platform
            lock = step.get("toolchainLock") or ""
            stage.versions = dict(field.split("=", 1) for field in lock.split(";")[1:])
            if npm_project is not None:
                from sspks.build.sspks_npm import runtime_lock
                for other in ("yarn.lock", "pnpm-lock.yaml", "bun.lock", "bun.lockb"):
                    check(read_lock(workspace, tree, directory, other, environment, deadline) is None,
                          "Conflicting package manager lock. Select an explicit toolchain.")
                config = read_lock(workspace, tree, directory, ".npmrc", environment, deadline)
                source = None
                if filename != "package.json":
                    source = json.loads(body)
                    check(isinstance(source, dict), "Invalid npm lock. Refusing to replace an existing lock.")
                body = json.dumps(runtime_lock(stage, npm_project, source, config or ""))
            if tool == "go" and step.get("command") == "sspks:go-binary":
                manifest = read_lock(workspace, tree, directory, "go.mod", environment, deadline)
                selected = _go_requirements(manifest)
                if selected:
                    dependency_log(log_path, f"Go build graph: {len(selected)} required modules, including indirects.")
                go_lock(stage, body, required=selected)
            else:
                plan(stage, tool, filename, body, platform)
            if tool == "gradle" and filename in ("build.gradle", "build.gradle.kts"):
                for other in ("settings.gradle", "settings.gradle.kts", "build.gradle.kts", "buildSrc"):
                    if other == filename:
                        continue
                    extra = read_lock(workspace, tree, directory, other, environment, deadline)
                    if extra is not None:
                        check(other.startswith("settings."), "Provide a Gradle lock for multiple build scripts or buildSrc.")
                        dependency_free_gradle(extra, settings=True)
            if tool == "python" and filename != "pyproject.toml":
                project_text = read_lock(workspace, tree, directory, "pyproject.toml", environment, deadline)
                if project_text is not None:
                    digest = hashlib.sha256(project_text.encode("utf-8")).hexdigest()
                    dependency_log(log_path, f"Python build requirements: pyproject.toml SHA-256 {digest}.")
                    PythonResolver(stage).resolve(project_text, locked=True)
            remaining(deadline)
            if not stage.plan and not stage.generated:
                dependency_log(log_path, f"No public {tool} downloads required. Build remains offline.")
                return None
            stage.finish(tool)
            if ".sspks-python.sha256" in stage.generated:
                checksum = hashlib.sha256(stage.generated[".sspks-python.sha256"].encode("utf-8")).hexdigest()
                dependency_log(log_path, f"Python wheel manifest SHA-256 {checksum}.")
            if stage.ready:
                checksum = hashlib.sha256(stage.generated[".sspks-central.sha256"].encode("utf-8")).hexdigest()
                dependency_log(log_path, f"Verified {len(stage.ready)} Central paths against both origins. Manifest SHA-256 {checksum}.")
            staged.rename(destination)
            dependency_log(log_path, f"Verified {len(stage.plan)} locked {tool} files, {stage.hits} cache hits.")
            return destination
    except DependencyArchiveError:
        raise
    except (KeyError, TypeError, AttributeError, IndexError, ValueError, RecursionError, ET.ParseError,
            zipfile.BadZipFile, tarfile.TarError, EOFError, zlib.error, OSError, subprocess.SubprocessError) as error:
        raise DependencyArchiveError(f"Cannot prepare {filename}. Check lock syntax, checksums and disk space.") from error
