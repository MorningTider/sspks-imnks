"""Private profile interpreter for the disposable, network-isolated migration container."""
from contextlib import contextmanager
import http.client
import importlib.util
import json
import os
from pathlib import Path
import secrets
import signal
import stat
import subprocess
import sys
import time


STATE = Path("/tmp/acceptance")
HERE = Path(__file__).resolve().parent
WORKER = HERE if (HERE / "sspks_probe_http.py").exists() else HERE.parent.parent / "worker"
spec = importlib.util.spec_from_file_location("loopback", WORKER / "sspks_probe_http.py")
loopback = importlib.util.module_from_spec(spec)
spec.loader.exec_module(loopback)


def configure(profile, package):
    global PROFILE, PACKAGE, PROTECTION, PORT, GUARD, RESULT, CONFIG
    PROFILE, PACKAGE = profile, package
    PROTECTION = PROFILE["protection"]
    PORT = PROFILE["http"]["port"]
    GUARD, RESULT = PROTECTION["pointer"], PROTECTION["result"]
    CONFIG = PROTECTION["requiredEntries"][0]


class Failure(Exception):
    pass


def require(condition, step):
    if not condition:
        raise Failure(step)


def scratch(config):
    return {**config, "storage": str(STATE / PROFILE["storage"]),
            "url": "http://127.0.0.1:" + str(PORT), "port": str(PORT), "state": str(STATE),
            "databaseUrl": "postgresql://probe:" + config["db"] + "@127.0.0.1:5432/" + PROFILE["database"]}


def exercise(previous, config):
    values = scratch(config)
    plan = PROFILE["http"]
    sample = STATE / "sample.json"
    old = {}
    if not previous:
        old = json.loads(sample.read_bytes())
        require(set(old) == set(plan["preserve"]), "content")
        values.update(old)
    try:
        loopback.Client(plan, values).group("seed" if previous else "verify")
    except loopback.Failure as exc:
        reason = str(exc).removeprefix("probe-")
        raise Failure(reason if reason in ("content", "range", "login", "not-clean") else "probe-failed") from None
    if previous:
        sample.write_text(json.dumps({key: values[key] for key in plan["preserve"]}))
    else:
        key = plan["distinct"]
        require(old[key] != values[key], "new-import")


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
        exercise(root == Path("/previous"), config)
        require(service.poll() is None, "service-exit")
    finally:
        if service.poll() is None:
            os.killpg(service.pid, signal.SIGTERM)
            service.wait(timeout=20)


def original_files(config):
    service = {"schemaVersion": 1, "mode": "isolated", "port": PORT, "environment": application_env(config)}
    return {CONFIG: json.dumps(service).encode(),
            GUARD: b'{"oldMigrationSha256":"previous-run"}',
            RESULT: b'{"passed":true,"sourceCommit":"previous-run"}'}


def private(path, directory=False):
    info = path.lstat()
    if directory:
        require(stat.S_ISDIR(info.st_mode), "backup-directory")
    else:
        require(stat.S_ISREG(info.st_mode) and info.st_nlink == 1, "backup-file")
    require(info.st_uid == os.geteuid() and not info.st_mode & 0o077, "backup-permissions")


def check_backup(files, previous):
    private(STATE / GUARD)
    guard = json.loads((STATE / GUARD).read_bytes())
    backup = Path(guard[PROTECTION["pointerField"]])
    require(guard["oldMigrationSha256"] == previous and backup.parent == STATE / PROTECTION["parent"]
            and backup.name != "..", "backup-pointer")
    private(backup.parent, directory=True)
    private(backup, directory=True)
    require({path.name for path in backup.iterdir()} == set(files), "backup-contents")
    for name, expected in files.items():
        private(backup / name)
        require((backup / name).read_bytes() == expected, "backup-contents")
    private(STATE / CONFIG)
    require((STATE / CONFIG).read_bytes() == files[CONFIG], "service-config")
    return backup


def check_receipt(config, retry):
    private(STATE / RESULT)
    receipt = json.loads((STATE / RESULT).read_bytes())
    start = config["targetCount"] if retry else config["previousCount"]
    require(receipt["passed"] is True and receipt["databaseChecked"] is True
            and receipt["sourceCommit"] == config["sourceCommit"]
            and receipt["applicationMigrationSha256"] == config["targetDigest"]
            and receipt["schemaChanged"] is (config["previousDigest"] != config["targetDigest"])
            and receipt["migrationsRun"] is (start < config["targetCount"])
            and type(receipt["previousMigrations"]) is int and receipt["previousMigrations"] == start
            and type(receipt["verifiedMigrations"]) is int and receipt["verifiedMigrations"] == config["targetCount"],
            "upgrade-receipt")


def lifecycle_env(root):
    return {"PATH": "/usr/bin:/bin", "LANG": "C.UTF-8", "SYNOPKG_PKGDEST": str(root),
            "SYNOPKG_PKGVAR": str(STATE), "SYNOPKG_TEMP_LOGFILE": str(STATE / "dsm.log")}


def lifecycle_command(root, action, expected=0, protection=None):
    if protection:
        command = [sys.executable, "-IB", "/protection/sspks-upgrade", PACKAGE, protection, "1", action]
    elif action in ("preupgrade", "postupgrade"):
        command = ["/bin/sh", "/hooks/" + action]
    else:
        command = [sys.executable, "-IB", str(root / PROFILE["controller"]), action,
                   "--root", str(root), "--state", str(STATE)]
    result = subprocess.run(command, cwd=root, env=lifecycle_env(root), stdin=subprocess.DEVNULL, stdout=subprocess.DEVNULL,
                            stderr=subprocess.DEVNULL, timeout=300)
    require(result.returncode == expected, ("protection-" if protection else "lifecycle-") + action)
    log = STATE / "dsm.log"
    require(not os.path.lexists(log) or (log.is_file() and log.stat().st_size == 0), "dsm-log")


@contextmanager
def native_service(root):
    # On Docker Desktop, /proc/<node>/exe points to Rosetta. The controller's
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
    private(STATE / CONFIG)
    private(STATE / RESULT)
    require((STATE / CONFIG).read_bytes() == files[CONFIG]
            and (STATE / RESULT).read_bytes() == receipt, "protection-retained")


def lifecycle(action, root, config):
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
            lifecycle_command(root, "preupgrade")
            if protection:
                lifecycle_command(root, "capture", protection=protection)
        require(not os.path.lexists(STATE / RESULT), "stale-result")
        check_backup(files, config["previousDigest"])
        return
    lifecycle_command(root, "postupgrade")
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
        config = json.load(sys.stdin)
        configure(config["profile"], config["package"])
        require(source in ("previous", "target"), "arguments")
        if action in ("migrate", "http"):
            probe(Path("/") / source, config, action == "migrate")
        else:
            require((action, source) in (("preupgrade", "previous"), ("postupgrade", "target"),
                                         ("retry", "target")), "arguments")
            lifecycle(action, Path("/") / source, config)
    except Failure as error:
        raise SystemExit(str(error))
    except OSError as error:
        raise SystemExit("probe-os-" + str(error.errno))
    except Exception:
        raise SystemExit("probe-failed")
