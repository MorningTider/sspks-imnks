"""Run independently authenticated HTTP Worker processes under the existing service."""
from __future__ import annotations

import fcntl
import hashlib
import json
import os
from pathlib import Path
import re
import secrets
import shutil
import signal
import stat
import subprocess
import sys
import tempfile
import time

from sspks.runtime.sspks_core import INSTALL_DIR
from sspks.runtime.sspks_inventory import payload as inventory_payload
from sspks.runtime.sspks_monitor import host_id
from sspks.runtime.sspks_reclamation import Reclaimer, INSTANCE
from sspks.sources.sspks_resources import private_directory
from sspks.runtime.sspks_transport import WorkerApiError, request
from sspks.runtime.sspks_workspace import PreflightFailure


PREFIX = r"[a-z](?:[a-z0-9-]{0,27}[a-z0-9])?"
POLL_SECONDS = 5
CONTROL_ERRORS = (WorkerApiError, OSError, ValueError, KeyError, subprocess.SubprocessError)


def installed_revision():
    """Capture this manager's installed release once, before any directory swap."""
    try:
        source = INSTALL_DIR / "revision"
        if not source.is_symlink() and source.is_file() and source.stat().st_size <= 65:
            value = source.read_text(encoding="ascii").strip()
            if re.fullmatch(r"[a-f0-9]{40}", value):
                return value
    except (OSError, UnicodeError):
        pass
    return None


def installed_manifest():
    """Hash the installed runtime inventory in manifest order. Never scan credentials or workspace files."""
    try:
        manifest = INSTALL_DIR / "runtime.list"
        if manifest.is_symlink() or not manifest.is_file() or manifest.stat().st_size > 128 * 1024:
            return None
        names = manifest.read_text(encoding="ascii").splitlines()
        if not names or len(names) != len(set(names)):
            return None
        digest = hashlib.sha256()
        for name in names:
            if not re.fullmatch(r"(sspks/([a-z_]+/)?)?[a-zA-Z0-9_-]+[.](py|sh|json|png|cjs)", name):
                return None
            path = INSTALL_DIR / name
            if not path.is_file() or path.resolve() != path or path.stat().st_size > 32 * 1024 ** 2:
                return None
            digest.update(hashlib.sha256(path.read_bytes()).hexdigest().encode("ascii"))
            digest.update(b"  " + name.encode("ascii") + b"\n")
        return digest.hexdigest()
    except (OSError, UnicodeError, RuntimeError):
        return None


RUNTIME_REVISION = installed_revision()
RUNTIME_MANIFEST = installed_manifest()


def init_manager(directory, name):
    """Only the pool manager is registered at deployment time."""
    if not re.fullmatch(PREFIX, name) or name == "spk-worker" or INSTANCE.fullmatch(name):
        raise ValueError("Use a distinct 1 to 29 character lowercase pool name")
    if not directory.is_absolute() or directory.exists() or directory.is_symlink():
        raise ValueError("Use a new absolute directory for the pool manager")
    temporary = Path(tempfile.mkdtemp(dir=directory.parent, prefix=".sspks-manager-"))
    try:
        secret = secrets.token_hex(32)
        for filename, value in (("manager-name", name), ("manager-password", secret),
                                ("registrations.env", f"export SPK_POOL_MANAGERS={name}={secret}")):
            with os.fdopen(os.open(temporary / filename, os.O_WRONLY | os.O_CREAT | os.O_EXCL, 0o600), "w") as stream:
                stream.write(value + "\n")
        temporary.rename(directory)
    except BaseException:
        shutil.rmtree(temporary)
        raise


def manager_credentials(directory):
    if not directory.is_absolute():
        raise ValueError("Use an absolute pool manager directory")
    owned(directory, True)
    for filename in ("manager-name", "manager-password"):
        owned(directory / filename, False)
    name = (directory / "manager-name").read_text(encoding="ascii").strip()
    password = (directory / "manager-password").read_text(encoding="ascii").strip()
    if (not re.fullmatch(PREFIX, name) or name == "spk-worker" or INSTANCE.fullmatch(name)
            or not re.fullmatch("[a-f0-9]{64}", password)):
        raise ValueError("Invalid pool manager credentials")
    return name, password


def init_pool(directory, count, prefix="worker"):
    """Generate a new private directory. Never overwrite credentials during upgrades."""
    if not re.fullmatch(PREFIX, prefix):
        raise ValueError("Use a 1 to 29 character lowercase Worker prefix, e.g. mac-east")
    if not 1 <= count <= 16 or not directory.is_absolute() or directory.exists() or directory.is_symlink():
        raise ValueError("Use a new absolute directory and 1 to 16 Worker instances")
    temporary = Path(tempfile.mkdtemp(dir=directory.parent, prefix=".sspks-pool-"))
    try:
        registrations = []
        for number in range(1, count + 1):
            name = f"{prefix}-{number}"
            credential = secrets.token_hex(32)
            folder = temporary / name
            folder.mkdir(mode=0o700)
            path = folder / "worker-password"
            path.write_text(credential + "\n", encoding="ascii")
            path.chmod(0o600)
            registrations.append(f"{name}={credential}")
        env = temporary / "registrations.env"
        env.write_text("export SPK_WORKER_REGISTRATIONS=" + ",".join(registrations) + "\n", encoding="ascii")
        env.chmod(0o600)
        temporary.rename(directory)
    except BaseException:
        shutil.rmtree(temporary)
        raise


def owned(path, directory):
    info = path.lstat()
    correct_type = stat.S_ISDIR(info.st_mode) if directory else stat.S_ISREG(info.st_mode) and info.st_nlink == 1
    if not correct_type or info.st_uid != os.getuid() or info.st_mode & 0o077:
        raise ValueError("Use private Worker-owned credentials")


def pool_members(directory):
    if not directory.is_absolute():
        raise ValueError("Worker pool needs an absolute directory")
    owned(directory, True)
    members = {}
    observed = set()
    prefix = None
    for folder in sorted(directory.iterdir()):
        if folder.name == "registrations.env":
            continue
        match = re.fullmatch(f"({PREFIX})-([1-9]|1[0-6])", folder.name)
        if not match or (prefix and prefix != match[1]):
            raise ValueError("Invalid Worker pool member")
        prefix = match[1]
        owned(folder, True)
        password = folder / "worker-password"
        owned(password, False)
        credential = password.read_text(encoding="ascii").strip()
        if not re.fullmatch("[a-f0-9]{64}", credential) or credential in observed:
            raise ValueError("Each Worker needs a different valid credential")
        observed.add(credential)
        members[folder.name] = folder
    if not members:
        raise ValueError("Worker pool needs at least one registered member")
    return members


def spawn(name, directory, instance_lock=None):
    env = {**os.environ, "SPK_WORKER_NAME": name, "CREDENTIALS_DIRECTORY": str(directory)}
    for key in ("SPK_WORKER_POOL", "SPK_WORKER_PASSWORD", "SPK_WORKER_REGISTRATIONS",
                "SPK_POOL_MANAGERS", "SPK_WORKER_POOL_MODE", "SPK_WORKER_INSTANCE_ROOT"):
        env.pop(key, None)
    command = [sys.executable, "-B", str(INSTALL_DIR / "build-worker.py")]
    if instance_lock is not None:
        env["SPK_WORKER_INSTANCE_ROOT"] = str(directory)
        command.extend(("--managed-member", str(os.getpid()), str(instance_lock)))
    return subprocess.Popen(command, stdin=subprocess.DEVNULL, env=env,
                            pass_fds=() if instance_lock is None else (instance_lock,))


def run_pool(directory, once=False, capacity=None):
    """A second launchd/systemd start must not create another set of pollers."""
    mode = os.getenv("SPK_WORKER_POOL_MODE", "fixed")
    if mode not in ("fixed", "managed") or (mode == "managed" and once):
        raise ValueError("Use fixed or managed pool mode. --once is limited to fixed pools")
    if mode == "managed":
        manager = ManagedPool(directory, capacity)
    else:
        members = pool_members(directory)
    descriptor = os.open(directory, os.O_RDONLY | os.O_DIRECTORY | os.O_NOFOLLOW)
    try:
        try:
            fcntl.flock(descriptor, fcntl.LOCK_EX | fcntl.LOCK_NB)
        except BlockingIOError:
            return 0
        if mode == "managed":
            return manager.run()
        return supervise(members, once)
    finally:
        os.close(descriptor)


def supervise(members, once):
    """SIGUSR1 drains the pool. SIGTERM and SIGINT still stop running children."""
    stopping = draining = False

    def handle_signal(number, frame):
        # A handler may interrupt a wait or another handler. Never take a lock here.
        nonlocal stopping, draining
        if number == signal.SIGUSR1:
            draining = True
        else:
            stopping = True

    old = {}
    children = {}
    now = time.monotonic()
    due = {name: now if once else now + 5 * index / len(members) for index, name in enumerate(members)}
    failed = False
    try:
        for sig in (signal.SIGINT, signal.SIGTERM, signal.SIGUSR1):
            old[sig] = signal.signal(sig, handle_signal)
        while not stopping:
            if draining:
                due.clear()
            for name, process in list(children.items()):
                status = process.poll()
                if status is None:
                    continue
                if status:
                    print(f"{name} exited with status {status}", file=sys.stderr, flush=True)
                    failed = True
                children.pop(name)
                if not once and not draining:
                    due[name] = time.monotonic() + (15 if status else 5)
            if not children and not due:
                break
            for name, when in list(due.items()):
                if when <= time.monotonic() and not stopping and not draining:
                    children[name] = spawn(name, members[name])
                    due.pop(name)
            time.sleep(.25)
    finally:
        try:
            stop_children(children)
        finally:
            for sig, handler in old.items():
                signal.signal(sig, handler)
    return int(failed and once)


def stop_children(children):
    """Force only during service shutdown. Never use this path for scaling down."""
    for child in children.values():
        if child.poll() is None:
            child.terminate()
    for child in children.values():
        try:
            child.wait(timeout=8)
        except subprocess.TimeoutExpired:
            child.kill()
            child.wait()


def managed_member(parent, descriptor, poll):
    """Wait for real work in one process. Drain without cancelling an in-flight lease."""
    os.set_inheritable(descriptor, False)
    retiring = False

    def drain(*_):
        nonlocal retiring
        retiring = True

    def active():
        # A manager that died cannot authorize another poll.
        return not retiring and os.getppid() == parent

    signal.signal(signal.SIGUSR1, drain)
    while active():
        try:
            poll(active)
        except PreflightFailure as error:
            # The health report has already blocked admission. Resource pressure
            # is not a broken identity and must not trigger a replacement loop.
            if error.check["state"] not in ("DISK_LOW", "MEMORY_LOW", "MEMORY_UNAVAILABLE", "DOCKER_UNAVAILABLE"):
                raise
        until = time.monotonic() + POLL_SECONDS
        while active() and time.monotonic() < until:
            time.sleep(.25)


class ManagedPool:
    """Reconcile an authenticated desired set with actual OS processes, including the empty set."""

    def __init__(self, directory, capacity):
        self.name, self.password = manager_credentials(directory)
        self.capacity = capacity
        key = hashlib.sha256(os.fsencode(directory.resolve())).hexdigest()[:24]
        self.root = private_directory(Path(tempfile.gettempdir()).resolve() / f"sspks-instances-{os.getuid()}-{key}")
        self.children = {}
        self.retiring = set()
        self.draining = self.stopping = False
        self.next_warning = 0
        self.failed = set()
        self.cleanup = Reclaimer(self.root)
        self.next_maintenance = 0

    def warn(self, error):
        if time.monotonic() >= self.next_warning:
            detail = f"HTTP {error.status}" if isinstance(error, WorkerApiError) else type(error).__name__
            print(f"Worker pool reconciliation postponed ({detail})", file=sys.stderr, flush=True)
            self.next_warning = time.monotonic() + 60

    def start(self, name):
        directory = self.root / name
        directory.mkdir(mode=0o700)
        lock = os.open(directory, os.O_RDONLY | os.O_DIRECTORY | os.O_NOFOLLOW)
        try:
            # Keep this lock through exec. A new manager must not erase a surviving busy member.
            fcntl.flock(lock, fcntl.LOCK_EX | fcntl.LOCK_NB)
            secret = secrets.token_hex(32)
            fd = os.open(directory / "worker-password", os.O_WRONLY | os.O_CREAT | os.O_EXCL, 0o600)
            with os.fdopen(fd, "w", encoding="ascii") as credential:
                credential.write(secret + "\n")
            request(self.password, "/pool/provision", [f"hostId={host_id()}", f"name={name}"],
                    timeout=5, name=self.name, instance_password=secret)
            if self.draining or self.stopping:
                return
            child = spawn(name, directory, lock)
            self.children[name] = child
            pid = os.open(directory / "pid", os.O_WRONLY | os.O_CREAT | os.O_EXCL, 0o600)
            with os.fdopen(pid, "w", encoding="ascii") as marker:
                marker.write(str(child.pid))
        finally:
            os.close(lock)
            if name not in self.children:
                shutil.rmtree(directory)

    def inventory(self):
        """Reap exited members before reporting. Never adopt or signal an unverified PID."""
        for name, child in list(self.children.items()):
            status = child.poll()
            if status is not None:
                self.children.pop(name)
                self.retiring.discard(name)
                if status and not self.stopping:
                    self.failed.add(name)
                    self.warn(ChildProcessError())
        running = {name: child.pid for name, child in self.children.items()}
        for directory in self.root.iterdir():
            if not INSTANCE.fullmatch(directory.name) or directory.name in self.children:
                continue
            try:
                owned(directory, True)
                lock = os.open(directory, os.O_RDONLY | os.O_DIRECTORY | os.O_NOFOLLOW)
                try:
                    try:
                        fcntl.flock(lock, fcntl.LOCK_EX | fcntl.LOCK_NB)
                    except BlockingIOError:
                        owned(directory / "pid", False)
                        pid = int((directory / "pid").read_text(encoding="ascii"))
                        if not 0 < pid <= 999999999:
                            raise ValueError("Invalid process marker")
                        running[directory.name] = pid
                        continue
                    self.cleanup.stage(directory)
                    self.next_maintenance = 0
                finally:
                    os.close(lock)
            except BlockingIOError:
                # A surviving subprocess still owns the workspace. Retry on next inventory.
                continue
            except CONTROL_ERRORS as error:
                self.cleanup.add("cleanupErrors")
                self.warn(error)
        return running

    def retire(self, wanted):
        for name in self.children.keys() - wanted - self.retiring:
            self.children[name].send_signal(signal.SIGUSR1)
            self.retiring.add(name)

    def reconcile(self, running):
        values = self.capacity()
        fields = [f"hostId={host_id()}", "processes=" + ",".join(f"{k}:{v}" for k, v in sorted(running.items()))]
        fields.extend(f"{k}={v}" for k, v in values.items() if k != "resources")
        fields.append("resources=" + json.dumps(values["resources"], separators=(",", ":")))
        if RUNTIME_REVISION:
            fields.append("runtimeRevision=" + RUNTIME_REVISION)
        if RUNTIME_MANIFEST:
            fields.append("runtimeManifest=" + RUNTIME_MANIFEST)
        metrics = self.cleanup.metrics()
        metrics["failed"] = sorted(self.failed)
        fields.append("metrics=" + json.dumps(metrics, separators=(",", ":")))
        inventory, receipt = self.cleanup.observation()
        if inventory:
            fields.append("dockerInventory=" + inventory_payload(inventory))
        if receipt:
            fields.append("dockerReclaimResult=" + json.dumps(receipt, separators=(",", ":")))
        result = request(self.password, "/pool", fields, timeout=5, name=self.name)
        names = result.get("enabled") if isinstance(result, dict) else None
        if (not isinstance(names, list) or len(names) > 16
                or any(not isinstance(n, str) or not INSTANCE.fullmatch(n) for n in names)
                or len(names) != len(set(names))):
            raise ValueError("Invalid Worker process policy")
        policy = {}
        for field, key, minimum, maximum, fallback in (
            ("cacheLimitMiB", "SPK_CACHE_LIMIT_MIB", 256, 1048576, 4096),
            ("cacheRetentionDays", "SPK_CACHE_RETENTION_DAYS", 1, 365, 7),
        ):
            value = result.get(field, fallback)
            if type(value) is not int or not minimum <= value <= maximum:
                raise ValueError("Invalid cache policy")
            policy[key] = str(value)
        if any(os.environ.get(key) != value for key, value in policy.items()):
            os.environ.update(policy)
            self.next_maintenance = 0
        self.failed.clear()
        self.cleanup.acknowledge(receipt, result.get("dockerReclaim"))
        self.retire(set(names))
        if values.get("state") != "READY":
            return
        for name in names:
            if self.stopping or self.draining:
                break
            if name in running or (self.cleanup.pending / name).exists() or (self.root / name).exists():
                continue
            try:
                self.start(name)
            except CONTROL_ERRORS as error:
                # Report individual failures even if other members were provisioned successfully.
                self.failed.add(name)
                self.warn(error)

    def run(self):
        os.environ["SPK_CACHE_POOL"] = self.name

        def handle_signal(number, frame):
            if number == signal.SIGUSR1:
                self.draining = True
            else:
                self.stopping = True

        old = {sig: signal.signal(sig, handle_signal)
               for sig in (signal.SIGUSR1, signal.SIGTERM, signal.SIGINT)}
        next_check = 0
        watch_exits = ()
        try:
            while not self.stopping:
                if self.draining:
                    self.retire(set())
                if (self.draining or time.monotonic() >= next_check
                        or any(child.poll() is not None for child in watch_exits)):
                    # A confirmed exit wakes the normal inventory path. On failure wait a full poll.
                    watch_exits = ()
                    try:
                        running = self.inventory()
                        if self.draining:
                            if not running:
                                break
                        else:
                            self.reconcile(running)
                            watch_exits = tuple(self.children[name] for name in self.retiring)
                    except CONTROL_ERRORS as error:
                        self.warn(error)
                    if time.monotonic() >= self.next_maintenance:
                        self.cleanup.schedule()
                        self.next_maintenance = time.monotonic() + 30
                    next_check = time.monotonic() + POLL_SECONDS
                time.sleep(.25)
        finally:
            try:
                stop_children(self.children)
                self.inventory()
                self.cleanup.schedule()
                self.cleanup.close()
            finally:
                for sig, handler in old.items():
                    signal.signal(sig, handler)
        return 0
