"""Host-pool cache accounting and bounded eviction independent of execution identities."""

from __future__ import annotations

import fcntl
import hashlib
import json
import os
from pathlib import Path
import re
import shutil
import stat
import time

from sspks.runtime.sspks_core import DependencyArchiveError, require_active_attempt
from sspks.sources.sspks_resources import approved_proxy, SOURCE, private_directory, resource_cache_root

MIB = 1024 ** 2
SWEEP_SECONDS = 60
_LAST_SWEEP = {}
_COUNTERS = ("cacheHits", "cacheMisses", "cacheBytesRemoved")
_KEY = re.compile("[a-f0-9]{64}")


def managed():
    return bool(os.environ.get("SPK_CACHE_POOL"))


def _policy():
    limit = int(os.getenv("SPK_CACHE_LIMIT_MIB", "4096"))
    days = int(os.getenv("SPK_CACHE_RETENTION_DAYS", "7"))
    if os.getenv("SPK_WORKER_INSTANCE_ROOT"):
        # Already-running members cannot inherit changes in their parent's environment.
        root = resource_cache_root()
        with _open_private(root / ".cache-policy.lock") as lock:
            fcntl.flock(lock, fcntl.LOCK_SH)
            with _open_private(root / ".cache-policy") as stream:
                raw = stream.read(80)
            if raw:
                limit, days = json.loads(raw)
    if type(limit) is not int or type(days) is not int or not (1 <= limit <= 1048576 and 1 <= days <= 365):
        raise ValueError("Invalid cache policy")
    return limit, days


def byte_limit(limit):
    """A platform limit can narrow but cannot raise a local ceiling."""
    return min(limit, _policy()[0] * MIB) if managed() else limit


def ttl():
    return (_policy()[1] if managed() else 7) * 86400


def trust_scope(environment):
    """Bind executable cache entries to the approved recipe and its transport boundary."""
    scope = [environment.get(name) for name in (
        "SPK_WORKER_CACHE_SCOPE", "SPK_WORKER_TARGET_PLATFORM", "SPK_BUILDKIT_IMAGE",
        "SPK_BUILDKIT_CONFIG", "SPK_BUILDKIT_SNAPSHOTTER", "SPK_BUILDKIT_NETWORK",
        "SPK_BUILDKIT_PROXY", "DOCKER_HOST",
    )]
    task = SOURCE.get() or {}
    scope += [task.get("gitCredentialId"), os.getenv("SPK_GIT_CA_FILE"), approved_proxy("git", "SPK_GIT_HTTPS_PROXY")]
    return hashlib.sha256(json.dumps(scope, separators=(",", ":")).encode()).hexdigest()


def _open_private(path):
    stream = os.fdopen(os.open(path, os.O_RDWR | os.O_CREAT | os.O_NOFOLLOW | os.O_NONBLOCK, 0o600), "r+b")
    info = os.fstat(stream.fileno())
    if not stat.S_ISREG(info.st_mode) or info.st_uid != os.getuid() or info.st_nlink != 1:
        stream.close()
        raise ValueError("Unsafe cache control file")
    return stream


def lease(entry, deadline=None):
    """Use the same lock as the corresponding reader. Sweeps never wait for live entries."""
    root = entry.parent
    if root.name == "git":
        lock = root / (entry.name[:3] + ".lock")
    elif root.name == "downloads":
        lock = root / ".lock"
    else:
        locks = private_directory(root.parent / ".locks")
        lock = locks / f"{root.name}-{entry.name[:3]}.lock"
    stream = _open_private(lock)
    try:
        while True:
            try:
                fcntl.flock(stream, fcntl.LOCK_EX | fcntl.LOCK_NB)
                return stream
            except BlockingIOError:
                if deadline is None:
                    stream.close()
                    return None
                require_active_attempt()
                if time.monotonic() >= deadline:
                    raise DependencyArchiveError("Timed out waiting for a dependency cache entry.")
                time.sleep(.1)
    except BaseException:
        stream.close()
        raise


def _counters(root, additions=None):
    # A separate lock keeps counter updates independent of long downloads and GC.
    with _open_private(root / ".cache-stats") as stream:
        fcntl.flock(stream, fcntl.LOCK_EX)
        raw = stream.read(256)
        totals = dict.fromkeys(_COUNTERS, 0)
        if raw:
            try:
                saved = json.loads(raw)
                totals = {key: int(saved[key]) for key in _COUNTERS}
            except (ValueError, TypeError, KeyError):
                pass  # A hard stop in the previous write must not block the next build.
        if additions:
            totals = {key: totals[key] + value for key, value in zip(_COUNTERS, additions)}
        stream.seek(0)
        stream.truncate()
        if additions:
            stream.write(json.dumps(totals).encode("ascii"))
        return totals


def account(*, hits=0, misses=0, removed=0):
    if managed() and (hits or misses or removed):
        try:
            _counters(resource_cache_root(), (hits, misses, removed))
        except (OSError, ValueError):
            pass  # Telemetry is optional even if the volume is full.


def _entries(root, kinds):
    for kind in kinds:
        folder = root / kind
        if not folder.exists():
            continue
        try:
            private_directory(folder)
        except (OSError, ValueError):
            continue
        for entry in folder.iterdir():
            key, dot, suffix = entry.name.partition(".")
            if not _KEY.fullmatch(key) or (dot and not suffix) or suffix not in {
                    "git": ("",), "downloads": ("", "part"), "layers": ("", "stage", "old"),
                    "auto-dependencies": ("", "stage"), "environment-trials": ("",)}[kind]:
                continue
            try:
                info = entry.lstat()
                if info.st_uid != os.getuid():
                    continue
                if kind in ("git", "layers"):
                    if not stat.S_ISDIR(info.st_mode):
                        continue
                    size = sum((Path(parent) / name).lstat().st_size
                               for parent, _, names in os.walk(entry) for name in names)
                else:
                    if not stat.S_ISREG(info.st_mode) or info.st_nlink != 1:
                        continue
                    size = info.st_size
                yield info.st_mtime_ns, entry, info.st_ino, size, suffix == "stage"
            except FileNotFoundError:
                continue  # Successful publish or foreground eviction during the scan.


_KINDS = ("git", "downloads", "auto-dependencies", "layers", "environment-trials")


def usage_bytes():
    """Report only owned, recognizable cache content covered by the eviction policy."""
    return sum(item[3] for item in _entries(resource_cache_root(), _KINDS))


def _sweep(root, budget, retention, kinds=_KINDS, count=None):
    """Evict abandoned staging entries, expired data and least-recently-used items across types."""
    entries = sorted(_entries(root, kinds), key=lambda entry: (not entry[4], entry[0]))
    remaining = sum(item[3] for item in entries)
    retained = len(entries)
    cutoff = time.time_ns() - retention * 10**9
    removed = 0
    for modified, entry, inode, size, abandoned in entries:
        if not abandoned and modified >= cutoff and remaining <= budget and (count is None or retained <= count):
            continue
        try:
            handle = lease(entry)
            if handle is None:
                continue
            with handle:
                info = entry.lstat()
                if info.st_ino != inode or info.st_mtime_ns != modified:
                    continue
                if stat.S_ISDIR(info.st_mode):
                    shutil.rmtree(entry)
                elif stat.S_ISREG(info.st_mode) and info.st_nlink == 1:
                    entry.unlink()
                else:
                    continue
                retained -= 1
                remaining -= size
                removed += size
        except FileNotFoundError:
            continue
    return removed


def prune_kind(folder, limit, count=None):
    """Enforce smaller per-kind limits and count only files removed by this sweep."""
    account(removed=_sweep(folder.parent, limit, ttl(), (folder.name,), count))


def maintain():
    """The host manager consumes deltas on every poll, including while scaled to zero."""
    if not managed():
        return dict.fromkeys(_COUNTERS, 0)
    root = resource_cache_root()
    limit, days = _policy()
    key = root, limit * MIB, days * 86400
    now = time.monotonic()
    if now - _LAST_SWEEP.get(key, -SWEEP_SECONDS) >= SWEEP_SECONDS:
        # A crash or a full volume must leave the last valid policy visible to active members.
        with _open_private(root / ".cache-policy.lock") as lock:
            fcntl.flock(lock, fcntl.LOCK_EX)
            pending = root / ".cache-policy.new"
            with _open_private(pending) as stream:
                stream.truncate()
                stream.write(json.dumps([limit, days]).encode("ascii"))
            os.replace(pending, root / ".cache-policy")
        removed = _sweep(*key)
        account(removed=removed)
        _LAST_SWEEP.clear()
        _LAST_SWEEP[key] = now
    return _counters(root)
