"""Via trusted SSH stdin only. The server appends check(device), install(...) or collector(...)."""
import base64
import contextlib
import errno
import fcntl
import hashlib
import http.client
import importlib.util
import json
import os
from pathlib import Path
import re
import signal
import socket
import ssl
import stat
import subprocess
import sys
import tempfile


def storage_error(error):
    # Return only a fixed status, never a remote path or the original exception.
    if error.errno in (errno.EEXIST, errno.EISDIR, errno.ENOTDIR, errno.ELOOP):
        return 23
    if error.errno in (errno.EACCES, errno.EPERM):
        return 25
    if error.errno == errno.EROFS:
        return 26
    if error.errno in (errno.ENOSPC, errno.EDQUOT):
        return 27
    return 28


def writable(path):
    volume = os.statvfs(path)
    if volume.f_flag & os.ST_RDONLY:
        raise SystemExit(26)
    if not os.access(path, os.W_OK | os.X_OK):
        raise SystemExit(25)
    if (volume.f_blocks and not volume.f_bavail) or (volume.f_files and not volume.f_favail):
        raise SystemExit(27)


def secure_empty(path, info, parent, is_base, allowed):
    # Only remove group/other permissions. Never grant owner access or clear special bits.
    if info.st_mode & 0o7700 != 0o700:
        raise SystemExit(11)
    fd = os.open(path, os.O_RDONLY | os.O_DIRECTORY | os.O_NOFOLLOW)
    try:
        def verify(mode):
            opened = os.fstat(fd)
            if (not os.path.samestat(info, opened) or opened.st_uid != os.getuid()
                    or not stat.S_ISDIR(opened.st_mode) or stat.S_IMODE(opened.st_mode) != mode):
                raise SystemExit(11)
            with os.scandir(fd) as entries:
                if next(entries, None) is not None:
                    raise SystemExit(11)
            # Only HOME is allowed to be a symlink, even if a replacement points to the same inode.
            current_parent = os.stat(path.parent, follow_symlinks=is_base)
            named = path.lstat()
            if stat.S_ISLNK(current_parent.st_mode) or stat.S_ISLNK(named.st_mode):
                raise SystemExit(29)
            if not is_base and (current_parent.st_uid != os.getuid() or current_parent.st_mode & 0o077):
                raise SystemExit(11)
            if (not os.path.samestat(parent, current_parent) or not os.path.samestat(opened, named)
                    or named.st_uid != opened.st_uid or named.st_mode != opened.st_mode):
                raise SystemExit(11)

        verify(stat.S_IMODE(info.st_mode))
        if not allowed:
            writable(path)
            raise SystemExit(30 if is_base else 31)
        os.fchmod(fd, 0o700)
        verify(0o700)
    finally:
        os.close(fd)


def state_directory(device, create=False, repair_empty=False, read_only=False):
    if not re.fullmatch(r"[0-9a-f]{8}(?:-[0-9a-f]{4}){3}-[0-9a-f]{12}", device):
        raise SystemExit(12)
    home = Path(os.environ.get("HOME", ""))
    if not home.is_absolute() or home == home.parent:
        raise SystemExit(22)
    # DSM can link homes to a volume. Follow HOME, but never either Agent directory.
    try:
        home_info = home.stat()
        if not stat.S_ISDIR(home_info.st_mode):
            raise SystemExit(22)
    except OSError as error:
        if error.errno in (errno.ENOENT, errno.ENOTDIR, errno.ELOOP):
            raise SystemExit(22)
        raise
    if not os.access(home, os.X_OK):
        raise SystemExit(25)
    base = home / ".sspks-agent"
    directory = base / device
    parent = home_info
    for path in (base, directory):
        created = False
        try:
            info = path.lstat()
        except FileNotFoundError:
            if read_only:
                return None
            writable(path.parent)
            if not create:
                return None
            # A concurrent creator must never qualify for automatic repair.
            path.mkdir(mode=0o700)
            created = True
            info = path.lstat()
        if stat.S_ISLNK(info.st_mode):
            raise SystemExit(29)
        if not stat.S_ISDIR(info.st_mode):
            raise SystemExit(23)
        if info.st_uid != os.getuid():
            raise SystemExit(24)
        if os.path.samestat(home_info, info) or os.path.samestat(parent, info):
            raise SystemExit(11)
        if info.st_mode & 0o077:
            secure_empty(path, info, parent, is_base=path == base, allowed=create and (created or repair_empty))
        if not os.access(path, os.X_OK):
            raise SystemExit(25)
        parent = info
    if not read_only:
        writable(directory)
    return directory


def check(device):
    """Read-only preflight. A missing directory only needs a writable parent."""
    try:
        state_directory(device)
    except OSError as error:
        raise SystemExit(storage_error(error))


def replace(path, text):
    # Never follow or truncate old links, even on a retry.
    fd, temporary = tempfile.mkstemp(dir=path.parent)
    try:
        with os.fdopen(fd, "w", encoding="utf-8") as stream:
            stream.write(text)
        os.replace(temporary, path)
    finally:
        Path(temporary).unlink(missing_ok=True)


def load_agent(program):
    spec = importlib.util.spec_from_file_location("sspks_agent", program)
    agent = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(agent)
    return agent


def configure(data, directory, runner):
    program = directory / "sspks_agent.py"
    current = directory / "agent.json"
    pending = directory / "pending.json"
    config = {"device": data["device"], "url": data["url"], "ca": None}
    if not data["code"] and not (current.is_file() or pending.is_file()):
        raise SystemExit(12)
    replace(program, data["agent"])
    replace(directory / "inventory.sh", data["inventory"])
    agent = load_agent(program)
    try:
        agent.endpoint(config)
        with agent.locked(directory):
            for path in (current, pending):
                if path.exists():
                    old = agent.read_state(path)
                    if old["device"] != config["device"] or old["url"] != config["url"]:
                        raise SystemExit(12)
            if data["ca"]:
                ca = directory / "ca.pem"
                ssl.create_default_context(cadata=data["ca"])
                replace(ca, data["ca"])
                config["ca"] = str(ca)
            # Do not consume a pairing code on a NAS that cannot provide inventory.
            try:
                body = agent.collect()
            except (agent.Invalid, OSError, UnicodeError, subprocess.TimeoutExpired):
                raise SystemExit(16)
            if data["code"]:
                # The server can only issue a new code for an unpaired device.
                pending.unlink(missing_ok=True)
                agent.exchange(directory, config, "pair", data["code"])
            elif pending.exists():
                agent.recover(directory)
            state = agent.read_state(current)
            if state.get("ca") != config["ca"]:
                raise SystemExit(12)
            try:
                agent.send(config, "report", body, state["token"])
            except agent.Invalid:
                raise SystemExit(16)
    except ssl.SSLError:
        raise SystemExit(13)
    except (ConnectionError, TimeoutError, socket.timeout, http.client.HTTPException, socket.gaierror):
        raise SystemExit(14)
    except (agent.Invalid, ValueError, KeyError):
        raise SystemExit(15)
    except OSError as error:
        if error.errno in (errno.ENETDOWN, errno.ENETUNREACH, errno.EHOSTUNREACH, errno.EHOSTDOWN, errno.EADDRNOTAVAIL):
            raise SystemExit(14)
        raise

    # Keep the singleton lock across exec. Do not leave SSH streams or credentials attached.
    try:
        process = subprocess.Popen(
            [sys.executable, "-I", "-S", "-B", str(program), "--state", str(directory), "run", "--reported"],
            cwd=directory, env={"PATH": os.defpath}, pass_fds=(runner,),
            stdin=subprocess.DEVNULL, stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL,
            start_new_session=True,
        )
        process.wait(timeout=0.5)
    except subprocess.TimeoutExpired:
        return
    except OSError:
        pass
    raise SystemExit(17)


def timeout(signum, frame):
    raise SystemExit(14)


def install(encoded):
    if sys.version_info < (3, 8):
        raise SystemExit(19)
    signal.signal(signal.SIGALRM, timeout)
    signal.alarm(95)
    os.umask(0o077)
    sys.dont_write_bytecode = True
    data = json.loads(base64.b64decode(encoded, validate=True))
    try:
        if data["code"] and not re.fullmatch(r"pair_[A-Za-z0-9_-]{43}", data["code"]):
            raise SystemExit(15)
        directory = state_directory(data["device"], create=bool(data["code"]),
                                    repair_empty=data.get("repairEmpty") is True)
        if directory is None:
            raise SystemExit(12)
        fd = os.open(directory / ".runner", os.O_CREAT | os.O_RDWR | os.O_NOFOLLOW, 0o600)
        with os.fdopen(fd, "r+") as lock:
            try:
                fcntl.flock(lock, fcntl.LOCK_EX | fcntl.LOCK_NB)
            except BlockingIOError:
                raise SystemExit(18)
            configure(data, directory, lock.fileno())
    except OSError as error:
        raise SystemExit(storage_error(error))


def private_file(path, stream=None):
    info = path.lstat()
    if stat.S_ISLNK(info.st_mode):
        raise SystemExit(29)
    if not stat.S_ISREG(info.st_mode) or info.st_nlink != 1:
        raise SystemExit(23)
    if info.st_uid != os.getuid():
        raise SystemExit(24)
    if info.st_mode & 0o7077 or not info.st_mode & stat.S_IRUSR:
        raise SystemExit(11)
    if stream is not None and not os.path.samestat(info, os.fstat(stream.fileno())):
        raise SystemExit(34)
    return info


@contextlib.contextmanager
def open_private(path):
    before = private_file(path)
    fd = os.open(path, os.O_RDONLY | os.O_NOFOLLOW | os.O_NONBLOCK)
    with os.fdopen(fd, "rb") as stream:
        if not os.path.samestat(before, private_file(path, stream)):
            raise SystemExit(34)
        yield stream


def pairing(data, directory, runner, lock):
    # All file operations are relative to the pinned device directory. Recheck its
    # public name and the two live locks before sending credentials or publishing.
    if state_directory(data["device"], read_only=True) != directory or not directory.samefile("."):
        raise SystemExit(34)
    private_file(Path(".lock"), lock)
    private_file(Path(".runner"), runner)
    try:
        fcntl.flock(runner, fcntl.LOCK_SH | fcntl.LOCK_NB)
    except BlockingIOError:
        pass  # Only an exclusive lock held by the existing runner qualifies.
    else:
        raise SystemExit(34)
    if os.path.lexists("pending.json"):
        raise SystemExit(34)
    private_file(Path("sspks_agent.py"))
    with open_private(Path("agent.json")) as current:
        state = json.load(current)
    if (not isinstance(state, dict) or state.get("device") != data["device"]
            or state.get("url") != data["url"] or not isinstance(state.get("token"), str)
            or not re.fullmatch(r"agent_[A-Za-z0-9_-]{43}", state["token"])):
        raise SystemExit(12)
    if state.get("ca") is not None:
        if state["ca"] != str(directory / "ca.pem"):
            raise SystemExit(12)
        private_file(Path("ca.pem"))
        state["ca"] = "ca.pem"
    return state


def fingerprint(path):
    digest = hashlib.sha256()
    with open_private(path) as stream:
        for chunk in iter(lambda: stream.read(65536), b""):
            digest.update(chunk)
        return private_file(path, stream), digest.hexdigest()


def check_resources(body):
    # The report endpoint accepts legacy inventory without this optional row.
    # A new collector must emit the row even if individual counters are missing.
    rows = body["inventory"].splitlines()
    if len(rows) < 5 or rows[-1] != "END" or any(row.startswith("RESOURCES|") for row in rows[:-2]):
        raise SystemExit(35)
    fields = rows[-2].split("|")
    decimal = r"[0-9]{1,9}(?:\.[0-9]{1,6})?"
    formats = (decimal, r"[0-9]{1,15}", r"[0-9]{1,15}", decimal, r"[0-9]{1,12}")
    if (len(fields) != 6 or fields[0] != "RESOURCES"
            or any(value and not re.fullmatch(pattern, value) for value, pattern in zip(fields[1:], formats))):
        raise SystemExit(35)


def publish(candidate, staged, original, verify):
    target, backup = Path("inventory.sh"), Path(".inventory.sh.previous")
    # Keep the old inode and its permissions recoverable, even if rollback fails.
    os.link(target, backup, follow_symlinks=False)
    try:
        if not os.path.samestat(backup.lstat(), original) or not os.path.samestat(target.lstat(), original):
            raise SystemExit(36)
        os.replace(candidate, target)
        verify(target, staged)
        backup.unlink()
    except (Exception, SystemExit):
        try:
            current = target.lstat()
            if not os.path.samestat(backup.lstat(), original):
                return 36
            if os.path.samestat(current, staged):
                os.replace(backup, target)
            elif os.path.samestat(current, original):
                backup.unlink()
            else:
                return 36  # Never clobber another writer's file.
            if not os.path.samestat(target.lstat(), original):
                return 36
        except OSError:
            return 36
        return 35
    return 33


def upgrade_collector(data, active_pairing, state, original, old_digest):
    target = Path("inventory.sh")

    def verify(path, expected):
        info, digest = fingerprint(path)
        if (not os.path.samestat(info, expected) or info.st_mode != original.st_mode
                or digest != data["sha256"] or active_pairing() != state):
            raise SystemExit(35)

    writable(Path("."))
    with tempfile.TemporaryDirectory(dir=".") as temporary:
        program = Path(temporary) / "sspks_agent.py"
        candidate = program.with_name("inventory.sh")
        source = data["agent"].encode("utf-8")
        with program.open("xb") as stream:
            stream.write(source)
        with candidate.open("xb") as stream:
            stream.write(data["inventory"].encode("utf-8"))
            stream.flush()
            os.fchmod(stream.fileno(), stat.S_IMODE(original.st_mode))
            os.fsync(stream.fileno())
        staged = private_file(candidate)
        try:
            verify(candidate, staged)
            # Import only the bundled client from the new private directory.
            # The running client collects before taking .lock, so keep even a
            # locally valid candidate out of its path until HTTPS acknowledges it.
            if fingerprint(program)[1] != hashlib.sha256(source).hexdigest():
                return 35
            agent = load_agent(program)
            body = agent.collect()
            check_resources(body)
            verify(candidate, staged)
            agent.send(state, "report", body, state["token"])
            verify(candidate, staged)
            current, digest = fingerprint(target)
            if (not os.path.samestat(current, original) or current.st_mode != original.st_mode
                    or digest != old_digest):
                return 35
        except (Exception, SystemExit):
            return 35
        # Leave the short rename/restore section outside the network timeout.
        signal.alarm(0)
        return publish(candidate, staged, original, verify)


def collector(encoded):
    """Check the managed script by digest, or install a validated update in place."""
    for signum in (signal.SIGALRM, signal.SIGHUP, signal.SIGTERM, signal.SIGINT):
        signal.signal(signum, timeout)
    signal.alarm(95)
    os.umask(0o077)
    try:
        data = json.loads(base64.b64decode(encoded, validate=True))
        if type(data["upgrade"]) is not bool or not re.fullmatch(r"[0-9a-f]{64}", data["sha256"]):
            raise SystemExit(12)
        directory = state_directory(data["device"], read_only=True)
        if directory is None:
            raise SystemExit(34)
        os.chdir(directory)
        with open_private(Path(".runner")) as runner, open_private(Path(".lock")) as lock:
            try:
                fcntl.flock(lock, fcntl.LOCK_EX | fcntl.LOCK_NB)
            except BlockingIOError:
                raise SystemExit(37)
            if os.path.lexists(".inventory.sh.previous"):
                raise SystemExit(36)

            def active_pairing():
                return pairing(data, directory, runner, lock)

            state = active_pairing()
            original, digest = fingerprint(Path("inventory.sh"))
            if digest == data["sha256"]:
                return
            if not data["upgrade"]:
                raise SystemExit(32)
            if not isinstance(data["agent"], str) or not isinstance(data["inventory"], str):
                raise SystemExit(12)
            raise SystemExit(upgrade_collector(data, active_pairing, state, original, digest))
    except FileNotFoundError:
        raise SystemExit(34)
    except OSError as error:
        raise SystemExit(storage_error(error))
    except (KeyError, ValueError, TypeError):
        raise SystemExit(12)
