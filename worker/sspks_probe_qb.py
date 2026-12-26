"""Exercise the packaged WebUI against private, trackerless, stopped fixture jobs."""
import hashlib
import http.client
import json
import os
from contextlib import contextmanager
from pathlib import Path
import secrets
import shutil
import subprocess
import tarfile
import time
from urllib.parse import urlencode


PORT = 18085
PROFILE = "qBittorrent_conf"
SETTINGS = {"queueing_enabled": True, "max_active_downloads": 7,
            "dht": False, "pex": False, "lsd": False, "upnp": False}


def require(condition, reason):
    if not condition:
        raise ValueError("qb-" + reason)


def entry(root, state, name, *arguments, upgrading=False, port=PORT):
    scripts = Path(str(root) + "-scripts")
    script = scripts / name
    log = state / "dsm.log"
    require(script.is_file() and not script.is_symlink(), "entry")
    env = {"PATH": "/usr/bin:/bin", "LANG": "C.UTF-8", "HOME": str(state),
           "SYNOPKG_PKGNAME": "qBittorrent", "SYNOPKG_PKGVAR": str(state), "SYNOPKG_PKGDEST": str(root),
           "SYNOPKG_TEMP_LOGFILE": str(log), "SYNOPKG_PKGPORT": str(port),
           "SYNOPKG_PKG_STATUS": "UPGRADE" if upgrading else "START"}
    result = subprocess.run(["/bin/sh", str(script), *arguments], env=env, cwd=state, stdin=subprocess.DEVNULL,
                            stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL, timeout=100)
    require(result.returncode == 0, arguments[0] if arguments else name)
    require(not log.exists() or (log.is_file() and not log.stat().st_size), "dsm-log")


def request(route, data=None, content_type="application/x-www-form-urlencoded"):
    client = http.client.HTTPConnection("127.0.0.1", PORT, timeout=3)
    try:
        client.request("GET" if data is None else "POST", "/api/v2/" + route, data,
                       {"Content-Type": content_type, "Referer": f"http://127.0.0.1:{PORT}/"})
        response = client.getresponse()
        result = response.read(1024 * 1024)
        require(response.status == 200 and len(result) < 1024 * 1024, "api")
        return result
    finally:
        client.close()


def wait_for(check, stage):
    end = time.monotonic() + 25
    while True:
        try:
            value = check()
            if value:
                return value
        except (OSError, http.client.HTTPException):
            pass
        if time.monotonic() >= end:
            raise ValueError("qb-" + stage)
        time.sleep(0.25)


@contextmanager
def service(root, state, upgrading=False, port=PORT):
    entry(root, state, "start-stop-status", "start", upgrading=upgrading, port=port)
    try:
        wait_for(lambda: request("app/version").startswith(b"v"), "readiness")
        entry(root, state, "start-stop-status", "status", upgrading=upgrading, port=port)
        yield
    finally:
        entry(root, state, "start-stop-status", "stop", upgrading=upgrading, port=port)


def fixture(name):
    # The v1 wire format uses SHA-1 for the single piece and the task identifier.
    data = ("SSPKS local sample " + name + "\n").encode()
    info = (f"d6:lengthi{len(data)}e4:name{len(name)}:{name}12:piece lengthi16384e6:pieces20:".encode()
            + hashlib.sha1(data).digest() + b"7:privatei1ee")
    return data, b"d4:info" + info + b"e", hashlib.sha1(info).hexdigest()


def add_job(folder, name, complete=False):
    data, metainfo, task_id = fixture(name)
    if complete:
        (folder / name).write_bytes(data)
    boundary = secrets.token_hex(16)
    form = {"savepath": str(folder), "stopped": "true", "paused": "true", "autoTMM": "false"}
    body = b"".join(f'--{boundary}\r\nContent-Disposition: form-data; name="{key}"\r\n\r\n{value}\r\n'.encode()
                    for key, value in form.items())
    body += (f'--{boundary}\r\nContent-Disposition: form-data; name="torrents"; filename="sample.torrent"\r\n'
             'Content-Type: application/x-bittorrent\r\n\r\n').encode() + metainfo + f"\r\n--{boundary}--\r\n".encode()
    result = request("torrents/add", body, "multipart/form-data; boundary=" + boundary)
    require(not result.startswith(b"Fail"), "add")
    if complete:
        # Stopped jobs do not always scan existing files until explicitly requested.
        wait_for(lambda: any(row["hash"] == task_id and row["state"] in
                             ("stoppedUP", "pausedUP", "stoppedDL", "pausedDL")
                             for row in json.loads(request("torrents/info"))), "added")
        request("torrents/recheck", urlencode({"hashes": task_id}))
    return task_id, (name, int(complete))


def snapshot(rows, folder, jobs):
    if len(rows) != len(jobs):
        return None
    observed = {}
    for row in rows:
        task_id = row["hash"]
        if task_id not in jobs:
            return None
        name, progress = jobs[task_id]
        if (row["name"] != name or Path(row["save_path"]) != folder or row["progress"] != progress
                or row["state"] not in ("stoppedUP", "stoppedDL", "pausedUP", "pausedDL")):
            return None
        observed[task_id] = row["priority"]
    return observed if observed.keys() == jobs.keys() else None


def verify(folder, jobs, expected=None):
    settings = json.loads(request("app/preferences"))
    require(settings["web_ui_port"] == PORT and all(settings[key] == value for key, value in SETTINGS.items()),
            "preferences")
    for name, progress in jobs.values():
        if progress:
            require((folder / name).read_bytes() == fixture(name)[0], "data")
    result = wait_for(lambda: snapshot(json.loads(request("torrents/info")), folder, jobs), "resume")
    require(expected is None or result == expected, "queue")
    return result


def restore_fixture(state):
    directory = state / ".sspks-snapshots"
    archives = list(directory.glob("qBittorrent-*.tar"))
    require(len(archives) == 1, "backup-count")
    snapshot = archives[0]
    manifest = json.loads(snapshot.with_suffix(".json").read_bytes())
    require(manifest["file"] == snapshot.name and manifest["package"] == "qBittorrent"
            and manifest["version"] == os.environ["SSPKS_TARGET_VERSION"], "backup-version")
    restore = state / "restored"
    restore.mkdir(mode=0o700)
    with tarfile.open(snapshot, mode="r:") as archive:
        for member in archive:
            path = Path(member.name)
            require((member.isdir() or member.isfile()) and path.parts and path.parts[0] == PROFILE
                    and ".." not in path.parts, "backup-entry")
            destination = restore / path
            if member.isdir():
                destination.mkdir(mode=0o700, parents=True, exist_ok=True)
            else:
                destination.parent.mkdir(mode=0o700, parents=True, exist_ok=True)
                with archive.extractfile(member) as source, destination.open("xb") as output:
                    shutil.copyfileobj(source, output)
    profile = restore / PROFILE
    require((profile / "config/qBittorrent.conf").is_file() and (profile / "data").is_dir(), "backup-data")
    return snapshot, profile


def run(previous: Path, target: Path, state: Path):
    """Use only scratch state supplied by the networkless test runner."""
    profile = state / PROFILE
    folder = state / "samples"
    folder.mkdir(mode=0o700)
    (profile / "data").mkdir(parents=True)
    (profile / "config").mkdir()
    # The local-only API is scoped to a fresh fixture in the runner's private network namespace.
    (profile / "config/qBittorrent.conf").write_text(
        "[LegalNotice]\nAccepted=true\n\n[Preferences]\nWebUI\\Address=127.0.0.1\n"
        f"WebUI\\LocalHostAuth=false\nWebUI\\Port={PORT}\n")
    with service(previous, state):
        request("app/setPreferences", urlencode({"json": json.dumps(SETTINGS)}))
        jobs = dict((add_job(folder, "incomplete.txt"), add_job(folder, "complete.txt", True)))
        old_queue = verify(folder, jobs)
    entry(target, state, "preupgrade", upgrading=True)
    snapshot_file, backup = restore_fixture(state)
    entry(target, state, "postupgrade", upgrading=True)
    with service(target, state, True):
        verify(folder, jobs, old_queue)
        clean = os.environ["SSPKS_CLEANUP"] == "1"
        require(snapshot_file.exists() != clean and snapshot_file.with_suffix(".json").exists() != clean
                and not os.path.lexists(state / ".sspks-upgrade-pending"), "retention")
        updated = dict(jobs)
        new_id, new_job = add_job(folder, "after.txt")
        updated[new_id] = new_job
        new_queue = verify(folder, updated)
    # A later start must honour the saved WebUI port over a different DSM default.
    with service(target, state, port=PORT + 1):
        verify(folder, updated, new_queue)
    profile.rename(state / "upgraded-profile")
    backup.rename(profile)
    with service(previous, state):
        verify(folder, jobs, old_queue)
