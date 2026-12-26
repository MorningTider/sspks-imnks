"""Private probe for the disposable, network-isolated BookOrbit test container."""
import http.client
import json
import os
from pathlib import Path
import secrets
import signal
import subprocess
import sys
import time


STATE = Path("/tmp/acceptance")
BOOKS = STATE / "books"
PORT = 18430
ROOT = "http://127.0.0.1:" + str(PORT)
SAMPLE = "第一章 升级验收\n原生书库只读比对\n第二章 测试\n保留原始字节\n".encode()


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


def probe(root, config, migrate):
    for name in ("home", "data", "books"):
        (STATE / name).mkdir(mode=0o700, parents=True, exist_ok=True)
    env = {
        "PATH": str(root / "bin") + ":/usr/bin:/bin", "LD_LIBRARY_PATH": str(root / "lib"),
        "HOME": str(STATE / "home"), "NODE_ENV": "production", "HOST": "127.0.0.1",
        "APP_DATA_PATH": str(STATE / "data"), "BOOKS_PATH": str(BOOKS), "LIBRARY_BROWSE_ROOT": str(BOOKS),
        "BOOK_DOCK_PATH": str(STATE / "data/bookdock"), "COVER_SLOTS_BACKFILL_MODE": "skip",
        "APP_URL": ROOT, "PORT": str(PORT), "JWT_SECRET": config["jwt"], "SETUP_BOOTSTRAP_TOKEN": config["bootstrap"],
        "AI_ENCRYPTION_KEY": config["key"], "PODCAST_ENCRYPTION_KEY": config["key"],
        "FFMPEG_PATH": str(root / "bin/ffmpeg"), "FFPROBE_PATH": str(root / "bin/ffprobe"),
        "DATABASE_URL": "postgresql://probe:" + config["db"] + "@127.0.0.1:5432/bookorbit_spk_pathcheck_acceptance",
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
        deadline = time.monotonic() + 180
        while time.monotonic() < deadline:
            require(service.poll() is None, "service-exit")
            try:
                if json.loads(request("health", 200))["status"] == "ok":
                    break
            except (OSError, http.client.HTTPException, Failure):
                pass
            time.sleep(1)
        else:
            raise Failure("health-timeout")
        exercise(root == Path("/previous"), config)
        require(service.poll() is None, "service-exit")
    finally:
        if service.poll() is None:
            os.killpg(service.pid, signal.SIGTERM)
            service.wait(timeout=20)


if __name__ == "__main__":
    # The host never invokes this probe directly. Do not accept external DB or application URLs.
    try:
        # Docker Desktop can expose inactive tunnel devices in a network=none namespace.
        live = {flags.parent.name for flags in Path("/sys/class/net").glob("*/flags")
                if int(flags.read_text().strip(), 16) & 1}
        require(os.geteuid() != 0 and Path("/.dockerenv").exists() and live == {"lo"}, "not-isolated")
        os.umask(0o077)
        action, source = sys.argv[1:]
        require(action in ("migrate", "http") and source in ("previous", "target"), "arguments")
        probe(Path("/") / source, json.load(sys.stdin), action == "migrate")
    except Failure as error:
        raise SystemExit(str(error))
    except OSError as error:
        raise SystemExit("probe-os-" + str(error.errno))
    except Exception:
        raise SystemExit("probe-failed")
