"""Via trusted SSH stdin only. The server appends check(device) or install(base64_json)."""
import base64
import errno
import fcntl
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


def state_directory(device, create=False, repair_empty=False):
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


def configure(data, directory, runner):
    program = directory / "sspks_agent.py"
    current = directory / "agent.json"
    pending = directory / "pending.json"
    config = {"device": data["device"], "url": data["url"], "ca": None}
    if not data["code"] and not (current.is_file() or pending.is_file()):
        raise SystemExit(12)
    replace(program, data["agent"])
    replace(directory / "inventory.sh", data["inventory"])
    spec = importlib.util.spec_from_file_location("sspks_agent", program)
    agent = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(agent)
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
