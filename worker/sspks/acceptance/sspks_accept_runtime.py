"""Run a declarative upgrade plan inside the worker's disposable, networkless container."""
from contextlib import closing
from copy import deepcopy
import hashlib
import http.client
from http.cookies import SimpleCookie
import json
import os
from pathlib import Path
import re
import secrets
import shutil
import signal
import socket
import sqlite3
import subprocess
import time
from urllib.parse import quote, unquote


PREVIOUS, TARGET = Path("/previous"), Path("/target")
PHASES = ("SEED", "VERIFY", "AFTER", "RESTART", "RESTORE")
STAGE_LABELS = {
    "INSTALL": "模拟安装",
    "PREINST": "候选包安装前脚本",
    "POSTINST": "候选包安装后脚本",
    "FIRST_START": "候选包首次启动",
    "FIRST_STOP": "候选包首次停止",
    "PREUNINST": "候选包卸载前脚本",
    "POSTUNINST": "候选包卸载后脚本",
    "SEED": "升级前",
    "BACKUP": "备份",
    "UPGRADE": "执行升级脚本",
    "VERIFY": "升级后",
    "AFTER": "升级后写入",
    "RESTART": "重启后",
    "RESTORING": "还原备份",
    "RESTORE": "恢复后",
}
VARIABLE = re.compile(r"\{\{([A-Za-z_][A-Za-z0-9_]{0,63})}}")
IDENTIFIER = re.compile(r"[A-Za-z_][A-Za-z0-9_]{0,63}")
LIMIT = 1 << 20
QUIET = dict(stdin=subprocess.DEVNULL, stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL,
             start_new_session=True)
SUCCESS = {
    "process": "旧版、新版和恢复后的服务均已完成启停检查",
    "tcp": "服务启动后端口可连接，停止后端口已释放",
    "http": "各次启动后健康接口均直接返回 HTTP 2xx",
    "upgrade": "已在原数据目录完成程序切换与启动检查",
    "restart": "新版已停止并重新启动",
    "files": "持久化目录的样本文件或指定文件内容保持一致",
    "sqlite": "SQLite 完整性、外键和原有非空表已复核",
    "backup": "临时数据目录备份已还原，内容摘要和旧版启动检查通过",
    "api": "已执行全部声明的接口检查",
}
CANDIDATE_SUCCESS = {
    "install": "候选包已在独立容器中执行安装前后脚本，首次启动、就绪与停止检查通过",
    "uninstall": "候选包卸载前后脚本均执行成功，未残留服务进程或指定端口监听",
}
MISSING_HOOKS = {
    "install": "候选包缺少 preinst 或 postinst，无法验证全新安装",
    "uninstall": "候选包缺少 preuninst 或 postuninst，无法验证卸载",
}
FAILURE = {
    "install": "安装脚本、首次启动、就绪或停止检查失败",
    "uninstall": "卸载保护已阻止操作、卸载脚本失败或服务仍在运行",
    "process": "应用安装、进程状态或启停检查失败",
    "tcp": "本机端口未按预期监听或释放",
    "http": "健康接口未在启动时限内直接返回 HTTP 2xx。请核对路径、端口及登录跳转",
    "upgrade": "升级脚本未完成或存在待处理的恢复标记",
    "restart": "升级后重启未完成",
    "files": "持久化路径无效、文件丢失或内容变化",
    "sqlite": "数据库缺失、损坏、外键异常或原有非空表丢失",
    "backup": "数据目录不适合备份或还原内容不一致",
    "api": "接口步骤配置、请求或响应断言未通过",
}


def candidate_checks(plan):
    required = plan.get("required", [])
    if "uninstall" in required:
        return ("install", "uninstall")
    return ("install",) if "install" in required else ()


def require(condition):
    if not condition:
        raise ValueError("invalid exercise")


def local_path(root, relative):
    require(root.is_dir() and not root.is_symlink())
    require(isinstance(relative, str) and 0 < len(relative) <= 512 and "\\" not in relative)
    path = root
    for part in relative.split("/"):
        require(part not in ("", ".", ".."))
        path = path / part
        require(not path.is_symlink())
    return path


def render(value, variables, *, url=False):
    if isinstance(value, list):
        return [render(v, variables) for v in value]
    if isinstance(value, dict):
        return {k: render(v, variables) for k, v in value.items()}
    if not isinstance(value, str):
        return value
    if not url and (match := VARIABLE.fullmatch(value)):
        return variables[match[1]]
    def expand(match):
        text = str(variables[match[1]])
        return quote(text, safe="") if url else text
    return VARIABLE.sub(expand, value)


def field(data, selector):
    require(isinstance(selector, str) and 0 < len(selector) <= 256)
    for part in selector.split("."):
        if isinstance(data, list) and part.isdecimal():
            data = data[int(part)]
        else:
            require(isinstance(data, dict))
            data = data[part]
    return data


def local_url(path):
    require(isinstance(path, str) and path.startswith("/") and len(path) <= 2048 and path.isascii())
    decoded = unquote(path)
    require(not decoded.startswith("//") and "\\" not in decoded and "#" not in path
            and not re.search(r"[\x00-\x1f\x7f]", decoded)
            and not set(decoded.split("?", 1)[0].split("/")).intersection({".", ".."}))
    return path


def media_matches(kind, raw):
    """Check binary headers in the bounded response. No external codec or file access."""
    if kind == "png":
        return len(raw) >= 33 and raw.startswith(b"\x89PNG\r\n\x1a\n\0\0\0\rIHDR")
    if kind == "jpeg":
        return len(raw) >= 10 and raw.startswith(b"\xff\xd8\xff") and raw.endswith(b"\xff\xd9")
    if kind == "mp4":
        return len(raw) >= 16 and raw[4:8] == b"ftyp" and 16 <= int.from_bytes(raw[:4], "big") <= len(raw)
    if kind == "wav":
        return len(raw) >= 44 and raw.startswith(b"RIFF") and raw[8:12] == b"WAVE"
    return False


class Client:
    """One loopback origin. Ignore proxies and redirects. Never emit application responses."""

    def __init__(self, port, anonymous_groups=None):
        self.port = port
        self.values = {"sample": secrets.token_hex(12), "password": secrets.token_hex(16) + "9!A"}
        self.cookies = SimpleCookie()
        groups = anonymous_groups or {}
        samples = {name: secrets.token_hex(12) for name in set(groups.values())}
        self.samples = {step: samples[name] for step, name in groups.items()}

    def request(self, method, path, headers, body, expected, *, anonymous=False):
        require(type(self.port) is int and 0 < self.port < 65536)
        with closing(http.client.HTTPConnection("127.0.0.1", self.port, timeout=3)) as connection:
            connection.request(method, local_url(path), body=body, headers=headers)
            response = connection.getresponse()
            if expected is None:
                return 200 <= response.status < 300
            require(response.status == expected)
            if not anonymous:
                for cookie in response.headers.get_all("Set-Cookie", []):
                    self.cookies.load(cookie)
            data = response.read(LIMIT + 1)
            require(len(data) <= LIMIT)
            return data

    def check(self, step):
        sample = self.samples.get(step.get("id"))
        values = dict(self.values, sample=sample) if sample else self.values
        method, status = step.get("method", "GET"), step.get("status", 200)
        require(method in ("GET", "POST", "PUT", "PATCH", "DELETE") and type(status) is int and 100 <= status <= 599)
        headers = {}
        for key, value in step.get("headers", {}).items():
            key = key.lower()
            require(re.fullmatch("[a-z][a-z0-9-]{0,63}", key)
                    and key not in {"host", "connection", "content-length", "transfer-encoding", "upgrade",
                                    "expect", "trailer", "te", "cookie", "forwarded"}
                    and not key.startswith(("proxy-", "x-forwarded-")))
            rendered = render(value, values)
            require(isinstance(rendered, str) and len(rendered) <= 8192 and not re.search(r"[\r\n\0]", rendered))
            headers[key] = rendered
        if self.cookies and not sample:
            headers["cookie"] = "; ".join(f"{v.key}={v.coded_value}" for v in self.cookies.values())
        body = None
        if "body" in step:
            body = json.dumps(render(step["body"], values), allow_nan=False).encode()
            require(len(body) <= LIMIT)
            headers.setdefault("content-type", "application/json")
        path = render(step["path"], values, url=True)
        if (step.get("phase") in ("VERIFY", "RESTART", "RESTORE")
                and "{{sample}}" in json.dumps(step.get("expect"))
                and not any("{{sample}}" in json.dumps(step.get(k)) for k in ("body", "path", "headers"))):
            # Captured IDs and session cookies can echo a sample indirectly. Such a request proves no storage.
            sent = (path, json.dumps(headers), (body or b"").decode())
            require(all(values["sample"] not in unquote(part).lower() for part in sent))
        raw = self.request(method, path, headers, body, status, anonymous=bool(sample))
        if "media" in step:
            require(media_matches(step["media"], raw))
        if not step.get("capture") and not step.get("expect"):
            return
        data = json.loads(raw)
        for key, value in render(step.get("expect", {}), values).items():
            actual = field(data, key)
            require(type(actual) is type(value) and actual == value)
        for key, selector in step.get("capture", {}).items():
            require(IDENTIFIER.fullmatch(key) and key not in ("sample", "password"))
            value = field(data, selector)
            require(type(value) in (str, int, float, bool) and 0 < len(str(value)) <= 4096)
            self.values[key] = value


def digest(path):
    require(path.is_file() and not path.is_symlink() and path.stat().st_nlink == 1)
    hasher = hashlib.sha256()
    with path.open("rb") as stream:
        while chunk := stream.read(1024 * 1024):
            hasher.update(chunk)
    return hasher.digest()


def inventory(folder):
    require(folder.is_dir() and not folder.is_symlink())
    result = {}
    for item in folder.rglob("*"):
        require(not item.is_symlink() and len(result) < 50000)
        result[item.relative_to(folder)] = None if item.is_dir() else digest(item)
    return result


def samples(data, paths):
    result, created = {}, set()
    for relative in paths:
        path = local_path(data, relative)
        if not path.is_file():
            path.mkdir(mode=0o700, parents=True, exist_ok=True)
            path = path / (".upgrade-" + secrets.token_hex(12))
            with path.open("xb") as stream:
                stream.write(secrets.token_bytes(32))
            created.add(path.relative_to(data))
        result[str(path.relative_to(data))] = digest(path)
    return result, created


def sqlite_state(data, paths):
    tables = set()
    for relative in paths:
        path = local_path(data, relative)
        require(path.is_file() and path.stat().st_size > 0)
        deadline = time.monotonic() + 12
        with closing(sqlite3.connect(path.as_uri() + "?mode=ro", uri=True, timeout=2)) as db:
            db.set_progress_handler(lambda: int(time.monotonic() > deadline), 5000)
            db.execute("PRAGMA trusted_schema=OFF")
            db.execute("PRAGMA query_only=ON")
            require(db.execute("PRAGMA integrity_check(1)").fetchone() == ("ok",))
            require(db.execute("PRAGMA foreign_key_check").fetchone() is None)
            for (name,) in db.execute("SELECT name FROM sqlite_master WHERE type='table'"):
                if name.startswith("sqlite_"):
                    continue
                escaped = name.replace('"', '""')
                if db.execute(f'SELECT 1 FROM "{escaped}" LIMIT 1').fetchone():
                    tables.add((relative, name))
    return tables


def live_pids():
    result = set()
    for stat in Path("/proc").glob("[0-9]*/stat"):
        try:
            parts = stat.read_text(errors="replace").rsplit(")", 1)[1].split()
            if parts[0] not in {"Z", "X"}:
                result.add((stat.parent.name, parts[19]))
        except (FileNotFoundError, ProcessLookupError):
            continue
    return result


def listening(port):
    try:
        with socket.create_connection(("127.0.0.1", port), timeout=1):
            return True
    except OSError:
        return False


class Retryable(Exception):
    """Only these infrastructure conditions are candidates for an isolated retry."""


def wait_for(check, seconds, reason="READY_TIMEOUT"):
    deadline = time.monotonic() + seconds
    while True:
        try:
            if check():
                return
        except (OSError, http.client.HTTPException):
            pass
        if time.monotonic() >= deadline:
            raise Retryable(reason)
        time.sleep(0.2)


def checkpoint(plan, operation):
    """Stop at a phase boundary until the trusted worker has snapshotted or restored its services."""
    secret = (plan.get("serviceEnv") or {}).get("SSPKS_CHECKPOINT")
    if not plan.get("services") and not secret:
        return False
    require(secret and re.fullmatch("[a-f0-9]{48}", secret))
    def signal_path(action):
        token = hashlib.sha256((secret + operation + action).encode()).hexdigest()
        return Path("/tmp/.accept-" + token)

    signal_path("request").mkdir(mode=0o700)
    done, failed = signal_path("done"), signal_path("failed")
    deadline = time.monotonic() + 240
    while not done.is_dir():
        require(time.monotonic() < deadline and not os.path.lexists(failed))
        time.sleep(0.2)
    require(not done.is_symlink())
    return any(s["kind"] in {"postgres", "mysql"} for s in plan.get("services", []))


class Service:
    def __init__(self, plan, data, client):
        self.plan = plan
        self.data = data
        self.client = client
        self.port = plan.get("port")
        self.seconds = plan.get("startupSeconds") or 30
        require(type(self.seconds) is int and 1 <= self.seconds <= 180)
        require(self.port is None or type(self.port) is int and 1 <= self.port < 65536)
        self.child = None
        self.active = None

    def variables(self, root):
        return {**{k: self.client.values[k] for k in ("sample", "password")},
                "data": str(self.data), "root": str(root), "port": str(self.port or "")}

    def environment(self, root, status):
        plan = self.plan
        version = plan["version"]
        old_version = plan.get("previousVersion") or version
        env = {
            "HOME": str(self.data), "PATH": "/usr/local/bin:/usr/bin:/bin", "LANG": "C.UTF-8",
            "SYNOPKG_PKGDEST": str(root), "SYNOPKG_PKGVAR": str(self.data),
            "SYNOPKG_PKG_STATUS": status, "SYNOPKG_PKGNAME": plan["packageId"],
            "SYNOPKG_PKGVER": old_version if root == PREVIOUS and status != "UPGRADE" else version,
            "SYNOPKG_TEMP_LOGFILE": str(self.data.parent / "dsm.log"),
            "SPK_DATA_DIR": str(self.data),
        }
        if status == "UPGRADE":
            env["SYNOPKG_OLD_PKGVER"] = old_version
        if self.port:
            env.update(SYNOPKG_PKGPORT=str(self.port), PORT=str(self.port))
        for key, value in (plan.get("serviceEnv") or {}).items():
            if key == "SSPKS_CHECKPOINT":
                continue
            require(IDENTIFIER.fullmatch(key) and key not in env
                    and key not in {"BASH_ENV", "ENV", "IFS", "SHELLOPTS", "BASHOPTS", "CDPATH"}
                    and not key.startswith(("LD_", "DYLD_", "SYNOPKG_", "PYTHON")))
            text = render(value, self.variables(root))
            require(isinstance(text, str) and len(text) <= 4096 and "\0" not in text)
            env[key] = text
        return env

    def hook(self, root, name, status, action=None, scripts=None):
        script = Path(str(scripts or root) + "-scripts") / name
        if not os.path.lexists(script) and action is None:
            return False
        require(script.is_file() and not script.is_symlink())
        args = [str(script)] + ([action] if action else [])
        destination = root
        if name == "preinst" and status == "UPGRADE":
            # DSM has removed the previous program and not yet unpacked the target.
            destination = self.data.parent / "pending-install"
            require(not os.path.lexists(destination))
        result = subprocess.run(args, cwd=root if destination == root else self.data,
                                env=self.environment(destination, status),
                                timeout=5 if action == "status" else max(30, self.seconds), **QUIET)
        if action == "status":
            return result.returncode == 0
        require(result.returncode == 0)
        return True

    def alive(self):
        if self.child is not None:
            return self.child.poll() is None
        # The Linux runner has procfs. Portable test hosts can only corroborate status with a real listener.
        running = bool(live_pids() - self.before) if Path("/proc/self/stat").exists() else (
            self.port and listening(self.port))
        return running and self.hook(self.active, "start-stop-status", "START", "status")

    def start(self, root):
        if self.port and listening(self.port):
            raise Retryable("PORT_BUSY")
        args = self.plan.get("entrypoint")
        if args:
            require(isinstance(args, list) and len(args) <= 64)
            executable = local_path(root, args[0])
            require(executable.is_file() and os.access(executable, os.X_OK))
            arguments = [render(item, self.variables(root)) for item in args[1:]]
            require(all(isinstance(arg, str) and len(arg) < 4096 for arg in arguments))
            self.child = subprocess.Popen([str(executable), *arguments], cwd=root,
                                          env=self.environment(root, "START"), **QUIET)
            self.active = root
        else:
            self.before = live_pids()
            self.active = root
            self.hook(root, "start-stop-status", "START", "start")
        time.sleep(0.2)
        wait_for(self.alive, self.seconds, "START_TIMEOUT")

    def ready(self, report, *, candidate=False):
        if self.port:
            if not candidate:
                report.current = "tcp"
            wait_for(lambda: listening(self.port), self.seconds)
            if health := self.plan.get("healthPath"):
                if not candidate:
                    report.current = "http"
                wait_for(lambda: self.client.request("GET", health, {}, None, None), self.seconds)

    def stop(self):
        if self.active is None:
            return
        root, self.active = self.active, None
        if self.child is not None:
            child, self.child = self.child, None
            try:
                os.killpg(child.pid, signal.SIGTERM)
                child.wait(timeout=15)
            finally:
                try:
                    os.killpg(child.pid, signal.SIGKILL)
                except ProcessLookupError:
                    pass
                child.wait(timeout=5)
        else:
            self.hook(root, "start-stop-status", "STOP", "stop")
            wait_for(lambda: not live_pids() - self.before, 15)
        if self.port:
            wait_for(lambda: not listening(self.port), 10)


class Report:
    def __init__(self, keys):
        self.stage = "INSTALL"
        self.current = "process"
        self.rows = {}
        for key in keys:
            self.set(key, "SKIPPED", "前序检查未完成")

    def set(self, key, status, detail):
        self.rows[key] = {"id": key, "status": status, "detail": detail}

    def passed(self, key):
        self.set(key, "PASSED", CANDIDATE_SUCCESS[key] if key in CANDIDATE_SUCCESS else SUCCESS[key])

    def missing(self, key, reason):
        self.set(key, "UNCOVERED", reason)

    def failed(self, code=None):
        if code == "PORT_BUSY" and "tcp" in self.rows:
            self.current = "tcp"
        category = self.current.split(".", 1)[0]
        self.set(category, "FAILED", FAILURE[category])
        self.rows[category]["stage"] = self.stage
        if code:
            self.rows[category]["code"] = code
        if self.current != category:
            self.set(self.current, "FAILED", FAILURE[category])
            self.rows[self.current]["stage"] = self.stage


def exercise_candidate(plan, state, report):
    """Run the candidate on empty storage, independent of the upgrade baseline and its services."""
    report.stage, report.current = "PREINST", "install"
    data = state / "data"
    data.mkdir(mode=0o700)
    service = Service(plan, data, Client(plan.get("port")))
    before = live_pids()
    def hooks(key, names):
        report.current = key
        for name in names:
            report.stage = name.upper()
            if not service.hook(TARGET, name, key.upper()):
                report.missing(key, MISSING_HOOKS[key])
                return False
        return True

    if not hooks("install", ("preinst", "postinst")):
        return
    report.stage = "FIRST_START"
    try:
        service.start(TARGET)
        service.ready(report, candidate=True)
        require(service.alive())
        report.stage = "FIRST_STOP"
    finally:
        service.stop()
    wait_for(lambda: not live_pids() - before, 15)
    report.passed("install")
    if "uninstall" in report.rows:
        if not hooks("uninstall", ("preuninst", "postuninst")):
            return
        require(not live_pids() - before and not (service.port and listening(service.port)))
        report.passed("uninstall")


def exercise(plan, state, report):
    data, backup = state / "data", state / "backup"
    data.mkdir(mode=0o700)
    client = Client(plan.get("port"), plan.get("anonymousGroups"))
    service = Service(plan, data, client)
    checks = plan.get("checks") or []
    directories = plan.get("dataPaths") or []
    databases = plan.get("sqlitePaths") or []
    health = plan.get("healthPath")
    if not service.port:
        report.missing("tcp", "未指定监听端口")
    if not service.port or not health:
        report.missing("http", "未指定端口或健康检查路径")
    if not directories:
        report.missing("files", "未指定持久化路径")
    if not databases:
        report.missing("sqlite", "未指定 SQLite 数据库")
    if not checks:
        report.missing("api", "没有可执行的接口步骤")
    report.current = "api"
    require(isinstance(checks, list) and len(checks) <= 64)
    for check in checks:
        require(re.fullmatch(r"[A-Za-z0-9_-]{1,64}", check["id"]) and check["phase"] in PHASES
                and "api." + check["id"] not in report.rows and service.port)
        report.set("api." + check["id"], "SKIPPED", "尚未执行到此步骤")

    def phase(root, *phases):
        report.stage = phases[0]
        report.current = "restart" if "RESTART" in phases else "process"
        try:
            service.start(root)
            service.ready(report)
            for name in phases:
                for step in checks:
                    if step["phase"] == name:
                        report.stage = name
                        report.current = "api." + step["id"]
                        client.check(step)
                        report.set(report.current, "PASSED", "接口响应符合预期")
            report.stage = phases[0]
            report.current = "process"
            require(service.alive())
        finally:
            service.stop()

    report.current = "process"
    service.hook(PREVIOUS, "preinst", "INSTALL")
    service.hook(PREVIOUS, "postinst", "INSTALL")
    phase(PREVIOUS, "SEED")
    old_values, old_cookies = client.values.copy(), deepcopy(client.cookies)
    report.current = "files"
    markers, generated = samples(data, directories)
    report.current = "sqlite"
    tables = sqlite_state(data, databases)

    def verify_storage():
        report.current = "files"
        for path, checksum in markers.items():
            require(digest(local_path(data, path)) == checksum)
        report.current = "sqlite"
        require(tables <= sqlite_state(data, databases))

    report.stage = "BACKUP"
    report.current = "backup"
    manifest = inventory(data)
    shutil.copytree(data, backup, symlinks=True)
    require(inventory(backup) == manifest)
    has_database = checkpoint(plan, "backup")
    report.stage = "UPGRADE"
    report.current = "upgrade"
    service.hook(PREVIOUS, "preupgrade", "UPGRADE", scripts=TARGET)
    service.hook(TARGET, "preinst", "UPGRADE")
    service.hook(TARGET, "postinst", "UPGRADE")
    service.hook(TARGET, "postupgrade", "UPGRADE")
    phase(TARGET, "VERIFY", "AFTER")
    report.current = "upgrade"
    require(not any(os.path.lexists(data / name) for name in
                    (".sspks-upgrade-pending", ".sspks-recovery-review", ".sspks-recovery-ready")))
    verify_storage()
    report.passed("upgrade")
    phase(TARGET, "RESTART")
    verify_storage()
    report.passed("restart")

    report.stage = "RESTORING"
    report.current = "backup"
    require(inventory(backup) == manifest)
    data.rename(state / "upgraded")
    shutil.copytree(backup, data, symlinks=True)
    require(inventory(data) == manifest)
    checkpoint(plan, "restore")
    client.values, client.cookies = old_values, old_cookies
    phase(PREVIOUS, "RESTORE")
    verify_storage()
    # File probes prove directory preservation, not recovery of data written by the application.
    if not has_database and not any(checksum and path not in generated for path, checksum in manifest.items()):
        report.missing("backup", "旧版未产生可恢复的文件")
    for key in SUCCESS:
        if report.rows[key]["status"] == "SKIPPED":
            report.passed(key)


def run(plan: dict, state: Path, *, candidate=False) -> list[dict]:
    """Use only scratch data and synthetic credentials. Never return raw diagnostics."""
    report = Report(candidate_checks(plan) if candidate else SUCCESS)
    try:
        if candidate:
            exercise_candidate(plan, state, report)
        else:
            exercise(plan, state, report)
    except Retryable as retry:
        report.failed(retry.args[0])
    except Exception:
        report.failed()
    return list(report.rows.values())
