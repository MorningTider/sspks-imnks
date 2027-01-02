"""Reusable lifecycle, scratch storage and API steps for isolated package profiles."""
from contextlib import closing, contextmanager
import json
import os
from pathlib import Path
import re
import secrets
import shutil
import sqlite3
import subprocess
import sys
import tarfile
import uuid

if __package__:
    from .sspks_probe_http import Client, fixture, render, require
else:  # Mounted as a standalone module in the disposable sandbox.
    from sspks_probe_http import Client, fixture, render, require


def check_databases(root, databases):
    for name in databases:
        database = root / name
        require(database.is_file() and database.resolve() == database and database.stat().st_size > 0, "database")
        with closing(sqlite3.connect(database.as_uri() + "?mode=ro", uri=True)) as db:
            require(db.execute("PRAGMA quick_check").fetchall() == [("ok",)], "integrity")


def snapshot(live, package, version):
    archives = list((live / ".sspks-snapshots").glob(package + "-*.tar"))
    require(len(archives) == 1, "backup-count")
    archive = archives[0]
    manifest = archive.with_suffix(".json")
    require(archive.resolve() == archive and manifest.resolve() == manifest, "backup-link")
    evidence = json.loads(manifest.read_bytes())
    require(evidence["file"] == archive.name and evidence["package"] == package
            and evidence["version"] == version, "backup-version")
    return archive


def extract(archive, destination, spec, variables):
    require(archive.resolve() == archive and archive.is_file(), "backup-archive")
    roots = set(spec["roots"])
    with tarfile.open(archive, "r:") as backup:
        names = set()
        for entry in backup:
            path = Path(entry.name)
            require(path.parts and ".." not in path.parts and not path.is_absolute() and path not in names
                    and (entry.isfile() or entry.isdir()), "unsafe-backup")
            names.add(path)
        observed = {path.parts[0] for path in names}
        require(observed <= roots and (not spec.get("exact") or observed == roots), "backup-contents")
        destination.mkdir(mode=0o700)
        for entry in backup:
            output = destination / entry.name
            if entry.isdir():
                output.mkdir(mode=0o700, parents=True, exist_ok=True)
            else:
                output.parent.mkdir(mode=0o700, parents=True, exist_ok=True)
                with backup.extractfile(entry) as content, output.open("xb") as stream:
                    shutil.copyfileobj(content, stream)
    for name in spec.get("files", []):
        require((destination / name).is_file(), "restore-file")
    for name in spec.get("directories", []):
        require((destination / name).is_dir(), "restore-directory")
    for name, expected in spec.get("text", {}).items():
        require((destination / name).read_text().strip() == render(expected, variables), "restore-text")


def backup_directory(live, spec):
    pointer = live / spec["pointer"]
    require(not pointer.is_symlink() and pointer.is_file(), "pointer")
    name = pointer.read_text().strip()
    length = spec["suffixLength"]
    require(type(length) is int and 1 <= length <= 64
            and re.fullmatch(r"[a-zA-Z0-9_.-]+", spec["prefix"])
            and re.fullmatch(r"\./" + re.escape(spec["prefix"]) + rf"[0-9a-zA-Z]{{{length}}}", name), "pointer")
    path = live / name
    for item in [path, *(path / part for part in spec["directories"])]:
        require(item.is_dir() and item.resolve() == item, "backup")
    return path


# The runner can lack curl. This helper only handles the exact declared local readiness
# request, never interpreting flags or accepting a caller-provided destination.
CURL = '''#!/usr/local/bin/python3 -IB
import http.client, sys
if sys.argv[1:] != %r:
    sys.exit(2)
conn = http.client.HTTPConnection("127.0.0.1", %d, timeout=%d)
conn.request(%r, %r, %r, %r)
reply = conn.getresponse()
if reply.status != %d:
    sys.exit(1)
sys.stdout.buffer.write(reply.read(8192))
'''


def readiness(request, port):
    path = request["path"]
    require(re.fullmatch(r"/(?!/)[a-zA-Z0-9_/.-]*", path), "curl-path")
    method, timeout, status = request["method"], request["timeout"], request["status"]
    require(method in ("GET", "POST") and type(timeout) is int and 1 <= timeout <= 60
            and type(status) is int and 200 <= status <= 299 and type(port) is int and 0 < port < 65536,
            "curl-request")
    values = {"timeout": str(timeout), "url": f"http://127.0.0.1:{port}{path}"}
    body, headers = None, {}
    if method == "POST":
        values["body"] = request["body"]
        body = request["body"].encode()
        require(len(body) <= 8192 and isinstance(json.loads(body), (dict, list)), "curl-body")
        headers["Content-Type"] = "application/json"
    else:
        require("body" not in request, "curl-body")
    args = render(request["args"], values)
    require(isinstance(args, list) and 1 <= len(args) <= 32 and args.count(values["url"]) == 1
            and all(isinstance(arg, str) and "\0" not in arg for arg in args)
            and (body is None or request["body"] in args), "curl-arguments")
    return CURL % (args, port, timeout, method, path, body, headers, status)


def video_command(media, root, output):
    for key in ("sample", "ffmpeg"):
        name = media[key]
        require(isinstance(name, str) and name and not name.startswith("/") and ".." not in Path(name).parts,
                "video-path")
    for key, maximum in (("width", 1920), ("height", 1080), ("frameRate", 60), ("duration", 600), ("quality", 31)):
        require(type(media[key]) is int and 1 <= media[key] <= maximum, "video-" + key.lower())
    require(re.fullmatch(r"[a-zA-Z0-9]{1,24}", media["color"])
            and re.fullmatch(r"[a-zA-Z0-9_]{1,32}", media["codec"]), "video-settings")
    pattern = "color=c={color}:s={width}x{height}:r={frameRate}".format(**media)
    return [str(root / media["ffmpeg"]), "-f", "lavfi", "-i", pattern, "-t", str(media["duration"]),
            "-c:v", media["codec"], "-q:v", str(media["quality"]), str(output)]


def validate(spec):
    port = spec["http"]["port"]
    require(type(port) is int and 0 < port < 65536, "port")
    if "phasePorts" in spec:
        require(spec.get("passPort") is True and isinstance(spec["phasePorts"], dict)
                and all(key in ("seed", "verify", "restart", "restore") and type(value) is int and 0 < value < 65536
                        for key, value in spec["phasePorts"].items()), "phase-ports")
    if "curl" in spec:
        readiness(spec["curl"], port)
    if "video" in spec:
        video_command(spec["video"], Path("/previous"), Path("/tmp/sample"))
    if "stage" in spec:
        require(spec["stage"].get("versionFormat", "assignment") in ("assignment", "json", "text"), "version-format")


def check_version(directory, spec, version):
    text = (directory / spec["versionFile"]).read_text()
    kind = spec.get("versionFormat", "assignment")
    if kind == "json":
        actual = json.loads(text).get(spec["versionKey"])
    elif kind == "text":
        actual = text.strip()
    else:
        require(kind == "assignment", "version-format")
        matches = re.findall(r"(?m)^" + re.escape(spec["versionKey"]) + r"""\s*=\s*["']v?([0-9.]+)["']""", text)
        actual = matches[0] if len(matches) == 1 else None
    require(isinstance(actual, str) and actual.removeprefix("v") == version, "package-version")


# Run ORM checks inside the packaged interpreter environment while stopped. The
# trusted profile describes imports, models, records and exact getters, never code.
STORES = """
import importlib, json, os
from sqlalchemy.orm import Session
def load(name):
    module, attribute = name.split(":")
    return getattr(importlib.import_module(module), attribute)
options = json.loads(os.environ["SSPKS_STORES"])
models = [load(r["model"]) for r in options["records"]]
load(options["verify"])()
engine = load(options["engine"])()
assert engine.url.get_backend_name() == "sqlite"
assert os.path.isfile(engine.url.database)
root = os.environ[options["directory"]]
assert os.path.commonpath((os.path.realpath(engine.url.database), root)) == root
with Session(engine) as db:
    for model, spec in zip(models, options["records"]):
        if "insert" in spec:
            db.add(model(**spec["insert"]))
    db.commit()
    for model, spec in zip(models, options["records"]):
        for read in spec["reads"]:
            row = getattr(model, spec["method"])(db, *read["args"])
            if spec.get("first"):
                row = row[0]
            assert getattr(row, spec["field"]) == read["value"]
with engine.connect() as conn:
    assert conn.exec_driver_sql("PRAGMA quick_check").scalars().all() == ["ok"]
"""


def command(argv, env, cwd, label):
    result = subprocess.run(argv, env=env, cwd=cwd, stdin=subprocess.DEVNULL, stdout=subprocess.DEVNULL,
                            stderr=subprocess.DEVNULL, timeout=150)
    require(result.returncode == 0, label)


class Exercise:
    """Run the same old, upgraded, restarted and restored phases for every service."""

    def __init__(self, package, spec, previous, target, state):
        self.package = package
        self.spec = spec
        self.state = state
        self.live = state / spec.get("live", "live")
        self.restored = state / "restored"
        self.owner = str(uuid.uuid4())
        self.version = os.environ["SSPKS_TARGET_VERSION"]
        self.cleanup = os.environ["SSPKS_CLEANUP"]
        self.sources = (previous, target)
        self.payloads = self.sources
        self.links = Path("/var/packages") / package
        self.hold = self.live / ".sspks-acceptance"
        self.values = {"version": self.version.split("-")[0], "state": str(state), "live": str(self.live),
                       "password": secrets.token_hex(16) + "!8A", "code": secrets.token_hex(16),
                       "port": spec["http"]["port"], **spec.get("variables", {})}

    def env(self, root, data, upgrading=False):
        return {"PATH": str(data / "tools") + ":/usr/local/bin:/usr/bin:/bin", "LANG": "C.UTF-8",
                "HOME": str(data), "SYNOPKG_PKGNAME": self.package, "SYNOPKG_PKGDEST": str(root),
                "SYNOPKG_PKGVAR": str(data), "SYNOPKG_TEMP_LOGFILE": str(data / "dsm.log"),
                "SYNOPKG_PKG_STATUS": "UPGRADE" if upgrading else "START",
                **render(self.spec.get("environment", {}), {"data": str(data), "root": str(root)})}

    def hook(self, source, root, data, action, *args, upgrading=False, **extras):
        script = Path(str(source) + "-scripts") / action
        require(script.is_file() and not script.is_symlink(), "hook")
        env = dict(self.env(root, data, upgrading), **extras)
        if upgrading:
            env["SYNOPKG_PKGVER"] = self.version
            if old := os.environ.get("SSPKS_PREVIOUS_VERSION"):
                env["SYNOPKG_OLD_PKGVER"] = old
        argv = [str(script), *args]
        if self.spec.get("shell"):
            argv.insert(0, "/bin/sh")
        cwd = root / self.spec["stage"]["directory"] if "stage" in self.spec and action != "preinst" else data
        command(argv, env, cwd,
                args[0] if action == "start-stop-status" else action)
        log = data / "dsm.log"
        require(not os.path.lexists(log) or log.is_file() and not log.stat().st_size, "dsm-log")

    def point_to(self, payload, data):
        if self.spec.get("links"):
            for name, source in (("target", payload), ("var", data)):
                path = self.links / name
                if path.is_symlink():
                    path.unlink()
                path.symlink_to(source)

    @contextmanager
    def service(self, phase):
        upgraded = phase in {"verify", "restart"}
        root, source = self.payloads[upgraded], self.sources[upgraded]
        data = self.restored if phase == "restore" else self.live
        self.point_to(root, data)
        extra = {}
        if self.spec.get("passPort"):
            # The offered DSM port can differ from the saved listener we verify over HTTP.
            extra["SYNOPKG_PKGPORT"] = str(self.spec.get("phasePorts", {}).get(phase, self.spec["http"]["port"]))

        def control(action):
            self.hook(source, root, data, "start-stop-status", action, upgrading=phase == "verify", **extra)

        control("start")
        try:
            client = Client(self.spec["http"], self.values)
            if "ready" in client.options["groups"]:
                client.group("ready")
            control("status")
            yield client
        finally:
            control("stop")
        check_databases(data, self.spec.get("databases", []))

    def stores(self, phase):
        if not (spec := self.spec.get("stores")):
            return
        root = self.payloads[phase in ("verify", "restart")]
        data = self.restored if phase == "restore" else self.live
        records = []
        for row in spec["records"]:
            reads = [render(row["read"], {"phase": value})
                     for value in (["seed", "update"] if phase in ("verify", "restart") else ["seed"])]
            entry = {**row, "reads": reads}
            if phase in ("seed", "verify"):
                entry["insert"] = render(row["insert"], {"phase": "seed" if phase == "seed" else "update"})
            else:
                del entry["insert"]
            records.append(entry)
        env = dict(self.env(root, data), SSPKS_STORES=json.dumps({**spec, "records": records}))
        command([sys.executable, "-B", "-c", STORES], env, root / self.spec["stage"]["directory"], "stores-" + phase)

    def setup(self, data):
        if "curl" in self.spec:
            script = readiness(self.spec["curl"], self.spec["http"]["port"])
            tool = data / "tools/curl"
            tool.parent.mkdir(mode=0o700)
            tool.write_text(script)
            tool.chmod(0o700)

    def stage(self, source, root, spec):
        output = root / spec["directory"]
        output.mkdir(parents=True)
        for item in (source / spec["directory"]).iterdir():
            dest = output / item.name
            if item.name in spec["writable"]:
                shutil.copytree(item, dest, symlinks=True)
            elif item.name in spec["executable"]:
                shutil.copyfile(item, dest)
                dest.chmod(0o700)
            else:
                dest.symlink_to(item)

    def initialize(self):
        if self.live != self.state:
            self.live.mkdir(mode=0o700)
        if self.spec.get("links"):
            self.links.mkdir(mode=0o700)
        self.setup(self.live)
        for path, kind in self.spec.get("aliases", {}).items():
            link = Path("/var/packages") / path
            link.parent.mkdir(parents=True)
            link.symlink_to({"python": sys.executable, "node": "/node"}[kind])
            if kind == "node":
                command(["/node", "--version"], self.env(self.sources[0], self.live), self.live, "node")
        if spec := self.spec.get("stage"):
            self.payloads = (self.state / "old", self.state / "new")
            for source, root in zip(self.sources, self.payloads):
                self.stage(source, root, spec)
            check_version(self.payloads[1] / spec["directory"], spec, self.values["version"])
        for name in self.spec.get("directories", []):
            (self.live / name).mkdir(parents=True)
        for name, content in self.spec.get("files", {}).items():
            (self.live / name).write_text(render(content, self.values))
        if "wizard" in self.spec:
            old = self.sources[0]
            self.hook(old, old, self.live, "postinst", **render(self.spec["wizard"], self.values))
        for key, job in self.spec.get("torrents", {}).items():
            data, metainfo, ident = fixture(job["name"])
            self.values[key + "Id"] = ident
            self.values[key + "File"] = metainfo
            if job.get("complete"):
                (self.live / job["path"]).write_bytes(data)

    def capture(self):
        spec = self.spec["backup"]
        if spec.get("pointer"):
            self.archive = backup_directory(self.live, spec)
            for entry in spec["copy"]:
                shutil.copytree(self.archive / entry, self.restored / entry, symlinks=True)
            if marker := self.spec.get("marker"):
                require((self.archive / marker["backup"]).read_bytes() == self.marker, "marker-backup")
        else:
            self.archive = (self.live / spec["archive"] if "archive" in spec
                            else snapshot(self.live, self.package, self.version))
            extract(self.archive, self.restored, spec, self.values)
        self.setup(self.restored)
        check_databases(self.restored, self.spec.get("databases", []))

    def retention(self):
        expected = self.cleanup == "0"
        if self.spec.get("deferCleanup"):
            require(self.archive.exists(), "early-cleanup")
            if not expected:
                self.hook(self.sources[1], self.payloads[1], self.live, "sspks-upgrade",
                          self.package, self.version, self.cleanup, "accept", self.owner)
        paths = [self.archive]
        if not {"pointer", "archive"}.intersection(self.spec["backup"]):
            paths.append(self.archive.with_suffix(".json"))
        require(all(os.path.lexists(path) is expected for path in paths)
                and not os.path.lexists(self.live / ".sspks-upgrade-pending")
                and not os.path.lexists(self.hold), "retention")

    def phase(self, phase):
        if phase == "restore":
            self.stores(phase)
        with self.service(phase) as client:
            if phase == "seed" and (media := self.spec.get("video")):
                output = self.state / media["sample"]
                argv = video_command(media, self.payloads[0], output)
                output.parent.mkdir(mode=0o700, parents=True, exist_ok=True)
                command(argv, {"PATH": "/usr/bin:/bin", "HOME": str(self.live)}, self.live, "video")
            for job in self.spec.get("torrents", {}).values():
                if job.get("complete"):
                    require((self.live / job["path"]).read_bytes() == fixture(job["name"])[0], "data")
            client.group(phase)
            if phase == "verify" and self.spec.get("deferCleanup"):
                require(self.archive.exists(), "early-cleanup")
            if phase == ("restart" if self.spec.get("deferCleanup") else "verify"):
                self.retention()
        if phase != "restore":
            self.stores(phase)

    def run(self):
        self.initialize()
        self.phase("seed")
        if marker := self.spec.get("marker"):
            self.marker = secrets.token_bytes(32)
            path = self.payloads[0] / marker["payload"]
            path.parent.mkdir()
            path.write_bytes(self.marker)
        if self.spec.get("deferCleanup") and self.cleanup == "1":
            self.hold.write_text(f"{self.package}/{self.version}/{self.owner}")
        root = self.payloads[0 if self.spec.get("previousDestination") else 1]
        self.hook(self.sources[1], root, self.live, "preupgrade", upgrading=True)
        self.capture()
        if self.spec.get("restoreFirst"):
            self.phase("restore")
        candidate = Path(str(self.sources[1]) + "-scripts")
        if os.path.lexists(candidate / "preinst"):
            pending = self.state / "pending-install"
            require(not os.path.lexists(pending), "preinst")
            self.point_to(pending, self.live)
            self.hook(self.sources[1], pending, self.live, "preinst", upgrading=True)
        self.point_to(self.payloads[1], self.live)
        if os.path.lexists(candidate / "postinst"):
            self.hook(self.sources[1], self.payloads[1], self.live, "postinst", upgrading=True)
        self.hook(self.sources[1], self.payloads[1], self.live, "postupgrade", upgrading=True)
        if marker:
            require((self.payloads[1] / marker["payload"]).read_bytes() == self.marker, "marker-restore")
        self.phase("verify")
        self.phase("restart")
        if not self.spec.get("restoreFirst"):
            self.phase("restore")
