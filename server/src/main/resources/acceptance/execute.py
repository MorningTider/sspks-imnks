#!/usr/bin/python3 -I
"""Fixed protocol for an isolated test NAS. Never install this helper on a production device."""
import contextlib
import fcntl
import hashlib
import http.client
import json
import os
from pathlib import Path
import pwd
import re
import shutil
import stat
import subprocess
import sys
import tarfile
import time

STATE = Path("/var/lib/sspks-acceptance")
PACKAGES = Path("/var/packages")
MENU = Path("/usr/syno/synoman/webman/3rdparty")
PROC = Path("/proc")
SYNOPKG = "/usr/syno/bin/synopkg"
PATH = "/usr/syno/bin:/usr/syno/sbin:/usr/bin:/usr/sbin:/bin:/sbin"
PENDING = ".sspks-upgrade-pending"
HOLD = ".sspks-acceptance"
FIRST_START = ".sspks-recovery-ready"
REVIEW = ".sspks-recovery-review"
MAX_SAMPLE = 64 * 1024 * 1024
ID = r"[A-Za-z0-9_][A-Za-z0-9_.-]{0,127}"
VERSION = r"[0-9]+(?:[._-][0-9]+)+"


class Blocked(Exception):
    pass


def require(condition):
    if not condition:
        raise Blocked()


def relative(path):
    return (isinstance(path, str) and len(path) <= 240 and not path.startswith(".sspks-")
            and all(part not in (".", "..") and re.fullmatch(r"[A-Za-z0-9_.-]{1,255}", part)
                    for part in path.split("/")))


def validate(job):
    require(re.fullmatch(r"[0-9a-f]{8}-(?:[0-9a-f]{4}-){3}[0-9a-f]{12}", job["id"]))
    require(re.fullmatch(ID, job["packageId"]) and re.fullmatch(r"[a-f0-9]{64}", job["sha256"]))
    require(len(job["version"]) <= 128 and re.fullmatch(VERSION, job["version"]))
    require(type(job["review"]) is bool and type(job["bytes"]) is int)
    require(job["bytes"] == 0 if job["review"] else 0 < job["bytes"] <= 16 * 1024 ** 3)
    policy = job["policy"]
    require(all(type(policy[k]) is bool for k in ("restart", "checkMenu", "checkBackup")))
    require(type(policy["timeoutSeconds"]) is int and 120 <= policy["timeoutSeconds"] <= 3600)
    paths = policy["dataPaths"]
    require(isinstance(paths, list) and len(paths) <= 16 and all(map(relative, paths)))
    require(len(set(paths)) == len(paths))
    port, path = policy["healthPort"], policy["healthPath"]
    if port is not None or path is not None:
        require(type(port) is int and 1 <= port <= 65535 and re.fullmatch(r"/[A-Za-z0-9_./~-]{0,199}", path)
                and ".." not in path and "//" not in path)
    baseline = policy["baseline"]
    if policy["mode"] == "UPGRADE":
        require(paths and len(baseline) <= 128 and re.fullmatch(VERSION, baseline))
        def parts(value):
            numbers = [int(item) for item in re.split(r"[._-]", value)]
            return numbers + [0] * (128 - len(numbers))
        require(parts(job["version"]) > parts(baseline))
    else:
        require(policy["mode"] == "INSTALL" and baseline is None)


def read(path, limit=65536):
    require(not path.is_symlink() and path.is_file() and path.stat().st_size <= limit)
    return path.read_bytes()


def metadata(content):
    values = {}
    for field, _, value in re.findall(r"""(?m)^[ \t]*([A-Za-z][A-Za-z0-9_]*)[ \t]*=[ \t]*(["'])(.*?)\2[ \t]*\r?$""",
                                      content.decode("utf-8")):
        require(field not in values)
        values[field] = value
    return values


def archive_info(file, job):
    fields = {}
    with tarfile.open(file, "r:") as bundle:
        for index, member in enumerate(bundle):
            name = Path(member.name)
            require(index < 10000 and not name.is_absolute() and ".." not in name.parts
                    and not member.issym() and not member.islnk())
            if str(name) in ("INFO", "scripts/sspks-upgrade"):
                require(str(name) not in fields and member.isfile() and 0 < member.size <= 1024 * 1024)
                fields[str(name)] = bundle.extractfile(member).read()
    info = metadata(fields["INFO"])
    require(info["package"] == job["packageId"] and info["version"] == job["version"])
    # An acceptance run must not replace another package.
    require(not info.get("install_replace_packages"))
    return fields.get("scripts/sspks-upgrade")


def account(root):
    privilege = json.loads(read(root / "conf/privilege"))
    defaults = privilege["defaults"]
    require(defaults.get("run-as") == "package" and "username" not in defaults and "user" not in defaults)
    owner = pwd.getpwnam(root.name)
    require(owner.pw_uid > 0 and owner.pw_gid > 0 and owner.pw_name == root.name)
    return owner


@contextlib.contextmanager
def as_owner(owner):
    # This helper is single-threaded. Read samples and place markers only with package access rights.
    groups = os.getgroups()
    gid = os.getegid()
    os.setgroups([])
    os.setegid(owner.pw_gid)
    os.seteuid(owner.pw_uid)
    try:
        yield
    finally:
        os.seteuid(0)
        os.setegid(gid)
        os.setgroups(groups)


def mount_id(fd):
    # After seteuid, Linux can mark fdinfo root-only. Elevate only for this fixed kernel metadata.
    uid = os.geteuid()
    os.seteuid(0)
    try:
        content = (PROC / "self/fdinfo" / str(fd)).read_text()
    finally:
        os.seteuid(uid)
    return re.search(r"(?m)^mnt_id:\s*(\d+)$", content).group(1)


def sample(root, path):
    # Open each component relative to its pinned parent. Reject links, special files and bind mounts.
    directory = os.O_RDONLY | os.O_DIRECTORY
    fd = os.open(root / "var", directory)
    try:
        mount = mount_id(fd)
        parts = path.split("/")
        for index, part in enumerate(parts):
            flags = directory if index < len(parts) - 1 else os.O_RDONLY | os.O_NONBLOCK
            next_fd = os.open(part, flags | os.O_NOFOLLOW, dir_fd=fd)
            os.close(fd)
            fd = next_fd
            require(mount == mount_id(fd))
        before = os.fstat(fd)
        require(stat.S_ISREG(before.st_mode) and before.st_nlink == 1 and before.st_size <= MAX_SAMPLE)
        digest = hashlib.sha256()
        size = 0
        while True:
            data = os.read(fd, 1024 * 1024)
            if not data:
                break
            size += len(data)
            require(size <= before.st_size)
            digest.update(data)
        after = os.fstat(fd)
        require(after.st_ctime_ns == before.st_ctime_ns and size == after.st_size == before.st_size)
        return digest.hexdigest()
    finally:
        os.close(fd)


def service(root):
    unit = "pkgctl-" + root.name + ".service"
    status = subprocess.check_output(["systemctl", "show", "-p", "ActiveState", "-p", "ControlGroup", unit],
                                     stdin=subprocess.DEVNULL, stderr=subprocess.DEVNULL, timeout=5)
    fields = dict(line.split("=", 1) for line in status.decode().splitlines())
    state = fields["ActiveState"]
    if state != "active":
        return state, []
    group = fields.get("ControlGroup")
    require(group and group.startswith("/") and group != "/")
    uid = account(root).pw_uid
    live = []
    for process in PROC.glob("[0-9]*"):
        try:
            if process.stat().st_uid != uid:
                continue
            groups = [line.split(":", 2)[2] for line in (process / "cgroup").read_text().splitlines()]
            status = (process / "stat").read_text().rsplit(")", 1)[-1].split()
            if any(g == group or g.startswith(group + "/") for g in groups) and status[0] not in ("Z", "X"):
                live.append((process, status[19]))
        except (FileNotFoundError, ProcessLookupError):
            continue
    return state, live


def running(root):
    return service(root)[1]


def stopped(root, processes):
    return service(root)[0] == "inactive" and exited(processes)


def exited(processes):
    for process, start in processes:
        try:
            if (process / "stat").read_text().rsplit(")", 1)[-1].split()[19] == start:
                return False
        except (FileNotFoundError, ProcessLookupError):
            pass
    return True


def healthy(root, port, path):
    listeners = set()
    for table in (PROC / "net/tcp", PROC / "net/tcp6"):
        if table.name == "tcp6" and not table.exists():
            continue
        for row in table.read_text().splitlines()[1:]:
            fields = row.split()
            if fields[3] == "0A" and int(fields[1].split(":")[1], 16) == port:
                listeners.add("socket:[" + fields[9] + "]")
    if not listeners:
        return False
    for process, _ in running(root):
        for fd in (process / "fd").iterdir():
            with contextlib.suppress(FileNotFoundError):
                listeners.discard(os.readlink(fd))
    if listeners:
        return False
    client = http.client.HTTPConnection("127.0.0.1", port, timeout=3)
    try:
        client.request("GET", path)
        return 200 <= client.getresponse().status < 300
    except (OSError, http.client.HTTPException):
        return False
    finally:
        client.close()


def registered(root):
    fields = metadata(read(root / "INFO"))
    directory, app = fields["dsmuidir"], fields["dsmappname"]
    require(relative(directory) and app)
    link = MENU / root.name
    source = root / "target" / directory
    require((root / "target").resolve() in source.resolve().parents)
    require(link.is_symlink() and link.samefile(source))
    settings = json.loads(read(source / "config", 1024 * 1024).decode("utf-8-sig"))
    return any(isinstance(values, dict) and isinstance(values.get(app), dict)
               and values[app].get("type") in ("url", "legacy") for values in settings.values())


def wait(check, seconds=30):
    end = time.monotonic() + seconds
    while True:
        value = check()
        if value:
            return value
        require(time.monotonic() < end)
        time.sleep(1)


def invoke(root, job, digest, args):
    helper = root / "scripts/sspks-upgrade"
    # Never invoke a package-supplied executable with root identity.
    require(hashlib.sha256(read(helper, 1024 * 1024)).hexdigest() == digest)
    owner = account(root)
    def drop():
        os.setgroups([])
        os.setgid(owner.pw_gid)
        os.setuid(owner.pw_uid)
    env = {"PATH": PATH, "SYNOPKG_PKGNAME": root.name, "SYNOPKG_PKGVER": job["version"],
           "SYNOPKG_PKGVAR": str(root / "var"), "SYNOPKG_PKGDEST": str(root / "target")}
    subprocess.run(["/usr/bin/python3", "-IB", str(helper), root.name, job["version"], *args],
                   preexec_fn=drop, stdin=subprocess.DEVNULL, stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL,
                   env=env, check=True, timeout=330)


def retire(root, job, receipt):
    invoke(root, job, receipt["helper"], ["1", "accept", job["id"]])


def synopkg(action, argument):
    require(action in ("install", "start", "stop"))
    subprocess.run([SYNOPKG, action, str(argument)], check=True, stdin=subprocess.DEVNULL,
                   stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)


def check_state(fd):
    state = os.fstat(fd)
    require(state.st_uid == 0 and not state.st_mode & 0o077 and PACKAGES.is_dir())
    require(shutil.which("systemctl") and os.access(SYNOPKG, os.X_OK))


class Session:
    def __init__(self, source, sink):
        self.source, self.sink = source, sink
        self.item = "PREPARE"

    def send(self, value):
        self.sink.write((value + "\n").encode("ascii"))
        self.sink.flush()

    def passed(self):
        self.send("PASS " + self.item)

    def permit(self, action):
        require(not self.job["review"])
        self.send("ALLOW " + action)
        if self.source.readline(4) != b"OK\n":
            raise EOFError()
        require(time.monotonic() < self.deadline)

    def version(self, expected):
        if expected is None:
            require(not os.path.lexists(self.root))
        else:
            info = metadata(read(self.root / "INFO"))
            require(info["package"] == self.root.name and info["version"] == expected)

    def samples(self):
        with as_owner(account(self.root)):
            return [sample(self.root, path) for path in self.policy["dataPaths"]]

    def marker(self):
        return "/".join([self.root.name, self.job["version"], self.job["id"]])

    def no_pending(self):
        with as_owner(account(self.root)):
            directory = self.root / "var"
            require(directory.is_dir())
            # A failed directory listing must not be mistaken for an empty directory.
            names = os.listdir(directory)
            require(not {HOLD, PENDING, FIRST_START, REVIEW}.intersection(names))

    def check_recovery(self, before_start=False):
        if self.policy["baseline"]:
            with as_owner(account(self.root)):
                names = os.listdir(self.root / "var")
                require(REVIEW not in names and (before_start or FIRST_START not in names))

    def receive(self, staged):
        remaining = self.job["bytes"]
        digest = hashlib.sha256()
        with staged.open("xb") as output:
            while remaining > 0:
                data = self.source.read(min(remaining, 1024 * 1024))
                if not data:
                    raise EOFError()
                output.write(data)
                digest.update(data)
                remaining -= len(data)
            output.flush()
            os.fsync(output.fileno())
        require(digest.hexdigest() == self.job["sha256"])
        return archive_info(staged, self.job)

    def store_receipt(self, record):
        with self.receipt.open("x") as output:
            json.dump(record, output)
            output.flush()
            os.fsync(output.fileno())
        os.fsync(self.lock)

    def install(self):
        self.item = "BASELINE"
        self.version(self.policy["baseline"])
        self.passed()
        self.item = "RECEIPT"
        require(not os.path.lexists(self.receipt))
        self.passed()
        self.item = "SHA"
        self.permit("UPLOAD")
        staged = STATE / (self.job["id"] + ".spk")
        require(not os.path.lexists(staged))
        try:
            helper = self.receive(staged)
            self.passed()
            record = {"bound": self.bound, "samples": [], "helper": None, "processes": []}
            if helper and b"\n# SSPKS-DATABASE-V1\n" in helper:
                record["database"] = hashlib.sha256(helper).hexdigest()
            if self.policy["baseline"]:
                self.item = "BEFORE"
                record["samples"] = self.samples()
                self.passed()
                self.item = "HOLD"
                self.no_pending()
                if helper:
                    protocol = re.search(rb"\n# SSPKS-ACCEPTANCE-V1 (CLEANUP|RETAIN|NONE)\n"
                                         rb"(?:# SSPKS-REHEARSAL-V1 [a-f0-9]{64}\n)?\Z", helper)
                    require(protocol)
                    if protocol.group(1) == b"CLEANUP":
                        record["helper"] = hashlib.sha256(helper).hexdigest()
                require(record["helper"] or not self.policy["checkBackup"])
                if record["helper"]:
                    self.passed()
            self.item = "INSTALL"
            self.permit("INSTALL")
            self.version(self.policy["baseline"])
            if self.policy["baseline"]:
                state, previous = service(self.root)
                require(state in ("inactive", "failed") or (state == "active" and previous))
                require(len(previous) <= 1024)
                record["processes"] = [[pid.name, start] for pid, start in previous]
            self.store_receipt(record)
            if record["helper"]:
                with as_owner(account(self.root)):
                    with (self.root / "var" / HOLD).open("x") as marker:
                        marker.write(self.marker())
                        marker.flush()
                        os.fsync(marker.fileno())
            synopkg("install", staged)
            self.passed()
            return record
        finally:
            with contextlib.suppress(FileNotFoundError):
                staged.unlink()

    def change(self, action):
        self.permit(action.upper())
        self.version(self.job["version"])
        synopkg(action, self.root.name)

    def verify(self, record):
        self.item = "VERSION"
        self.version(self.job["version"])
        self.passed()
        self.item = "ACCOUNT"
        account(self.root)
        self.passed()
        self.item = "SERVICE"
        self.check_recovery(before_start=True)
        if not self.job["review"] and service(self.root)[0] == "inactive":
            self.change("start")
        # Require the old service to have exited, not just an updated INFO file.
        previous = [(PROC / pid, start) for pid, start in record["processes"]]
        processes = wait(lambda: exited(previous) and running(self.root))
        self.check_recovery()
        self.passed()
        if self.policy["restart"] and not self.job["review"]:
            self.item = "STOP"
            self.change("stop")
            wait(lambda: stopped(self.root, processes))
            self.passed()
            self.item = "RESTART"
            self.change("start")
            wait(lambda: running(self.root))
            self.passed()
        if self.policy["healthPort"]:
            self.item = "HTTP"
            wait(lambda: healthy(self.root, self.policy["healthPort"], self.policy["healthPath"]))
            self.passed()
        if self.policy["dataPaths"]:
            self.item = "DATA"
            values = self.samples()
            require(not self.policy["baseline"] or values == record["samples"])
            self.passed()
        if record.get("database"):
            self.item = "DATABASE"
            args = ["0", "verify-database"]
            if self.policy["baseline"]:
                args.append("--upgrade")
            invoke(self.root, self.job, record["database"], args)
            self.passed()
        if self.policy["checkMenu"]:
            self.item = "MENU"
            with as_owner(account(self.root)):
                require(registered(self.root))
            self.passed()
        self.item = "SERVICE"
        require(running(self.root))
        self.check_recovery()
        self.version(self.job["version"])
        if record.get("helper") or self.policy["checkBackup"]:
            self.item = "BACKUP"
            if record.get("helper") and not self.job["review"]:
                with as_owner(account(self.root)):
                    require(read(self.root / "var" / HOLD, 320).decode() == self.marker())
                self.permit("CLEANUP")
                self.version(self.job["version"])
                retire(self.root, self.job, record)
            self.no_pending()
            self.passed()

    def review(self):
        # Even a disconnect before receipt creation warrants a read-only check of the actual target.
        self.item = "RECEIPT"
        try:
            record = json.loads(read(self.receipt))
            require(record["bound"] == self.bound)
        except (Blocked, KeyError, ValueError, OSError):
            self.send("UNKNOWN RECEIPT")
            self.item = "VERSION"
            self.version(self.job["version"])
            self.passed()
            return
        self.passed()
        self.verify(record)

    def run(self):
        self.send("HELLO " + hashlib.sha256(Path(__file__).read_bytes()).hexdigest())
        self.job = json.loads(self.source.readline(32768))
        validate(self.job)
        self.policy = self.job["policy"]
        self.deadline = time.monotonic() + self.policy["timeoutSeconds"]
        self.bound = hashlib.sha256(json.dumps({k: v for k, v in self.job.items() if k not in ("review", "bytes")},
                                               sort_keys=True).encode()).hexdigest()
        self.receipt = STATE / (self.job["id"] + ".json")
        self.root = PACKAGES / self.job["packageId"]
        self.lock = os.open(STATE, os.O_DIRECTORY | os.O_NOFOLLOW)
        try:
            fcntl.flock(self.lock, fcntl.LOCK_EX | fcntl.LOCK_NB)
            check_state(self.lock)
            require(read(STATE / "device-id", 256).decode().strip() == self.job["deviceId"] != "")
            if not self.job["review"]:
                require(shutil.disk_usage(STATE).free > self.job["bytes"] + 128 * 1024 * 1024)
            self.passed()
            if self.job["review"]:
                self.review()
            else:
                self.verify(self.install())
        finally:
            os.close(self.lock)

    def handle(self):
        try:
            self.run()
        except (Blocked, subprocess.CalledProcessError):
            self.send("BLOCKED " + self.item)
        except Exception:
            self.send("UNKNOWN " + self.item)
        self.send("END")


if __name__ == "__main__":
    if os.geteuid() != 0 or len(sys.argv) != 1:
        sys.exit(77)
    os.umask(0o077)
    os.chdir("/")
    os.environ.clear()
    os.environ.update({"PATH": PATH, "LC_ALL": "C"})
    Session(sys.stdin.buffer, sys.stdout.buffer).handle()
