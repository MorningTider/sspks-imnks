"""Offline Emby upgrade probe. Only run inside the disposable, networkless runner."""
from contextlib import closing, contextmanager
import http.client
import json
import os
from pathlib import Path
import secrets
import shutil
import sqlite3
import subprocess
import tarfile
import time
import uuid

PACKAGE = "EmbyServerSSPKS"
ROOT = Path("/var/packages") / PACKAGE
POSITION = 90 * 10_000_000


class Failure(ValueError):
    """Only fixed check names may be reported to the build log."""


def require(condition, check):
    if not condition:
        raise Failure(check)


class Client:
    def __init__(self):
        self.token = None

    def request(self, path, body=None):
        headers = {"Content-Type": "application/json", "X-Emby-Authorization":
                   'MediaBrowser Client="SSPKS",Device="Upgrade",DeviceId="local-probe",Version="1.0"'}
        if self.token:
            headers["X-Emby-Token"] = self.token
        with closing(http.client.HTTPConnection("127.0.0.1", 8096, timeout=6)) as connection:
            connection.request("GET" if body is None else "POST", "/emby/" + path,
                               None if body is None else json.dumps(body), headers)
            response = connection.getresponse()
            require(200 <= response.status < 300, "emby-http")
            content = response.read(1 << 20)
            return json.loads(content) if content else None

    def login(self, password):
        data = self.request("Users/AuthenticateByName", {"Username": "UpgradeTest", "Pw": password})
        self.token = data["AccessToken"]
        require(self.token and data["User"]["Id"], "emby-login")
        return data["User"]["Id"]

    def scan(self, uid, sample):
        self.request("Library/VirtualFolders?name=Upgrade&collectionType=homevideos&refreshLibrary=true", {
            "LibraryOptions": {"PathInfos": [{"Path": str(sample.parent)}],
                               "EnableRealtimeMonitor": False, "EnableInternetProviders": False}})
        self.request("Library/Refresh", {})
        for _ in range(60):
            data = self.request(f"Users/{uid}/Items?Recursive=true&IncludeItemTypes=Video&Fields=Path")
            if data["Items"]:
                require(len(data["Items"]) == 1 and data["Items"][0]["Path"] == str(sample), "emby-media")
                return data["Items"][0]["Id"]
            time.sleep(1)
        raise Failure("emby-scan")

    def play(self, item, position):
        playback = {"ItemId": item, "MediaSourceId": item, "PlaySessionId": secrets.token_hex(16),
                    "PositionTicks": 0, "IsPaused": False, "IsMuted": False, "CanSeek": True,
                    "PlayMethod": "DirectPlay"}
        self.request("Sessions/Playing", playback)
        playback["PositionTicks"] = position
        self.request("Sessions/Playing/Progress", playback)
        self.request("Sessions/Playing/Stopped", playback)

    def check(self, uid, item, sample, position):
        for _ in range(10):
            record = self.request(f"Users/{uid}/Items/{item}")
            require(record["Id"] == item and record["Path"] == str(sample), "emby-item")
            data = record["UserData"]
            if data["IsFavorite"] is True and data["PlaybackPositionTicks"] == position:
                return
            time.sleep(0.5)
        raise Failure("emby-progress")


def command(args, env):
    result = subprocess.run(args, stdin=subprocess.DEVNULL, stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL,
                            env=env, timeout=130)
    require(result.returncode == 0, "emby-command")


def entry(payload, directory, name, *args):
    script = Path(str(payload) + "-scripts") / name
    require(script.is_file() and not script.is_symlink(), "emby-hook")
    log = directory / "dsm.log"
    command([str(script), *args], {
        "PATH": "/usr/bin:/bin", "LANG": "C.UTF-8", "HOME": str(directory),
        "SYNOPKG_PKGNAME": PACKAGE, "SYNOPKG_PKGDEST": str(payload), "SYNOPKG_PKGVAR": str(directory),
        "SYNOPKG_TEMP_LOGFILE": str(log),
        "SYNOPKG_PKG_STATUS": "UPGRADE" if name in ("preupgrade", "postupgrade") else "START"})
    require(not os.path.lexists(log) or (log.is_file() and not log.stat().st_size), "emby-dsm-log")


def point_to(payload, directory):
    for name, source in (("target", payload), ("var", directory)):
        path = ROOT / name
        if path.is_symlink():
            path.unlink()
        path.symlink_to(source)


@contextmanager
def server(payload, directory):
    point_to(payload, directory)
    entry(payload, directory, "start-stop-status", "start")
    try:
        client = Client()
        for _ in range(90):
            try:
                info = client.request("System/Info/Public")
                if info.get("Id") and info.get("Version"):
                    break
            except (OSError, http.client.HTTPException, ValueError):
                pass
            time.sleep(1)
        else:
            raise Failure("emby-ready")
        entry(payload, directory, "start-stop-status", "status")
        yield client, info
    finally:
        entry(payload, directory, "start-stop-status", "stop")
    check_databases(directory)


def check_databases(directory):
    for name in ("users.db", "library.db"):
        database = directory / "data" / name
        require(database.is_file() and not database.is_symlink() and database.stat().st_size > 0,
                "emby-database")
        with closing(sqlite3.connect(database.as_uri() + "?mode=ro", uri=True)) as db:
            require(db.execute("PRAGMA quick_check").fetchall() == [("ok",)], "emby-integrity")


def restore(snapshot, destination):
    destination.mkdir(mode=0o700)
    with tarfile.open(snapshot, "r:") as archive:
        for item in archive:
            name = Path(item.name)
            require(name.parts and name.parts[0] in ("config", "data", "plugins") and ".." not in name.parts
                    and (item.isfile() or item.isdir()), "emby-archive")
            output = destination / name
            if item.isdir():
                output.mkdir(mode=0o700, parents=True, exist_ok=True)
            else:
                output.parent.mkdir(mode=0o700, parents=True, exist_ok=True)
                with archive.extractfile(item) as source, output.open("xb") as file:
                    shutil.copyfileobj(source, file)
    require((destination / "config/system.xml").is_file(), "emby-config")
    check_databases(destination)


def run(previous: Path, target: Path, state: Path):
    version = os.environ["SSPKS_TARGET_VERSION"]
    cleanup = os.environ["SSPKS_CLEANUP"]
    require(cleanup in ("0", "1"), "emby-policy")
    ROOT.mkdir(mode=0o700)
    live, restored = state / "live", state / "restore"
    live.mkdir(mode=0o700)
    sample = state / "media" / "Upgrade.mp4"
    sample.parent.mkdir(mode=0o700)
    password = secrets.token_hex(16)
    with server(previous, live) as (client, info):
        server_id = info["Id"]
        command([str(ROOT / "target/bin/emby-ffmpeg"), "-f", "lavfi", "-i", "color=c=blue:s=96x96:r=1",
                 "-t", "360", "-c:v", "mpeg4", "-q:v", "9", str(sample)],
                {"PATH": "/usr/bin:/bin", "HOME": str(live)})
        client.request("Startup/User")
        client.request("Startup/User", {"Name": "UpgradeTest", "Password": password})
        client.request("Startup/Complete", {})
        uid = client.login(password)
        item = client.scan(uid, sample)
        client.request(f"Users/{uid}/FavoriteItems/{item}", {})
        client.play(item, POSITION)
        client.check(uid, item, sample, POSITION)

    owner = str(uuid.uuid4())
    hold = live / ".sspks-acceptance"
    if cleanup == "1":
        hold.write_text(f"{PACKAGE}/{version}/{owner}")
    entry(target, live, "preupgrade")
    snapshots = list((live / ".sspks-snapshots").glob(PACKAGE + "-*.tar"))
    require(len(snapshots) == 1, "emby-snapshot")
    manifest = snapshots[0].with_suffix(".json")
    evidence = json.loads(manifest.read_bytes())
    require(evidence["file"] == snapshots[0].name and evidence["package"] == PACKAGE
            and evidence["version"] == version, "emby-snapshot-identity")
    restore(snapshots[0], restored)
    # First authenticate against the old service running on the isolated restore.
    for payload, directory, position in ((previous, restored, POSITION), (target, live, POSITION),
                                         (target, live, POSITION * 2)):
        upgrading = directory == live and position == POSITION
        if upgrading:
            point_to(target, live)
            entry(target, live, "postupgrade")
        with server(payload, directory) as (client, info):
            require(info["Id"] == server_id and client.login(password) == uid, "emby-identity")
            if directory == live:
                require(info["Version"] == version.split("-")[0], "emby-version")
            client.check(uid, item, sample, position)
            if upgrading:
                client.play(item, POSITION * 2)
                client.check(uid, item, sample, POSITION * 2)
            if position == POSITION * 2:
                require(snapshots[0].is_file() and manifest.is_file(), "emby-premature-cleanup")
                if cleanup == "1":
                    entry(target, live, "sspks-upgrade", PACKAGE, version, cleanup, "accept", owner)
                require(snapshots[0].is_file() == (cleanup == "0") and manifest.is_file() == (cleanup == "0")
                        and not os.path.lexists(live / ".sspks-upgrade-pending")
                        and not os.path.lexists(hold), "emby-cleanup")
