"""Retire owned work only after the worker and any surviving build scripts release it."""
from __future__ import annotations

from contextlib import contextmanager
import fcntl
import os
from pathlib import Path
import re
import shutil
import stat
import subprocess
import threading
import time
from collections import deque

from sspks.sources.sspks_resources import private_directory
from sspks.sources.sspks_image_recovery import maintain_builder
from sspks.runtime import sspks_inventory as inventory
from sspks.runtime.sspks_workspace import managed_scope, remove_scoped_containers, worker_scope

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
        self._observed = None
        self._receipts = deque()
        self._command = None
        self._next_sample = 0

    def add(self, key, amount=1):
        with self._lock:
            self.counters[key] += amount

    def metrics(self):
        with self._lock:
            data = self.counters.copy()
        data["cleanupPending"] = sum(1 for item in self.pending.iterdir() if INSTANCE.fullmatch(item.name))
        return data

    @contextmanager
    def locked_workspace(self, directory):
        """Recompute trusted labels from the original path, even after the move to pending."""
        private_member(directory)
        original = self.root / directory.name
        # Old releases included the host name and install path. An unrecognizable
        # workspace can still contain a live lock, so preserve it for inspection.
        labels = {"sspks-worker-" + label: label for label in (
            managed_scope(original, directory.name), worker_scope(original, directory.name))}
        state = None
        for item in directory.iterdir():
            if item.name in ("pid", "worker-password") and stat.S_ISREG(item.lstat().st_mode):
                continue
            if state is not None or item.name not in labels:
                raise ValueError("Ambiguous or unrecognized instance workspace")
            private_member(item)
            state = item
        if state is None:
            # The member may have exited before creating its workspace.
            yield None
            return
        fd = os.open(state / "worker.lock", os.O_RDWR | os.O_CREAT | os.O_NOFOLLOW, 0o600)
        with os.fdopen(fd, "r+b") as lock:
            fcntl.flock(lock, fcntl.LOCK_EX | fcntl.LOCK_NB)
            yield labels[state.name]

    def stage(self, directory):
        # Caller holds the instance lock. A shell child can still own worker.lock after a crash.
        if directory.parent != self.root or not INSTANCE.fullmatch(directory.name):
            raise ValueError("Unexpected instance")
        with self.locked_workspace(directory):
            (directory / "worker-password").unlink(missing_ok=True)
            directory.rename(self.pending / directory.name)

    def sweep(self):
        for path in self.pending.iterdir():
            if not INSTANCE.fullmatch(path.name):
                continue
            try:
                with self.locked_workspace(path) as scope:
                    if scope is not None:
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
        if time.monotonic() >= self._next_sample:
            self._next_sample = time.monotonic() + 60
            self.refresh()
            try:
                maintain_builder()
            except RECOVERY_ERRORS:
                self.add("cleanupErrors")

    def refresh(self):
        snapshot = inventory.sample(self)
        with self._lock:
            if self._observed is None or snapshot["sampledAt"] >= self._observed["sampledAt"]:
                self._observed = snapshot

    def observation(self):
        with self._lock:
            return self._observed, self._receipts[0] if self._receipts else None

    def acknowledge(self, sent, command):
        """A failed /pool POST leaves the exact same receipt queued for the next heartbeat."""
        with self._lock:
            if sent and self._receipts and self._receipts[0] is sent:
                self._receipts.popleft()
            if not isinstance(command, dict):
                return
            if self._command and self._command.is_alive():
                self._receipts.append(dict(id=command.get("id"), imageId=command.get("imageId"), state="BLOCKED"))
                return
            self._command = threading.Thread(target=self.execute, args=(command,), name="docker-reclaim", daemon=True)
            self._command.start()

    def execute(self, command):
        receipt = inventory.reclaim(self, command)
        if receipt["state"] == "SUCCEEDED":
            self.refresh()
        with self._lock:
            self._receipts.append(receipt)

    def schedule(self):
        if not self._thread or not self._thread.is_alive():
            self._thread = threading.Thread(target=self.maintain, name="worker-reclamation", daemon=True)
            self._thread.start()

    def close(self):
        if self._thread:
            self._thread.join(timeout=2)
        if self._command:
            self._command.join(timeout=2)
