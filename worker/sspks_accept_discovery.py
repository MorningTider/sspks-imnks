"""Extract bounded, non-secret project facts from a pinned Git tree and the delivered artifact."""
from __future__ import annotations

import hashlib
import os
from pathlib import Path
import re
import subprocess
import tempfile

from sspks_accept_plan import METHODS, SERVICES, encoded, parse, relative, validate
from sspks_core import require_active_attempt, record_build_output

LANGUAGES = {"go.mod": "Go", "package.json": "Node.js", "pom.xml": "Java / Maven",
             "build.gradle": "JVM / Gradle", "build.gradle.kts": "JVM / Gradle",
             "requirements.txt": "Python", "pyproject.toml": "Python", "cargo.toml": "Rust",
             "composer.json": "PHP", "gemfile": "Ruby", "cmakelists.txt": "C/C++", "global.json": ".NET"}
MANIFESTS = {"dockerfile", "compose.yaml", "compose.yml", "docker-compose.yaml", "docker-compose.yml",
             "openapi.json", "swagger.json", "openapi.yaml", "openapi.yml", "application.properties",
             "appsettings.json", "application.yml", "application.yaml", "config.json", "config.toml",
             "nginx.conf", "makefile", "pytest.ini", "config.yaml", "config.yml", "start-stop-status",
             "preupgrade", "postupgrade", "info", "run", "start.sh", "service.sh"} | LANGUAGES.keys()
MANIFEST_NAMES = {name.encode() for name in MANIFESTS}
FRAMEWORKS = ("fastapi", "flask", "django", "spring-boot", "express", "nestjs", "gin-gonic", "aspnetcore",
              "laravel", "actix-web", "rails", "react", "vue", "svelte", "angular")
DRIVERS = {"postgres": r"postgres(?:ql)?|psycopg\d?|asyncpg|pgx", "mysql": r"mysql\w*|pymysql",
           "redis": r"(?:ioredis|redis)", "rabbitmq": r"rabbitmq|amqplib|pika|amqp", "sqlite": r"sqlite3?|better-sqlite3"}
IGNORE = {"node_modules", ".git", "__pycache__", ".venv", "vendor", "python-libs", "site-packages", ".gradle"}
MAX_FILE = 384 * 1024
MAX_EVIDENCE = 112
OPERATIONS = re.compile(r"/[a-zA-Z0-9_./-]{0,140}")


def wanted(path):
    return (len(path.parts) <= 8 and not IGNORE.intersection(path.parts)
            and (path.name.lower() in MANIFESTS or path.suffix in (".csproj", ".sql")
                 or path.name.startswith("test_") or path.name.endswith(("_test.go", "Test.java", ".test.ts"))))


def walk(folder):
    if not folder.is_dir() or folder.is_symlink():
        return
    remaining = 40000
    for base, dirs, files in os.walk(folder):
        require_active_attempt()
        remaining -= len(files) + len(dirs)
        root = Path(base)
        relative_root = root.relative_to(folder)
        dirs[:] = sorted(d for d in dirs if d not in IGNORE and len(relative_root.parts) < 7)
        for name in sorted(files):
            item = root / name
            if (wanted(relative_root / name) and not item.is_symlink()
                    and item.is_file() and item.stat().st_size <= MAX_FILE):
                yield name, item.read_bytes()
        if remaining <= 0:
            return


def git_tree(workspace, commit):
    if (not isinstance(commit, str) or not re.fullmatch("[0-9a-f]{40}", commit)
            or not (workspace / ".git").is_dir() or (workspace / ".git").is_symlink()):
        return
    command = ["git", "-C", str(workspace)]
    env = {"PATH": os.environ["PATH"], "GIT_CONFIG_NOSYSTEM": "1", "GIT_CONFIG_GLOBAL": os.devnull,
           "GIT_NO_LAZY_FETCH": "1", "GIT_TERMINAL_PROMPT": "0"}
    with tempfile.TemporaryFile() as output:
        subprocess.run(command + ["ls-tree", "-rl", commit], stdout=output, stderr=subprocess.DEVNULL,
                       env=env, timeout=12, check=True)
        output.seek(0)
        lines = output.read(8 << 20).splitlines()
        # Favor manifests over test file names in large monorepos.
        for line in sorted(lines, key=lambda row: row.rsplit(b"/", 1)[-1].rsplit(b"\t", 1)[-1].lower() not in MANIFEST_NAMES):
            spec, _, raw = line.partition(b"\t")
            fields = spec.split()
            if len(fields) != 4 or fields[0] not in (b"100644", b"100755") or not fields[3].isdigit():
                continue
            path = Path(os.fsdecode(raw))
            if not wanted(path) or int(fields[3]) > MAX_FILE:
                continue
            require_active_attempt()
            content = subprocess.check_output(command + ["cat-file", "blob", fields[2].decode("ascii")],
                                              env=env, timeout=4, stderr=subprocess.DEVNULL)
            yield path.name, content


def collect(files, origin):
    rows, budget = [], 4 << 20

    def fact(kind, value, source=None):
        row = {"kind": kind, "source": source or label, "value": str(value)}
        if row not in rows and len(rows) < MAX_EVIDENCE:
            rows.append(row)

    def operation(method, path, code):
        if (method in METHODS and OPERATIONS.fullmatch(path) and not path.startswith("//")
                and not re.search(r"/\.|[a-fA-F0-9]{20,}|[A-Za-z0-9_-]{40,}", path)
                and re.fullmatch("2[0-9]{2}", str(code))):
            fact("operation", code, method + " " + path)

    for index, (name, raw) in enumerate(files):
        budget -= len(raw)
        if index >= 144 or budget < 0:
            break
        name = name.lower()
        label = origin + "/" + (name if name in MANIFESTS else "manifest")
        if name.endswith(".sql"):
            fact("migration", "SQL")
            continue
        if name not in MANIFESTS and not name.endswith(".csproj"):
            fact("test", "test-suite")
            continue
        if name in LANGUAGES or name.endswith(".csproj"):
            fact("language", LANGUAGES.get(name, ".NET"))
        if name in ("preupgrade", "postupgrade", "start-stop-status"):
            fact("lifecycle", name)
        text = raw.decode("utf-8", "replace")
        lower = text.lower()
        if name in ("swagger.json", "openapi.json", "openapi.yaml", "openapi.yml"):
            fact("contract", hashlib.sha256(raw).hexdigest())
        if name in ("swagger.json", "openapi.json"):
            try:
                schema = parse(raw)
                for path, actions in schema["paths"].items():
                    for method, definition in actions.items():
                        if isinstance(definition, dict):
                            codes = sorted(k for k in definition.get("responses", {}) if re.fullmatch("2[0-9]{2}", k))
                            if codes:
                                operation(method.upper(), path, codes[0])
            except (KeyError, TypeError, ValueError, RecursionError, AttributeError):
                fact("warning", "openapi-unreadable")
            continue
        if name in ("openapi.yaml", "openapi.yml"):
            route = method = None
            for line in text.splitlines():
                item = line.strip()
                if item.startswith("/") and item.endswith(":"):
                    route, method = item[:-1], None
                elif item.rstrip(":").upper() in METHODS:
                    method = item.rstrip(":").upper()
                elif route and method and (code := re.match(r"""['"]?(2\d\d)['"]?:""", item)):
                    operation(method, route, code[1])
                    method = None
            continue
        if name in LANGUAGES or name.endswith(".csproj"):
            for framework in FRAMEWORKS:
                if framework in lower:
                    fact("framework", framework)
            if name == "package.json" and re.search(r'"test"\s*:', text):
                fact("test", "package-script")
        for service, pattern in DRIVERS.items():
            if re.search(r"\b(?:" + pattern + r")\b", lower):
                fact("dependency", service)
        if "compose" in name or name == "dockerfile":
            fact("container", "compose" if "compose" in name else "dockerfile")
            for service, version in re.findall(
                    r"""(?im)^\s*(?:image\s*:\s*|FROM\s+)['"]?(?:docker\.io/(?:library/)?)?(postgres|redis|mysql|rabbitmq):([1-9]\d?(?:\.\d{1,3}){0,2})(?=[\s'@":-]|$)""", text):
                fact("service", service.lower() + ":" + version)
            if re.search(r"(?im)^\s*(?:volumes:|VOLUME\s+)", text):
                fact("storage", "volume")
        for port in re.findall(r"""(?im)^\s*(?:EXPOSE\s+|(?:adminport|service_port|listen|server\.port|port|http_port)\s*[:=]\s*['"]?)([0-9]{1,5})\b""", text):
            if 0 < int(port) <= 65535:
                fact("port", int(port))
        if name in ("start-stop-status", "run", "start.sh", "service.sh"):
            for path in re.findall(r"""(?:127\.0\.0\.1|localhost):[0-9]+(/(?:api/)?(?:health|ready|status|live)[\w/-]*)""", text):
                fact("health", path)
            for directory in re.findall(r"\$\{?(?:SYNOPKG_PKGVAR|SPK_DATA_DIR)\}?/([A-Za-z0-9_-]+)", text):
                if directory in ("data", "config", "settings", "uploads", "workspace", "storage"):
                    fact("data", directory)
        for path in re.findall(r"""(?:\$\{?(?:SYNOPKG_PKGVAR|SPK_DATA_DIR)\}?/|sqlite:///)([a-zA-Z0-9_./-]{1,128}\.(?:db|sqlite3?))\b""", text):
            if relative(path):
                fact("sqlite", path)
    return rows


def cache_file(digest):
    base = os.environ.get("SPK_UPGRADE_DATA_ROOT")
    if base and isinstance(digest, str) and re.fullmatch("[0-9a-f]{64}", digest):
        return Path(base) / "acceptance-evidence" / (digest + ".json")


def cached(digest):
    try:
        return read_cache(digest)
    except (ValueError, OSError, RecursionError):
        return []


def read_cache(digest):
    file = cache_file(digest)
    if file and not file.parent.is_symlink() and file.is_file() and not file.is_symlink() and file.stat().st_size <= 65536:
        rows = parse(file.read_bytes())
        if isinstance(rows, list) and all(isinstance(x, dict) and set(x) == {"kind", "source", "value"}
                                          and all(isinstance(v, str) for v in x.values()) for x in rows):
            return rows[:MAX_EVIDENCE]
    return []


def remember(workspace, commit, artifact, application_archive):
    """Transfer only derived facts across separate build/application/package tasks by content digest."""
    if not os.environ.get("SPK_UPGRADE_DATA_ROOT") or not artifact:
        return
    try:
        rows = cached(application_archive) or collect(git_tree(workspace, commit), "git")
        if not rows:
            return
        checksum = hashlib.sha256()
        with Path(artifact).open("rb") as stream:
            while block := stream.read(1024 * 1024):
                require_active_attempt()
                checksum.update(block)
        digest = checksum.hexdigest()
        path = cache_file(digest)
        path.parent.mkdir(exist_ok=True, mode=0o700)
        if path.parent.is_symlink():
            return
        with tempfile.NamedTemporaryFile(dir=path.parent, delete=False) as temp:
            temp.write(encoded(rows))
        os.replace(temp.name, path)
        # Keep a bounded, rebuildable cache, separate from artifacts and run reports.
        entries = [(item.stat().st_mtime_ns, item) for item in path.parent.iterdir()
                   if re.fullmatch(r"[0-9a-f]{64}\.json", item.name) and not item.is_symlink() and item.is_file()]
        for _, obsolete in sorted(entries)[:-2048]:
            obsolete.unlink(missing_ok=True)
        record_build_output(f"自动验收已提取 {len(rows)} 条源码特征。\n".encode())
    except (ValueError, OSError, subprocess.SubprocessError):
        record_build_output("无法缓存源码特征，将在验收时分析安装包。\n".encode())


def propose(policy, rows):
    plan = dict(policy)
    by_kind = {}
    for row in rows:
        by_kind.setdefault(row["kind"], set()).add(row["value"])
    def one(kind):
        found = by_kind.get(kind, set())
        return next(iter(found)) if len(found) == 1 else None
    if "port" not in plan:
        declared = {r["value"] for r in rows if r["source"] == "INFO" and r["kind"] == "port"}
        if len(declared) == 1 or one("port"):
            plan["port"] = int(next(iter(declared)) if declared else one("port"))
    if "port" in plan and "healthPath" not in plan:
        health = one("health") or next((r["source"][4:] for r in rows if r["kind"] == "operation"
            and r["source"] in ("GET /health", "GET /healthz", "GET /ready", "GET /health/ready")), None)
        if health:
            plan["healthPath"] = health
    for kind, field in (("data", "dataPaths"), ("sqlite", "sqlitePaths")):
        if field not in plan and kind in by_kind:
            plan[field] = sorted(by_kind[kind])[:16]
    if "services" not in plan:
        versions = {}
        for spec in by_kind.get("service", set()):
            kind, version = spec.split(":")
            if kind in SERVICES:
                versions.setdefault(kind, set()).add(version)
        if versions:
            plan["services"] = [{"kind": k, "version": next(iter(v))}
                                for k, v in sorted(versions.items()) if len(v) == 1]
    if plan.get("port") and "checks" not in plan:
        steps = []
        for row in rows:
            if row["kind"] != "operation" or not row["source"].startswith("GET "):
                continue
            route = row["source"][4:]
            if route in ("/health", "/healthz", "/status", "/ready", "/version", "/health/ready"):
                steps.append({"id": "read" + str(len(steps) + 1), "method": "GET", "path": route,
                              "phase": "VERIFY", "status": int(row["value"])})
        if steps:
            plan["checks"] = steps[:8]
    return validate(plan)
