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
    require(re.fullmatch(r"\./" + re.escape(spec["prefix"]) + r"[0-9a-zA-Z]{8}", name), "pointer")
    path = live / name
    for item in [path, *(path / part for part in spec["directories"])]:
        require(item.is_dir() and item.resolve() == item, "backup")
    return path


# The pinned image has no curl. Only answer the declared local JSON readiness request.
CURL = '''#!/usr/local/bin/python3 -IB
import http.client, sys
url = "http://127.0.0.1:%d%s"
if sys.argv[1:] != ["-q", "--noproxy", "*", "-fs", "--max-time", "2", "-H",
                    "Content-Type: application/json", "-d", "{}", url]:
    sys.exit(2)
conn = http.client.HTTPConnection("127.0.0.1", %d, timeout=2)
conn.request("POST", %r, b"{}", {"Content-Type": "application/json"})
reply = conn.getresponse()
if reply.status != 200:
    sys.exit(1)
sys.stdout.buffer.write(reply.read(8192))
'''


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
        argv = [str(script), *args]
        if self.spec.get("shell"):
            argv.insert(0, "/bin/sh")
        command(argv, env, root / self.spec["stage"]["directory"] if "stage" in self.spec else data,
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
            extra["SYNOPKG_PKGPORT"] = str(self.values["port"] + int(phase == "restart"))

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
        if path := self.spec.get("curl"):
            require(re.fullmatch(r"/[a-zA-Z0-9_/.-]+", path), "curl-path")
            tool = data / "tools/curl"
            tool.parent.mkdir(mode=0o700)
            tool.write_text(CURL % (self.values["port"], path, self.values["port"], path))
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
            text = (self.payloads[1] / spec["directory"] / spec["versionFile"]).read_text()
            matches = re.findall(r"(?m)^" + re.escape(spec["versionKey"]) + r"""\s*=\s*["']v?([0-9.]+)["']""", text)
            require(matches == [self.values["version"]], "package-version")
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
                output.parent.mkdir(mode=0o700)
                command([str(self.payloads[0] / media["ffmpeg"]), "-f", "lavfi", "-i", "color=c=blue:s=96x96:r=1",
                         "-t", "360", "-c:v", "mpeg4", "-q:v", "9", str(output)],
                        {"PATH": "/usr/bin:/bin", "HOME": str(self.live)}, self.live, "video")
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
        self.point_to(self.payloads[1], self.live)
        self.hook(self.sources[1], self.payloads[1], self.live, "postupgrade", upgrading=True)
        if marker:
            require((self.payloads[1] / marker["payload"]).read_bytes() == self.marker, "marker-restore")
        self.phase("verify")
        self.phase("restart")
        if not self.spec.get("restoreFirst"):
            self.phase("restore")
