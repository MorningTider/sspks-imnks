"""Via trusted SSH stdin only. The server appends install(base64_json)."""
import base64
import fcntl
import http.client
import importlib.util
import json
import os
from pathlib import Path
import re
import signal
import ssl
import stat
import subprocess
import sys
import tempfile


def private_dir(path):
    path.mkdir(mode=0o700, exist_ok=True)
    info = path.lstat()
    if not stat.S_ISDIR(info.st_mode) or info.st_uid != os.getuid() or info.st_mode & 0o077:
        raise SystemExit(11)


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
    except (ConnectionError, TimeoutError, http.client.HTTPException):
        raise SystemExit(14)
    except (agent.Invalid, ValueError, KeyError):
        raise SystemExit(15)
    except OSError as error:
        raise SystemExit(11 if error.filename else 14)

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
    if not re.fullmatch(r"[0-9a-f]{8}(?:-[0-9a-f]{4}){3}-[0-9a-f]{12}", data["device"]):
        raise SystemExit(12)
    base = Path.home() / ".sspks-agent"
    directory = base / data["device"]
    try:
        private_dir(base)
        if not data["code"] and not directory.exists():
            raise SystemExit(12)
        private_dir(directory)
        fd = os.open(directory / ".runner", os.O_CREAT | os.O_RDWR | os.O_NOFOLLOW, 0o600)
        with os.fdopen(fd, "r+") as lock:
            try:
                fcntl.flock(lock, fcntl.LOCK_EX | fcntl.LOCK_NB)
            except BlockingIOError:
                raise SystemExit(18)
            configure(data, directory, lock.fileno())
    except OSError:
        raise SystemExit(11)
