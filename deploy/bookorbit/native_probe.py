"""Private probe for the disposable, network-isolated BookOrbit test container."""
from contextlib import contextmanager
import http.client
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
BOOKS = STATE / "books"
PORT = 18430
ROOT = "http://127.0.0.1:" + str(PORT)
SAMPLE = "第一章 升级验收\n原生书库只读比对\n第二章 测试\n保留原始字节\n".encode()
GUARD = "upgrade-guard.json"
RESULT = "schema-upgrade-result.json"


class Failure(Exception):
    pass


def require(condition, step):
    if not condition:
        raise Failure(step)


def request(path, status, data=None, token=None, headers=None):
    connection = http.client.HTTPConnection("127.0.0.1", PORT, timeout=40)
    fields = dict(headers or {})
    if token:
        fields["Authorization"] = "Bearer " + token
    if isinstance(data, dict):
        fields["Content-Type"] = "application/json"
        data = json.dumps(data).encode()
    try:
        connection.request("POST" if data is not None else "GET", "/api/v1/" + path, data, fields)
        response = connection.getresponse()
        require(response.status == status, "http-" + str(response.status))
        return response.read(2 * 1024 * 1024)
    finally:
        connection.close()


def upload(library, token, name):
    boundary = secrets.token_hex(24)
    sample = SAMPLE + name.encode()
    content = (f'--{boundary}\r\nContent-Disposition: form-data; name="file"; filename="{name}.txt"\r\n'
               'Content-Type: text/plain\r\n\r\n').encode() + sample + f"\r\n--{boundary}--\r\n".encode()
    result = request(f"libraries/{library}/upload", 201, content, token,
                     {"Content-Type": "multipart/form-data; boundary=" + boundary})
    book = json.loads(result)["bookId"]
    verify_book(book, token, name)
    return book


def verify_book(book, token, name):
    require(type(book) is int and book > 0, "invalid-book")
    detail = json.loads(request(f"books/{book}", 200, token=token))
    file_id = next(item["id"] for item in detail["files"] if item["format"] == "txt")
    path = f"books/files/{file_id}/serve"
    require(request(path, 200, token=token) == SAMPLE + name.encode(), "content")
    require(request(path, 206, token=token, headers={"Range": "bytes=0-11"}) == SAMPLE[:12], "range")


def exercise(previous, config):
    account = {"username": "schema_probe", "password": config["password"]}
    if previous:
        require(json.loads(request("auth/setup-status", 200))["needsSetup"] is True, "not-clean")
        request("auth/setup", 201, dict(account, name="Schema Probe", email="probe@example.test"),
                headers={"x-setup-token": config["bootstrap"]})
    credentials = json.loads(request("auth/login", 200, dict(account, clientKind="native")))
    token = credentials["accessToken"]
    require(bool(token), "login")
    sample = STATE / "sample.json"
    if previous:
        library = json.loads(request("libraries", 201, {
            "name": "隔离升级验收", "icon": "book", "folders": [str(BOOKS)], "watch": False,
        }, token))["id"]
        book = upload(library, token, "before")
        sample.write_text(json.dumps([library, book]))
    else:
        library, book = json.loads(sample.read_text())
        verify_book(book, token, "before")
        require(upload(library, token, "after") != book, "new-import")


def application_env(config):
    return {
        "LIBRARY_BROWSE_ROOT": str(BOOKS), "COVER_SLOTS_BACKFILL_MODE": "skip",
        "APP_URL": ROOT, "JWT_SECRET": config["jwt"], "SETUP_BOOTSTRAP_TOKEN": config["bootstrap"],
        "AI_ENCRYPTION_KEY": config["key"], "PODCAST_ENCRYPTION_KEY": config["key"],
        "DATABASE_URL": "postgresql://probe:" + config["db"] + "@127.0.0.1:5432/bookorbit_spk_pathcheck_acceptance",
    }


def wait_healthy(process):
    deadline = time.monotonic() + 180
    while time.monotonic() < deadline:
        require(process is None or process.poll() is None, "service-exit")
        try:
            if json.loads(request("health", 200))["status"] == "ok":
                return
        except (OSError, http.client.HTTPException, Failure):
            pass
        time.sleep(1)
    raise Failure("health-timeout")


def probe(root, config, migrate):
    for name in ("home", "data", "books"):
        (STATE / name).mkdir(mode=0o700, parents=True, exist_ok=True)
    env = {
        **application_env(config),
        "PATH": str(root / "bin") + ":/usr/bin:/bin", "LD_LIBRARY_PATH": str(root / "lib"),
        "HOME": str(STATE / "home"), "NODE_ENV": "production", "HOST": "127.0.0.1",
        "APP_DATA_PATH": str(STATE / "data"), "BOOKS_PATH": str(BOOKS),
        "BOOK_DOCK_PATH": str(STATE / "data/bookdock"), "PORT": str(PORT),
        "FFMPEG_PATH": str(root / "bin/ffmpeg"), "FFPROBE_PATH": str(root / "bin/ffprobe"),
    }
    options = dict(cwd=root / "app", env=env, stdout=subprocess.DEVNULL,
                   stderr=subprocess.DEVNULL, stdin=subprocess.DEVNULL, start_new_session=True)
    node = [str(root / "bin/node"), "--max-old-space-size=512"]
    if migrate:
        result = subprocess.run(node + ["dist/scripts/migrate.js"], timeout=180, **options)
        if result.returncode:
            raise SystemExit(41)
        return
    service = subprocess.Popen(node + ["dist/main.js"], **options)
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
    return {"service.json": json.dumps(service).encode(),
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
    backup = Path(guard["configurationBackup"])
    require(guard["oldMigrationSha256"] == previous and backup.parent == STATE / "backups"
            and backup.name != "..", "backup-pointer")
    private(backup.parent, directory=True)
    private(backup, directory=True)
    require({path.name for path in backup.iterdir()} == set(files), "backup-contents")
    for name, expected in files.items():
        private(backup / name)
        require((backup / name).read_bytes() == expected, "backup-contents")
    private(STATE / "service.json")
    require((STATE / "service.json").read_bytes() == files["service.json"], "service-config")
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
        command = [sys.executable, "-IB", "/protection/sspks-upgrade", "bookorbit-native", protection, "1", action]
    elif action in ("preupgrade", "postupgrade"):
        command = ["/bin/sh", "/hooks/" + action]
    else:
        command = [sys.executable, "-IB", str(root / "native-service.py"), action,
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
        process = subprocess.Popen([sys.executable, "-IB", str(root / "native-service.py"), "supervise",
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
    private(STATE / "service.json")
    private(STATE / RESULT)
    require((STATE / "service.json").read_bytes() == files["service.json"]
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
        require(source in ("previous", "target"), "arguments")
        if action in ("migrate", "http"):
            probe(Path("/") / source, json.load(sys.stdin), action == "migrate")
        else:
            require((action, source) in (("preupgrade", "previous"), ("postupgrade", "target"),
                                         ("retry", "target")), "arguments")
            lifecycle(action, Path("/") / source, json.load(sys.stdin))
    except Failure as error:
        raise SystemExit(str(error))
    except OSError as error:
        raise SystemExit("probe-os-" + str(error.errno))
    except Exception:
        raise SystemExit("probe-failed")
