"""Private workspace lifecycle, preflight and container cleanup."""

from __future__ import annotations

import fcntl
import hashlib
import os
import re
import shutil
import stat
import subprocess
import sys
import tempfile
import time
from decimal import Decimal
from functools import lru_cache
from pathlib import Path

from sspks.runtime.sspks_core import (
    CONTAINER_SCOPE_LABEL,
    INSTALL_DIR,
)
from sspks.runtime.sspks_monitor import memory, system_name


class PreflightFailure(RuntimeError):
    def __init__(self, state, message, **measurements):
        super().__init__(message)
        self.check = {"state": state, **measurements}


@lru_cache(maxsize=1)
def check_archive_runtime(script, path, target):
    """Cache only success for this Worker runtime. Retry failures on the next poll."""
    try:
        subprocess.run(
            [str(script), "--check-runtime"],
            env={"PATH": path, "SPK_WORKER_TARGET_PLATFORM": target, "SPK_HOST_PYTHON": sys.executable,
                 "GIT_CONFIG_NOSYSTEM": "1", "GIT_CONFIG_GLOBAL": "/dev/null"},
            stdin=subprocess.DEVNULL, stdout=subprocess.DEVNULL, timeout=10, check=True,
        )
    except (OSError, subprocess.SubprocessError) as error:
        raise PreflightFailure("BUILD_TOOLS_UNAVAILABLE",
                               "Git archive runtime check failed; no build task was claimed") from error


def check_build_environment():
    """Keep tasks queued when the worker cannot start a build."""
    if os.geteuid() == 0:
        raise PreflightFailure("ROOT_ACCOUNT", "Run the build worker under its dedicated non-root account")
    if not os.access(INSTALL_DIR / "build-spk.sh", os.X_OK) or not all(
        (INSTALL_DIR / "sspks/build" / name).is_file() for name in ("sspks_inputs.sh", "sspks_containers.sh", "sspks_outputs.sh", "sspks_tools.sh")
    ):
        raise PreflightFailure("BUILD_TOOLS_UNAVAILABLE", "The build script is missing or not executable")
    check_archive_runtime(INSTALL_DIR / "build-spk.sh", os.environ["PATH"],
                          os.environ.get("SPK_WORKER_TARGET_PLATFORM", "linux/amd64"))
    cache_root = os.environ.get("SPK_WORKER_DEPENDENCY_ROOT")
    if cache_root and not Path(cache_root).is_dir():
        raise PreflightFailure("DEPENDENCY_CACHE_UNAVAILABLE", "The configured dependency cache root is missing; no build task was claimed")
    try:
        subprocess.run(
            ["docker", "version", "--format", "{{.Server.Version}}"],
            stdout=subprocess.DEVNULL,
            timeout=10,
            check=True,
        )
    except (OSError, subprocess.SubprocessError) as error:
        raise PreflightFailure("DOCKER_UNAVAILABLE", "Docker is unavailable; no build task was claimed") from error


def worker_scope(base, account):
    identity = f"{os.uname().nodename}\n{os.getuid()}\n{INSTALL_DIR}\n{base}"
    # Keep the original scope for the default worker so upgrades can recover its attempts.
    if account != "spk-worker":
        identity += "\n" + account
    return hashlib.sha256(identity.encode()).hexdigest()[:24]


def managed_scope(base, account):
    """A managed instance survives host renames and changes to the runtime install path."""
    identity = f"managed\n{os.getuid()}\n{base}\n{account}"
    return hashlib.sha256(identity.encode()).hexdigest()[:24]


def worker_state():
    """Use a private state directory and stable ownership label for this worker."""
    # A managed identity owns its state until it drains. Shared caches and host
    # measurements still use their normal paths outside the instance directory.
    instance = os.environ.get("SPK_WORKER_INSTANCE_ROOT")
    base = Path(instance or tempfile.gettempdir()).resolve()
    account = os.environ.get("SPK_WORKER_NAME", "spk-worker")
    scope = managed_scope(base, account) if instance else worker_scope(base, account)
    state = base / f"sspks-worker-{scope}"
    state.mkdir(mode=0o700, exist_ok=True)
    metadata = state.lstat()
    if not stat.S_ISDIR(metadata.st_mode) or metadata.st_uid != os.getuid() or metadata.st_mode & 0o077:
        raise PreflightFailure("WORKSPACE_UNAVAILABLE", "Worker state must be a private directory owned by the worker")
    return state, scope


def remove_scoped_containers(scope):
    """Remove containers belonging to this worker workspace."""
    if not re.fullmatch(r"[a-f0-9]{24}", scope):
        raise ValueError("Invalid worker label")
    found = subprocess.run(
        ["docker", "ps", "--all", "--quiet", "--no-trunc",
         "--filter", f"label={CONTAINER_SCOPE_LABEL}={scope}"],
        capture_output=True, text=True, timeout=10, check=True,
    )
    containers = found.stdout.split()
    if any(not re.fullmatch(r"[0-9a-f]{64}", item) for item in containers):
        raise RuntimeError("Docker returned an invalid container identifier")
    for container in containers:
        inspected = subprocess.run(
            ["docker", "container", "inspect", "--format",
             '{{index .Config.Labels "' + CONTAINER_SCOPE_LABEL + '"}} {{.State.Status}}', container],
            capture_output=True, text=True, timeout=5, check=True,
        ).stdout.strip()
        if inspected not in {f"{scope} {state}" for state in ("exited", "created", "dead")}:
            raise RuntimeError("Unverified or active Worker container; preserving its workspace")
        subprocess.run(["docker", "rm", "-v", container],
                       stdout=subprocess.DEVNULL, timeout=15, check=True)
    return len(containers)


def remove_interrupted_work(state, scope):
    """Remove containers and workspaces left by an earlier process in this scope."""
    remove_scoped_containers(scope)
    from sspks.build.sspks_steps import prune_layer_cache
    root = state / "layers"
    if root.is_dir() and time.time() - root.stat().st_mtime > 3600:
        try:
            prune_layer_cache(root, int(os.environ.get("SPK_WORKER_LAYER_CACHE_MIB", "4096")) * 1024**2)
            os.utime(root)
        except (OSError, ValueError):
            pass
    for workspace in state.glob("attempt-*"):
        if workspace.is_dir() and not workspace.is_symlink():
            shutil.rmtree(workspace)


def minimum_workspace_bytes():
    configured = os.environ.get("SPK_WORKER_MIN_FREE_BYTES", str(2 * 1024**3))
    if not re.fullmatch(r"[0-9]{1,19}", configured) or not 1 <= int(configured) <= 2**63 - 1:
        raise ValueError("SPK_WORKER_MIN_FREE_BYTES must be a positive byte count")
    return int(configured)


def check_workspace_capacity(state):
    """Keep queued work available when the worker disk is too full."""
    try:
        minimum = minimum_workspace_bytes()
    except ValueError as error:
        raise PreflightFailure("INVALID_CONFIGURATION", str(error)) from error
    free = shutil.disk_usage(state).free
    if free < minimum:
        raise PreflightFailure("DISK_LOW", "Insufficient free space in the worker workspace; no build task was claimed",
                               freeBytes=free, minimumFreeBytes=minimum)
    return free, minimum


def available_memory_bytes():
    _, available = memory(system_name())
    if available is None:
        raise ValueError("Host memory availability is unknown")
    return available


def check_memory_capacity(reserve=0):
    """Apply the stricter of the host reserve and the current claim's approved minimum."""
    configured = os.environ.get("SPK_WORKER_MIN_AVAILABLE_MEMORY_BYTES", "0")
    if not re.fullmatch(r"[0-9]{1,19}", configured) or int(configured) > 2**63 - 1:
        raise PreflightFailure("INVALID_CONFIGURATION", "SPK_WORKER_MIN_AVAILABLE_MEMORY_BYTES must be a nonnegative byte count")
    minimum = max(reserve, int(configured))
    if minimum == 0:
        return {}
    try:
        available = available_memory_bytes()
    except (OSError, ValueError) as error:
        raise PreflightFailure("MEMORY_UNAVAILABLE", "Available host memory is unknown; no build task was claimed") from error
    measurements = {"availableMemoryBytes": available, "minimumAvailableMemoryBytes": minimum}
    if available < minimum:
        raise PreflightFailure("MEMORY_LOW", "Insufficient available host memory; no build task was claimed", **measurements)
    return measurements


def _docker_bytes(value):
    # Docker's summary uses rounded SI units, sometimes with a percentage suffix.
    match = re.fullmatch(r"([0-9]{1,16}(?:\.[0-9]{1,12})?)\s*([kKMGTPE]?)B(?: \([0-9]{1,3}%\))?", value)
    if not match:
        raise ValueError("Unrecognized Docker size")
    exponent = ("", "K", "M", "G", "T", "P", "E").index(match[2].upper())
    size = Decimal(match[1]) * (1000 ** exponent)
    if size > 2**53 - 1 or size != int(size):
        raise ValueError("Docker size outside report range")
    return int(size)


def _docker_summary(output):
    summary = {}
    for line in output.splitlines():
        kind, total, reclaimable = line.split("\t")
        if kind not in ("Images", "Build Cache"):
            continue
        if kind in summary:
            raise ValueError("Duplicate Docker category")
        summary[kind] = (_docker_bytes(total), reclaimable)
    if len(summary) != 2:
        raise ValueError("Incomplete Docker summary")
    cache, reclaimable = summary["Build Cache"]
    estimate = _docker_bytes(reclaimable)
    return {"imageBytes": summary["Images"][0], "cacheBytes": cache,
            "reclaimableBytes": estimate if estimate <= cache else None}


def docker_storage(state):
    """Report only aggregates. This opt-in probe must never change eligibility for a build."""
    if os.environ.get("SPK_WORKER_DOCKER_USAGE") != "1":
        return {}
    try:
        # Share the rate limit across polls and process restarts under the worker lock.
        marker = state / ".docker-usage"
        if not marker.is_symlink() and marker.is_file() and 0 <= time.time() - marker.stat().st_mtime < 300:
            return {"docker": {"status": "DEFERRED"}}
        marker.unlink(missing_ok=True)
        marker.touch(mode=0o600, exist_ok=False)
        engine = subprocess.run(
            ["docker", "info", "--format", "{{.ID}}"],
            stdout=subprocess.PIPE, stderr=subprocess.DEVNULL, check=True, timeout=2,
        ).stdout.decode("ascii").strip()
        if not re.fullmatch(r"[A-Za-z0-9:-]{16,128}", engine):
            raise ValueError("Unexpected Docker engine ID")
        summary = subprocess.run(
            ["docker", "system", "df", "--format", "{{.Type}}\t{{.Size}}\t{{.Reclaimable}}"],
            stdout=subprocess.PIPE, stderr=subprocess.DEVNULL, check=True, timeout=4,
        ).stdout.decode("ascii")
        return {"docker": {"status": "READY", "engine": hashlib.sha256(engine.encode()).hexdigest(),
                           **_docker_summary(summary)}}
    except subprocess.TimeoutExpired:
        return {"docker": {"status": "TIMEOUT"}}
    except (OSError, subprocess.SubprocessError):
        return {"docker": {"status": "UNAVAILABLE"}}
    except ValueError:
        return {"docker": {"status": "UNSUPPORTED"}}


def in_worker_workspace(run, report):
    """Prepare and lock a private workspace before accepting a build."""
    try:
        state, scope = worker_state()
        lock = os.open(state / "worker.lock", os.O_RDWR | os.O_CREAT | os.O_NOFOLLOW, 0o600)
    except PreflightFailure as error:
        report(error.check)
        raise
    except OSError as error:
        failure = PreflightFailure("WORKSPACE_UNAVAILABLE", "Worker state or lock is unavailable")
        report(failure.check)
        raise failure from error
    with os.fdopen(lock, "r+b") as handle:
        try:
            fcntl.flock(handle, fcntl.LOCK_EX | fcntl.LOCK_NB)
        except BlockingIOError:
            return
        except OSError as error:
            failure = PreflightFailure("WORKSPACE_UNAVAILABLE", "Worker state lock is unavailable")
            report(failure.check)
            raise failure from error
        try:
            check_build_environment()
            remove_interrupted_work(state, scope)
            free, minimum = check_workspace_capacity(state)
            memory = check_memory_capacity()
            workspace = tempfile.TemporaryDirectory(prefix="attempt-", dir=state)
        except PreflightFailure as error:
            if error.check["state"] in ("DISK_LOW", "MEMORY_LOW", "MEMORY_UNAVAILABLE"):
                error.check.update(docker_storage(state))
            elif error.check["state"] == "DOCKER_UNAVAILABLE" and os.environ.get("SPK_WORKER_DOCKER_USAGE") == "1":
                error.check["docker"] = {"status": "UNAVAILABLE"}
            report(error.check)
            raise
        except (OSError, RuntimeError, subprocess.SubprocessError) as error:
            failure = PreflightFailure("WORKSPACE_UNAVAILABLE", "Unable to prepare or clean the worker workspace")
            report(failure.check)
            raise failure from error
        with workspace as directory:
            report({"state": "READY", "freeBytes": free, "minimumFreeBytes": minimum, **memory, **docker_storage(state)})
            run(Path(directory), handle.fileno())
