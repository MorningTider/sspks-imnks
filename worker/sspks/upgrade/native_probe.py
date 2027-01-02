"""Private profile interpreter for the disposable, network-isolated migration container."""
from contextlib import contextmanager
import hashlib
import http.client
import importlib.util
import json
import os
from pathlib import Path
import shutil
import signal
import stat
import subprocess
import sys
import tarfile
import time


STATE = Path("/tmp/acceptance")
HERE = Path(__file__).resolve().parent
WORKER = HERE if (HERE / "sspks_probe_http.py").exists() else HERE.parent / "acceptance"


def load(path):
    spec = importlib.util.spec_from_file_location(path.stem, path)
    module = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(module)
    return module


loopback = load(WORKER / "sspks_probe_http.py")
NativeUpgrade = load(HERE / "sspks_upgrade_protocol.py").NativeUpgrade


def configure(profile, package):
    global PROFILE, PACKAGE, PROTECTION, PORT, GUARD, RESULT, CONFIG, PROTOCOL
    PROFILE, PACKAGE = profile, package
    PROTECTION = PROFILE["protection"]
    PORT = PROFILE["http"]["port"]
    GUARD, RESULT = PROTECTION["pointer"], PROTECTION["result"]
    try:
        PROTOCOL = NativeUpgrade(PROTECTION)
    except ValueError:
        raise Failure("service-config") from None
    CONFIG = PROTOCOL.config


class Failure(Exception):
    pass


def require(condition, step):
    if not condition:
        raise Failure(step)


def scratch(config):
    return {**config, "storage": str(STATE / PROFILE["storage"]),
            "url": "http://127.0.0.1:" + str(PORT), "port": str(PORT), "state": str(STATE),
            "databaseUrl": "postgresql://probe:" + config["db"] + "@127.0.0.1:5432/" + PROFILE["database"]}


class Scenario(loopback.Client):
    """Count only verified HTTP requests, never variable assignments in the scenario."""

    def __init__(self, options, variables, *, readback=False):
        super().__init__(options, variables)
        self.writes = 0
        self.reads = 0
        self.identity = None
        self.readback = readback
        self.sample_keys = {options["distinct"]}
        self.finished = False

    def execute(self, source):
        key = self.options["distinct"]
        # Existing profiles log in and read the preserved sample before creating a new one.
        # On restart, stop at that creation step instead of repeating a non-idempotent upload.
        if self.readback and (self.finished or key in source.get("capture", {})):
            self.finished = True
            return
        super().execute(source)
        if source.get("reject"):
            return
        if {"upload", "body", "form"}.intersection(source):
            self.writes += 1
        else:
            # An unrelated readiness GET after a sample lookup is not data evidence.
            # Follow captured child identifiers, e.g. a sample's resource ID.
            if self.readback:
                fields = (source["path"], source.get("expect"))
                if not self.sample_keys.intersection(loopback.VARIABLE.findall(json.dumps(fields))):
                    return
                self.sample_keys.update(source.get("capture", {}))
            if "bytes" in source or source.get("expect"):
                self.reads += 1
        if key in source.get("capture", {}):
            self.identity = self.variables[key]


def exercise(previous, config, *, readback=False):
    values = scratch(config)
    plan = PROFILE["http"]
    sample = STATE / "sample.json"
    old = {}
    if not previous:
        old = json.loads(sample.read_bytes())
        require(set(old) == set(plan["preserve"]), "sample-state")
        values.update(old)
    scenario = Scenario(plan, values, readback=readback)
    try:
        group = "seed" if previous else "verify"
        scenario.group("restart" if readback and "restart" in plan["groups"] else group)
    except loopback.Failure as exc:
        reason = str(exc).removeprefix("probe-")
        labels = {step["id"] for group in plan["groups"].values() for step in group if "id" in step}
        raise Failure("http-" + reason if reason in labels else "probe-failed") from None
    key = plan["distinct"]
    if readback:
        require(scenario.reads and values[key] == old[key], "http-evidence")
        return
    require(scenario.reads and scenario.writes and scenario.identity is not None
            and scenario.identity == values[key], "http-evidence")
    if previous:
        sample.write_text(json.dumps({key: values[key] for key in plan["preserve"]}))
    else:
        require(old[key] != values[key], "identity-reused")
    return {"reads": scenario.reads, "writes": scenario.writes}


def application_env(config):
    return loopback.render(PROFILE["env"], scratch(config))


def wait_healthy(process):
    deadline = time.monotonic() + 180
    while time.monotonic() < deadline:
        require(process is None or process.poll() is None, "service-exit")
        try:
            loopback.Client({"port": PORT, "timeout": 40}, {}).execute({
                "id": "ready", "path": PROTECTION["health"], "expect": PROTECTION["response"]})
            return
        except (OSError, http.client.HTTPException, loopback.Failure):
            pass
        time.sleep(1)
    raise Failure("health-timeout")


def probe(root, config, migrate):
    for name in ("home", "data", PROFILE["storage"]):
        (STATE / name).mkdir(mode=0o700, parents=True, exist_ok=True)
    env = {
        **application_env(config),
        "PATH": str(root / "bin") + ":/usr/bin:/bin", "LD_LIBRARY_PATH": str(root / "lib"),
        "HOME": str(STATE / "home"),
        **loopback.render(PROFILE["directEnv"], dict(scratch(config), root=str(root))),
    }
    options = dict(cwd=root / PROFILE["workingDirectory"], env=env, stdout=subprocess.DEVNULL,
                   stderr=subprocess.DEVNULL, stdin=subprocess.DEVNULL, start_new_session=True)
    program = [str(root / PROFILE["program"]), *PROFILE["arguments"]]
    if migrate:
        result = subprocess.run(program + [PROFILE["migration"]], timeout=180, **options)
        if result.returncode:
            raise SystemExit(41)
        return
    service = subprocess.Popen(program + [PROFILE["launch"]], **options)
    try:
        wait_healthy(service)
        evidence = exercise(root == Path("/previous"), config)
        require(service.poll() is None, "service-exit")
        print(json.dumps({"ready": True, **evidence}))
    finally:
        if service.poll() is None:
            os.killpg(service.pid, signal.SIGTERM)
            service.wait(timeout=20)


def original_files(config):
    service = {**loopback.render(PROFILE["serviceConfig"], scratch(config)),
               PROTOCOL.port: PORT, PROTOCOL.environment: application_env(config)}
    files = {CONFIG: json.dumps(service).encode(),
             GUARD: json.dumps({PROTOCOL.previous_digest: "previous-run"}).encode(),
             RESULT: b'{"passed":true,"sourceCommit":"previous-run"}'}
    for name, value in PROTECTION.get("seedFiles", {}).items():
        require(name not in files and name in (*PROTECTION["requiredEntries"], *PROTECTION["optionalEntries"]),
                "service-config")
        files[name] = loopback.render(value, scratch(config)).encode()
    require(set(PROTECTION["requiredEntries"]) <= files.keys(), "service-config")
    return files


def private(path, directory=False):
    info = path.lstat()
    if directory:
        require(stat.S_ISDIR(info.st_mode), "backup-directory")
    else:
        require(stat.S_ISREG(info.st_mode) and info.st_nlink == 1, "backup-file")
    require(info.st_uid == os.geteuid() and not info.st_mode & 0o077, "backup-permissions")


def state_archive(output):
    """Archive only regular state entries. A canonical stream also proves the restored tree."""
    private(STATE, directory=True)
    with tarfile.open(mode="w|", fileobj=output) as archive:
        for path in sorted(STATE.rglob("*")):
            info = path.lstat()
            require(info.st_uid == os.geteuid() and not info.st_mode & 0o7000, "backup-file")
            member = tarfile.TarInfo(path.relative_to(STATE).as_posix())
            member.mode = stat.S_IMODE(info.st_mode)
            member.mtime = int(info.st_mtime)
            if stat.S_ISDIR(info.st_mode):
                member.type = tarfile.DIRTYPE
                archive.addfile(member)
            else:
                require(stat.S_ISREG(info.st_mode) and info.st_nlink == 1, "backup-file")
                with os.fdopen(os.open(path, os.O_RDONLY | os.O_NOFOLLOW | os.O_NONBLOCK), "rb") as stream:
                    require(os.path.samestat(info, os.fstat(stream.fileno())), "backup-file")
                    member.size = info.st_size
                    archive.addfile(member, stream)


def restore_state(source):
    """Read the private snapshot only in a fresh application tmpfs, never on the host."""
    STATE.mkdir(mode=0o700)
    directories = []
    with tarfile.open(mode="r|", fileobj=source) as archive:
        for member in archive:
            require(member.name and all(p not in ("", ".", "..") for p in member.name.split("/"))
                    and 0 <= member.mode <= 0o777, "backup-contents")
            path = STATE / member.name
            if member.isdir():
                path.mkdir(mode=0o700)
                directories.append((path, member))
                continue
            require(member.type == tarfile.REGTYPE and member.size >= 0, "backup-file")
            with archive.extractfile(member) as src, path.open("xb") as dst:
                shutil.copyfileobj(src, dst)
            require(path.stat().st_size == member.size, "backup-contents")
            path.chmod(member.mode)
            os.utime(path, (member.mtime, member.mtime))
    for path, member in reversed(directories):
        path.chmod(member.mode)
        os.utime(path, (member.mtime, member.mtime))
    private(STATE / "sample.json")


class StateDigest:
    def __init__(self):
        self.digest = hashlib.sha256()

    def write(self, block):
        self.digest.update(block)
        return len(block)


def state_action(action):
    if action == "snapshot":
        state_archive(sys.stdout.buffer)
        return
    if action == "restore":
        restore_state(sys.stdin.buffer)
    digest = StateDigest()
    state_archive(digest)
    print(digest.digest.hexdigest())


def check_backup(files, previous):
    private(STATE / GUARD)
    guard = json.loads((STATE / GUARD).read_bytes())
    backup = STATE / PROTOCOL.backup_path(guard)
    require(guard[PROTOCOL.previous_digest] == previous and backup.parent == STATE / PROTECTION["parent"]
            and backup.name != "..", "backup-pointer")
    private(backup.parent, directory=True)
    private(backup, directory=True)
    require({path.name for path in backup.iterdir()} == set(files), "backup-contents")
    for name, expected in files.items():
        private(backup / name)
        require((backup / name).read_bytes() == expected, "backup-contents")
    for name in PROTECTION["requiredEntries"]:
        private(STATE / name)
        require((STATE / name).read_bytes() == files[name], "service-config")
    return backup


def check_receipt(config, retry):
    private(STATE / RESULT)
    receipt = json.loads((STATE / RESULT).read_bytes())
    start = config["targetCount"] if retry else config["previousCount"]
    target = {"sourceCommit": config["sourceCommit"], "applicationMigrationSha256": config["targetDigest"],
              "verifiedMigrations": config["targetCount"]}
    require(PROTOCOL.accepts(receipt, target, config["previousDigest"], start), "upgrade-receipt")


def lifecycle_env(root):
    return {"PATH": "/usr/bin:/bin", "LANG": "C.UTF-8", "SYNOPKG_PKGDEST": str(root),
            "SYNOPKG_PKGVAR": str(STATE), "SYNOPKG_TEMP_LOGFILE": str(STATE / "dsm.log")}


def install_hook(action, config):
    """Run a delivered DSM installation script with only the retained state visible before unpack."""
    reinstall = action.startswith("reinstall-")
    name = action.removeprefix("reinstall-")
    root = Path("/target")
    require(os.geteuid() != 0 and not os.path.lexists("/previous")
            and os.path.lexists(root) == (name == "postinst"), "install-isolation")
    for package in config["privateDependencies"]:
        path = Path("/var/packages") / package / "target"
        require(path.is_dir() and path.stat().st_uid == 0
                and not os.access(path, os.R_OK) and not os.access(path, os.X_OK), "install-isolation")
    files = original_files(config)
    backup = check_backup(files, config["previousDigest"])
    sample = STATE / "sample.json"
    private(sample)
    before = (sample.read_bytes(), (STATE / GUARD).read_bytes())
    if name in config["installHooks"]:
        env = dict(lifecycle_env(root), SYNOPKG_PKGNAME=PACKAGE, SYNOPKG_PKGVER=config["targetVersion"],
                   SYNOPKG_PKG_STATUS="INSTALL" if reinstall else "UPGRADE", HOME=str(STATE))
        if not reinstall:
            env["SYNOPKG_OLD_PKGVER"] = config["previousVersion"]
        script = Path("/install-hooks") / name
        require(script.is_file() and not script.is_symlink() and os.access(script, os.X_OK), "lifecycle-" + action)
        result = subprocess.run([str(script)], cwd=root if name == "postinst" else STATE,
                                env=env, stdin=subprocess.DEVNULL, stdout=subprocess.DEVNULL,
                                stderr=subprocess.DEVNULL, timeout=300)
        require(result.returncode == 0, "lifecycle-" + action)
    log = STATE / "dsm.log"
    require(not os.path.lexists(log) or (log.is_file() and not log.is_symlink() and not log.stat().st_size), "dsm-log")
    private(sample)
    if action == "reinstall-postinst" and (config["previousCount"] != config["targetCount"]
                                           or os.path.lexists(STATE / RESULT)):
        require(os.path.lexists(STATE / RESULT), "reinstall-receipt")
        check_receipt(config, retry=False)
    else:
        require(not os.path.lexists(STATE / RESULT), "stale-result")
    require(check_backup(files, config["previousDigest"]) == backup
            and before == (sample.read_bytes(), (STATE / GUARD).read_bytes()), "install-state")
    print("checked-" + action)


def lifecycle_command(root, action, expected=0, protection=None, config=None):
    if protection:
        command = [sys.executable, "-IB", "/protection/sspks-upgrade", PACKAGE, protection, "1", action]
    elif action in ("preupgrade", "postupgrade"):
        command = ["/bin/sh", "/hooks/" + action]
    else:
        command = [sys.executable, "-IB", str(root / PROFILE["controller"]), action,
                   "--root", str(root), "--state", str(STATE)]
    env = lifecycle_env(root)
    if config:
        env.update(SYNOPKG_PKGNAME=PACKAGE, SYNOPKG_PKG_STATUS="UPGRADE",
                   SYNOPKG_PKGVER=config["targetVersion"], SYNOPKG_OLD_PKGVER=config["previousVersion"])
    result = subprocess.run(command, cwd=root, env=env, stdin=subprocess.DEVNULL, stdout=subprocess.DEVNULL,
                            stderr=subprocess.DEVNULL, timeout=300)
    require(result.returncode == expected, ("protection-" if protection else "lifecycle-") + action)
    log = STATE / "dsm.log"
    require(not os.path.lexists(log) or (log.is_file() and log.stat().st_size == 0), "dsm-log")


@contextmanager
def native_service(root):
    # On Docker Desktop, /proc/<pid>/exe points to Rosetta. The controller's
    # detached start cannot identify that child. Keep a handle to the foreground
    # supervisor instead, without changing the package or its process checks.
    rosetta = os.readlink("/proc/1/exe") == "/run/rosetta/rosetta"
    process = None
    if rosetta:
        process = subprocess.Popen([sys.executable, "-IB", str(root / PROFILE["controller"]), "supervise",
                                    "--root", str(root), "--state", str(STATE)], cwd=root, env=lifecycle_env(root),
                                   stdin=subprocess.DEVNULL, stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)
    else:
        lifecycle_command(root, "start")
    try:
        wait_healthy(process)
        lifecycle_command(root, "status")
        yield
        if process:
            require(process.wait(timeout=30) == 0, "lifecycle-stop")
        lifecycle_command(root, "status", expected=1)
        print("rosetta-supervise" if rosetta else "native-start")
    finally:
        if process and process.poll() is None:
            process.terminate()
            process.wait(timeout=30)


def check_cleanup(files, backup, receipt):
    require(not os.path.lexists(backup) and not os.path.lexists(STATE / GUARD)
            and not os.path.lexists(STATE / ".sspks-upgrade-pending"), "protection-cleanup")
    for name in PROTECTION["requiredEntries"]:
        private(STATE / name)
        require((STATE / name).read_bytes() == files[name], "protection-retained")
    private(STATE / RESULT)
    require((STATE / RESULT).read_bytes() == receipt, "protection-retained")


def lifecycle(action, root, config):
    if action == "restart":
        with native_service(root):
            exercise(False, config, readback=True)
            lifecycle_command(root, "stop")
        return
    files = original_files(config)
    protection = config.get("protectionVersion")
    if action == "preupgrade":
        for name, value in files.items():
            with (STATE / name).open("xb") as stream:
                stream.write(value)
        with native_service(root):
            exercise(True, config)
            if protection:
                lifecycle_command(root, "preupgrade", protection=protection)
            lifecycle_command(root, "preupgrade", config=config)
            if protection:
                lifecycle_command(root, "capture", protection=protection)
        require(not os.path.lexists(STATE / RESULT), "stale-result")
        check_backup(files, config["previousDigest"])
        return
    lifecycle_command(root, "postupgrade", config=config)
    check_receipt(config, retry=action == "retry")
    backup = check_backup(files, config["previousDigest"])
    if action == "retry":
        receipt = (STATE / RESULT).read_bytes()
        if protection:
            lifecycle_command(root, "postupgrade", protection=protection)
        with native_service(root):
            exercise(False, config)
            require(check_backup(files, config["previousDigest"]) == backup, "backup-pointer")
            if protection:
                lifecycle_command(root, "check", protection=protection)
                check_cleanup(files, backup, receipt)
            lifecycle_command(root, "stop")


if __name__ == "__main__":
    # The host never invokes this probe directly. Do not accept external DB or application URLs.
    try:
        # Docker Desktop can expose inactive tunnel devices in a network=none namespace.
        live = {flags.parent.name for flags in Path("/sys/class/net").glob("*/flags")
                if int(flags.read_text().strip(), 16) & 1}
        require(os.geteuid() != 0 and Path("/.dockerenv").exists() and live == {"lo"}, "not-isolated")
        os.umask(0o077)
        action, source = sys.argv[1:]
        if action in ("snapshot", "restore"):
            require(source == "target", "arguments")
            state_action(action)
            raise SystemExit(0)
        config = json.load(sys.stdin)
        configure(config["profile"], config["package"])
        require(source in ("previous", "target"), "arguments")
        if action in ("preinst", "postinst", "reinstall-preinst", "reinstall-postinst"):
            require(source == "target", "arguments")
            install_hook(action, config)
        elif action in ("migrate", "http"):
            probe(Path("/") / source, config, action == "migrate")
        else:
            require((action, source) in (("preupgrade", "previous"), ("postupgrade", "target"),
                                         ("retry", "target"), ("restart", "target")), "arguments")
            lifecycle(action, Path("/") / source, config)
    except Failure as error:
        raise SystemExit(str(error))
    except OSError as error:
        raise SystemExit("probe-os-" + str(error.errno))
    except Exception:
        raise SystemExit("probe-failed")
