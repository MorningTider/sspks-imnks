"""Offline MoviePilot login, persistent settings, plugins, migration and restore exercise."""
from contextlib import contextmanager
import http.client
import json
import os
from pathlib import Path
import re
import secrets
import shutil
import subprocess
import sys
import time
from urllib.parse import urlencode
import uuid


PACKAGE = "MoviePilot"
# Run in the packaged application's own interpreter environment, only while stopped.
DATABASE = """
import os
from app.startup.initializers.database import verify_database_revision
from app.db.engine import get_engine
from app.db.models.systemconfig import SystemConfig
from app.db.models.plugindata import PluginData
from sqlalchemy.orm import Session
verify_database_revision()
engine = get_engine()
assert engine.url.get_backend_name() == "sqlite"
assert os.path.isfile(engine.url.database)
assert os.path.commonpath((os.path.realpath(engine.url.database), os.environ["CONFIG_DIR"])) == os.environ["CONFIG_DIR"]
mode = os.environ["EXERCISE_MODE"]
with Session(engine) as db:
    if mode in ("seed", "update"):
        key = "sspks-" + mode
        db.add(SystemConfig(key=key, value={"setting": mode}))
        db.add(PluginData(plugin_id=key, key="example", value=[mode, 42]))
        db.commit()
    for phase in (["seed", "update"] if mode in ("update", "restart") else ["seed"]):
        key = "sspks-" + phase
        assert SystemConfig.get_by_key(db, key).value == {"setting": phase}
        assert PluginData.get_plugin_data(db, key)[0].value == [phase, 42]
with engine.connect() as conn:
    assert conn.exec_driver_sql("PRAGMA quick_check").scalars().all() == ["ok"]
"""


def require(condition, reason):
    if not condition:
        raise ValueError("movie-" + reason)


def stage(source, root):
    release = root / "release"
    release.mkdir(parents=True)
    for item in (source / "release").iterdir():
        dest = release / item.name
        if item.name == "app":
            shutil.copytree(item, dest, symlinks=True)
        elif item.name == "run":
            shutil.copyfile(item, dest)
            dest.chmod(0o700)
        else:
            dest.symlink_to(item)


def environment(root, data):
    return {"HOME": str(data), "LANG": "C.UTF-8", "PATH": "/usr/local/bin:/usr/bin:/bin",
            "CONFIG_DIR": str(data / "config"), "PYTHONDONTWRITEBYTECODE": "1",
            "PYTHONPATH": str(root / "release/python-libs"), "FRONTEND_PATH": str(root / "release/public"),
            "MOVIEPILOT_AUTO_UPDATE": "false", "AUTO_UPDATE_RESOURCE": "false",
            "SYNOPKG_PKGNAME": PACKAGE, "SYNOPKG_PKGDEST": str(root), "SYNOPKG_PKGVAR": str(data),
            "SYNOPKG_TEMP_LOGFILE": str(data / "dsm.log"), "SYNOPKG_PKG_STATUS": "UPGRADE"}


def command(root, data, args, phase, **extra):
    result = subprocess.run(args, cwd=root / "release", env=dict(environment(root, data), **extra),
                            stdin=subprocess.DEVNULL, stdout=subprocess.DEVNULL,
                            stderr=subprocess.DEVNULL, timeout=100)
    require(result.returncode == 0, phase)
    log = data / "dsm.log"
    require(not log.exists() or log.stat().st_size == 0, "dsm-log")


def database(root, data, phase):
    command(root, data, [sys.executable, "-B", "-c", DATABASE], "database-" + phase, EXERCISE_MODE=phase)


def hook(root, data, name, *args, source=Path("/target")):
    entry = Path(str(source) + "-scripts") / name
    require(entry.is_file() and not entry.is_symlink(), "hook")
    command(root, data, [str(entry), *args], name if not args else args[0].lower())


def api(route, body=None, *, form=False, backend=False):
    client = http.client.HTTPConnection("127.0.0.1", 13001 if backend else 13000, timeout=5)
    try:
        payload = None if body is None else (urlencode(body) if form else json.dumps(body))
        client.request("GET" if body is None else "POST", route, payload,
                       {"Content-Type": "application/x-www-form-urlencoded" if form else "application/json"})
        response = client.getresponse()
        raw = response.read(1 << 20)
        require(response.status == 200 and len(raw) < (1 << 20), "http-" + str(response.status))
        return json.loads(raw)
    finally:
        client.close()


def authenticate(credentials, initialize):
    route = "/api/v1/login/initialization"
    info = api(route)["data"]
    if initialize:
        require(info["initialized"] is False, "dirty-account")
        credentials["username"] = info.get("configured_username") or "UpgradeTest"
        require(api(route, dict(credentials, confirm_password=credentials["password"],
                                api_key=secrets.token_hex(20)))["success"] is True, "initialize")
    require(api(route)["data"]["initialized"] is True, "account")
    require(bool(api("/api/v1/login/access-token", credentials, form=True).get("access_token")), "login")


@contextmanager
def service(source, root, data, credentials, initialize=False):
    def control(action):
        hook(root, data, "start-stop-status", action, source=source)
    control("start")
    try:
        deadline = time.monotonic() + 90
        while True:
            try:
                if api("/health/ready", backend=True) and api("/api/v1/login/initialization"):
                    break
            except (http.client.HTTPException, OSError, ValueError):
                pass
            require(time.monotonic() < deadline, "ready")
            time.sleep(1)
        control("status")
        authenticate(credentials, initialize)
        yield
    finally:
        control("stop")


def snapshot(data):
    pointer = data / ".moviepilot-upgrade"
    require(not pointer.is_symlink() and pointer.is_file(), "pointer")
    name = pointer.read_text().strip()
    require(re.fullmatch(r"\./before-upgrade\.[a-zA-Z0-9]{8}", name), "pointer")
    folder = data / name
    for part in (folder, folder / "config", folder / "plugins"):
        require(not part.is_symlink() and part.is_dir(), "backup")
    return folder


def run(previous: Path, target: Path, state: Path):
    for path, exe in (("python314/target/bin/python3.14", sys.executable),
                      ("Node.js_v22/target/usr/local/bin/node", "/node")):
        dest = Path("/var/packages") / path
        dest.parent.mkdir(parents=True)
        dest.symlink_to(exe)
    live, restored = state / "live", state / "restore"
    live.mkdir()
    old, new = state / "old", state / "new"
    stage(previous, old)
    stage(target, new)
    version = os.environ["SSPKS_TARGET_VERSION"]
    versions = (new / "release/version.py").read_text()
    require(re.findall(r"""(?m)^APP_VERSION\s*=\s*["']v?([0-9.]+)["']""", versions)
            == [version.split("-")[0]], "package-version")
    command(old, live, ["/node", "--version"], "node")
    credentials = {"password": secrets.token_hex(12) + "!8A"}
    with service(previous, old, live, credentials, initialize=True):
        pass
    database(old, live, "seed")
    plugin = Path("sspksfixture") / "sample.dat"
    sample = old / "release/app/plugins" / plugin
    sample.parent.mkdir()
    value = secrets.token_bytes(32)
    sample.write_bytes(value)
    clean = os.environ["SSPKS_CLEANUP"]
    owner = str(uuid.uuid4())
    hold = live / ".sspks-acceptance"
    if clean == "1":
        hold.write_text(f"{PACKAGE}/{version}/{owner}")
    hook(old, live, "preupgrade")
    backup = snapshot(live)
    require((backup / "plugins" / plugin).read_bytes() == value, "plugin-backup")
    shutil.copytree(backup / "config", restored / "config", symlinks=True)
    database(old, restored, "restore")
    with service(previous, old, restored, credentials):
        pass
    hook(new, live, "postupgrade")
    require((new / "release/app/plugins" / plugin).read_bytes() == value, "plugin-restore")
    with service(target, new, live, credentials):
        require(backup.is_dir(), "early-cleanup")
    database(new, live, "update")
    with service(target, new, live, credentials):
        if clean == "1":
            hook(new, live, "sspks-upgrade", PACKAGE, version, clean, "accept", owner)
        require(os.path.lexists(backup) == (clean == "0") and not os.path.lexists(hold)
                and not os.path.lexists(live / ".sspks-upgrade-pending"), "cleanup")
    database(new, live, "restart")
