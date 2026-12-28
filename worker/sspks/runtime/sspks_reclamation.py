"""Retire owned work only after the worker and any surviving build scripts release it."""
from __future__ import annotations

import fcntl
import os
from pathlib import Path
import re
import shutil
import stat
import subprocess
import threading

from sspks.sources.sspks_resources import private_directory
from sspks.runtime.sspks_workspace import remove_scoped_containers, worker_scope

INSTANCE = re.compile(r"wi-[0-9a-f]{20}")
RECOVERY_ERRORS = (OSError, ValueError, RuntimeError, subprocess.SubprocessError)


def private_member(path):
    info = path.lstat()
    if not stat.S_ISDIR(info.st_mode) or info.st_uid != os.getuid() or info.st_mode & 0o077:
        raise ValueError("Unsafe member directory")


class Reclaimer:
    """Persist pending cleanup as same-volume renames. Docker outages cannot delay heartbeats."""

    def __init__(self, root):
        self.root = root
        self.pending = private_directory(root.with_name(root.name + "-retired"))
        self.counters = dict(cleanupErrors=0, containersRemoved=0, directoriesRemoved=0,
                             cacheBytesRemoved=0, cacheHits=0, cacheMisses=0)
        self._lock = threading.Lock()
        self._thread = None

    def add(self, key, amount=1):
        with self._lock:
            self.counters[key] += amount

    def metrics(self):
        with self._lock:
            data = self.counters.copy()
        data["cleanupPending"] = sum(1 for item in self.pending.iterdir() if INSTANCE.fullmatch(item.name))
        return data

    def stage(self, directory):
        # Caller holds the instance lock. A shell child can still own worker.lock after a crash.
        if directory.parent != self.root or not INSTANCE.fullmatch(directory.name):
            raise ValueError("Unexpected instance")
        private_member(directory)
        state = directory / ("sspks-worker-" + worker_scope(directory, directory.name))
        if state.exists():
            private_member(state)
            with os.fdopen(os.open(state / "worker.lock", os.O_RDWR | os.O_CREAT | os.O_NOFOLLOW, 0o600), "r+b") as lock:
                fcntl.flock(lock, fcntl.LOCK_EX | fcntl.LOCK_NB)
        (directory / "worker-password").unlink(missing_ok=True)
        directory.rename(self.pending / directory.name)

    def sweep(self):
        for path in self.pending.iterdir():
            if not INSTANCE.fullmatch(path.name):
                continue
            try:
                private_member(path)
                # Derive the exact original label, never accept a user-provided Docker id.
                scope = worker_scope(self.root / path.name, path.name)
                if (path / ("sspks-worker-" + scope)).is_dir():
                    self.add("containersRemoved", remove_scoped_containers(scope))
                shutil.rmtree(path)
                self.add("directoriesRemoved")
            except RECOVERY_ERRORS:
                self.add("cleanupErrors")

    def maintain(self):
        from sspks.sources.sspks_cache import maintain
        try:
            self.sweep()
            totals = maintain()
            for key in ("cacheBytesRemoved", "cacheHits", "cacheMisses"):
                self.add(key, totals.get(key, 0))
        except RECOVERY_ERRORS:
            self.add("cleanupErrors")

    def schedule(self):
        if not self._thread or not self._thread.is_alive():
            self._thread = threading.Thread(target=self.maintain, name="worker-reclamation", daemon=True)
            self._thread.start()

    def close(self):
        if self._thread:
            self._thread.join(timeout=2)
