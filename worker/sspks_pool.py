"""Run independently authenticated HTTP Worker processes under the existing service."""
from __future__ import annotations

import fcntl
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

from sspks_core import INSTALL_DIR


PREFIX = r"[a-z](?:[a-z0-9-]{0,27}[a-z0-9])?"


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


def spawn(name, directory):
    env = {**os.environ, "SPK_WORKER_NAME": name, "CREDENTIALS_DIRECTORY": str(directory)}
    for key in ("SPK_WORKER_POOL", "SPK_WORKER_PASSWORD", "SPK_WORKER_REGISTRATIONS"):
        env.pop(key, None)
    return subprocess.Popen([sys.executable, "-B", str(INSTALL_DIR / "build-worker.py")],
                            stdin=subprocess.DEVNULL, env=env)


def run_pool(directory, once=False):
    """A second launchd/systemd start must not create another set of pollers."""
    members = pool_members(directory)
    descriptor = os.open(directory, os.O_RDONLY | os.O_DIRECTORY | os.O_NOFOLLOW)
    try:
        try:
            fcntl.flock(descriptor, fcntl.LOCK_EX | fcntl.LOCK_NB)
        except BlockingIOError:
            return 0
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
            for child in children.values():
                if child.poll() is None:
                    child.terminate()
            for child in children.values():
                try:
                    child.wait(timeout=8)
                except subprocess.TimeoutExpired:
                    child.kill()
                    child.wait()
        finally:
            for sig, handler in old.items():
                signal.signal(sig, handler)
    return int(failed and once)
