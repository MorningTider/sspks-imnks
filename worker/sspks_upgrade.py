#!/usr/bin/python3
"""Install DSM upgrade hooks and retire managed snapshots after a verified start."""

import http.client
import json
import os
from pathlib import Path
import re
import shutil
import subprocess
import sys
import tarfile
import tempfile
import time

PORTS = {"EmbyServerSSPKS": 8096, "qBittorrent": 8085, "MoviePilot": 13000,
         "bookorbit-native": 8184, "siyuan-native": 6806}
PENDING = ".sspks-upgrade-pending"
ARCHIVES = {"EmbyServerSSPKS": ("config", "data", "plugins"),
            "qBittorrent": ("qBittorrent_conf",)}


POLICY = None
MANAGED = ".sspks-snapshots"


def validate_policy(policy):
    if not isinstance(policy, dict) or set(policy) - {"paths", "healthPort", "healthPath"}:
        raise ValueError("Invalid snapshot policy")
    paths = policy.get("paths")
    rule = r"(?:[A-Za-z0-9_][A-Za-z0-9_.-]*/)*(?:[A-Za-z0-9_][A-Za-z0-9_.-]*|\*\.[A-Za-z0-9_-]+)"
    if (not isinstance(paths, list) or not 1 <= len(paths) <= 32
            or any(not isinstance(p, str) or len(p) > 240 or not re.fullmatch(rule, p) for p in paths)
            or len(set(paths)) != len(paths)):
        raise ValueError("Invalid snapshot paths")
    port, path = policy.get("healthPort"), policy.get("healthPath")
    if port is not None or path is not None:
        if (type(port) is not int or not 1 <= port <= 65535 or not isinstance(path, str)
                or path.startswith("//") or not re.fullmatch(r"/[A-Za-z0-9_./~-]{0,199}", path)):
            raise ValueError("Invalid readiness check")


def snapshot_paths(state, paths):
    selected = set()
    for pattern in paths:
        parent = state
        for part in Path(pattern).parts[:-1]:
            parent = parent / part
            if parent.is_symlink() or parent.is_mount() or not parent.is_dir():
                raise ValueError("备份路径不可用，请检查套件数据目录。")
        matches = [state / pattern]
        if "*" in pattern:
            matches = [p for p in parent.glob(Path(pattern).name) if not p.name.startswith(".") and p.is_file()]
        if not matches:
            raise ValueError("升级备份规则未匹配到文件。")
        for entry in matches:
            if entry.is_symlink() or entry.is_mount() or not (entry.is_dir() or entry.is_file()):
                raise ValueError("升级备份路径不安全或不存在。")
            selected.add(entry)
    return sorted(p for p in selected if not selected.intersection(p.parents))


def managed_directory(state):
    directory = state / MANAGED
    if directory.is_symlink() or directory.is_mount() or (directory.exists() and directory.stat().st_mode & 0o077):
        raise ValueError("升级备份目录无效。")
    directory.mkdir(mode=0o700, exist_ok=True)
    return directory


def managed_snapshot(state, package, policy):
    selected = snapshot_paths(state, policy["paths"])
    directory = managed_directory(state)

    def safe_member(member):
        if not (member.isfile() or member.isdir() or member.islnk()) or (state / member.name).is_mount():
            raise ValueError("升级备份范围内存在链接、挂载点或特殊文件。")
        return member

    with tempfile.NamedTemporaryFile(dir=directory) as output:
        with tarfile.open(fileobj=output, mode="w") as archive:
            for path in selected:
                archive.add(str(path), arcname=str(path.relative_to(state)), filter=safe_member)
        output.flush()
        os.fsync(output.fileno())
        os.link(output.name, directory / (package + "-" + os.urandom(12).hex() + ".tar"))


def install_hooks(metadata, cleanup, policy=None):
    info = {key: value for key, _, value in re.findall(
        r"""(?m)^[ \t]*(package|version)[ \t]*=[ \t]*(["'])(.*?)\2[ \t]*$""", (metadata / "INFO").read_text())}
    package = info.get("package")
    if policy is None and package not in PORTS:
        return
    if policy is not None:
        validate_policy(policy)
    if not package or not re.fullmatch(r"[A-Za-z0-9_][A-Za-z0-9_.-]{0,127}", package):
        raise ValueError("Invalid managed package ID")
    version = info["version"]
    if not re.fullmatch(r"[0-9]+(?:[._-][0-9]+)+", version):
        raise ValueError("Invalid managed package version")
    scripts = metadata / "scripts"
    helper = scripts / "sspks-upgrade"
    if helper.exists() or helper.is_symlink():
        raise ValueError("Reserved upgrade script name")
    helper.write_text(Path(__file__).read_text().replace("POLICY = None", "POLICY = " + repr(policy), 1))
    helper.chmod(0o755)
    hooks = ["preupgrade", "postupgrade", "start-stop-status"]
    if package == "EmbyServerSSPKS":
        hooks.append("preinst")
    for hook in hooks:
        current = scripts / hook
        original = scripts / ("sspks-original-" + hook)
        if original.exists() or original.is_symlink() or current.is_symlink():
            raise ValueError("Reserved or linked lifecycle script name")
        if current.exists():
            current.rename(original)
        elif hook == "start-stop-status":
            raise ValueError("Managed package needs a service script")
        call = '"$here/' + original.name + '" "$@"\n' if original.exists() else ""
        command = f'"$here/sspks-upgrade" {package} {version} {int(cleanup is not False)} '
        body = '#!/bin/sh\nset -e\nhere=$(CDPATH= cd "$(dirname "$0")" && pwd)\n'
        if hook in ("preinst", "preupgrade"):
            body += command + hook + "\n" + call
        elif hook == "postupgrade":
            body += call + command + "postupgrade\n"
        else:
            body += call + 'if [ "$1" = start ] && [ -f "$' + '{SYNOPKG_PKGVAR:?}/' + PENDING + '" ]; then\n'
            body += "    " + command + 'check || echo "SSPKS 升级检查未完成，保留备份。" >&2\nfi\n'
        current.write_text(body)
        current.chmod(0o755)


def preflight_emby(state):
    for table in (Path("/proc/net/tcp"), Path("/proc/net/tcp6")):
        if table.exists():
            for line in table.read_text().splitlines()[1:]:
                fields = line.split()
                if fields[3] == "0A" and fields[1].endswith(":1FA0"):
                    raise ValueError("8096 端口已被占用。请先停用官方 Emby Server 或释放端口，再更新 SSPKS 版。")
    if Path("/var/packages/EmbyServer").exists() and not (state / "config/system.xml").is_file():
        raise ValueError("发现官方 Emby Server。SSPKS 版使用独立数据目录，请先停用官方版并迁移数据。")


def snapshot(state, package):
    names = ARCHIVES[package]
    with tempfile.NamedTemporaryFile(dir=state) as output:
        with tarfile.open(fileobj=output, mode="w") as archive:
            for name in names:
                path = state / name
                if name == "plugins" and not path.exists():
                    continue
                if path.is_symlink() or not path.is_dir():
                    raise ValueError("升级前无法确认套件数据目录，中止升级。")
                archive.add(str(path), arcname=name)
        output.flush()
        os.fsync(output.fileno())
        os.link(output.name, state / (".sspks-upgrade-" + os.urandom(12).hex() + ".tar"))


def retire(state, package):
    if package in ARCHIVES:
        for item in state.iterdir():
            if re.fullmatch(r"\.sspks-upgrade-[a-f0-9]{24}\.tar", item.name) and item.is_file() and not item.is_symlink():
                item.unlink()
    elif package == "bookorbit-native":
        base = state / "backups"
        guard = state / "upgrade-guard.json"
        if base.is_symlink() or not base.is_dir() or guard.is_symlink():
            return
        current = Path(json.loads(guard.read_text())["configurationBackup"])
        if current.parent.resolve() != base.resolve() or not current.is_dir() or current.is_symlink():
            return
        for item in base.iterdir():
            if item.is_symlink() or not item.is_dir() or not re.fullmatch(r"\d{8}T\d{12}Z", item.name):
                continue
            config = item / "service.json"
            if list(item.iterdir()) == [config] and config.is_file() and not config.is_symlink():
                config.unlink()
                item.rmdir()
        if not current.exists():
            guard.unlink()
    elif package == "MoviePilot":
        pointer = state / ".moviepilot-upgrade"
        if pointer.is_symlink() or not pointer.is_file():
            return
        current = pointer.read_text().strip()
        if (not re.fullmatch(r"\./before-upgrade\.[A-Za-z0-9]{8}", current)
                or (state / current).is_symlink() or not (state / current / "config").is_dir()):
            return
        for item in state.iterdir():
            if item.is_symlink() or not item.is_dir() or not re.fullmatch(r"before-upgrade\.[A-Za-z0-9]{8}", item.name):
                continue
            names = {p.name for p in item.iterdir()}
            if names not in ({"config"}, {"config", "plugins"}):
                continue
            if (not item.is_mount() and shutil.rmtree.avoids_symlink_attacks
                    and all((item / name).is_dir() and not (item / name).is_symlink()
                            and not (item / name).is_mount() for name in names)):
                shutil.rmtree(item)
        if not (state / current).exists():
            pointer.unlink()
    elif package == "siyuan-native":
        archive = state / "preupgrade.tar"
        if archive.is_file() and not archive.is_symlink():
            with tarfile.open(str(archive), "r:") as source:
                names = {member.name.split("/")[0] for member in source}
            if names == {"workspace", "home", "access-code"}:
                archive.unlink()


def ready(package, version):
    service = Path(__file__).parent / "sspks-original-start-stop-status"
    if subprocess.call([str(service), "status"], stdout=subprocess.DEVNULL) != 0:
        return False
    if POLICY is not None:
        port = POLICY.get("healthPort")
        if port is None:
            return True
        client = http.client.HTTPConnection("127.0.0.1", port, timeout=2)
        try:
            client.request("GET", POLICY["healthPath"])
            return 200 <= client.getresponse().status < 300
        except (OSError, http.client.HTTPException):
            return False
        finally:
            client.close()
    if package in ("bookorbit-native", "siyuan-native"):
        # Their status scripts check both the managed process and application API.
        return True
    port = PORTS[package]
    if package == "qBittorrent":
        port = int(os.environ.get("SYNOPKG_PKGPORT") or port)
    connection = http.client.HTTPConnection("127.0.0.1", port, timeout=2)
    try:
        connection.request("GET", "/emby/System/Info/Public" if package == "EmbyServerSSPKS" else "/")
        response = connection.getresponse()
        if package == "EmbyServerSSPKS":
            return response.status == 200 and json.loads(response.read(65536)).get("Version") == version.split("-")[0]
        return 200 <= response.status < 400 or response.status in (401, 403)
    except (OSError, ValueError, http.client.HTTPException):
        return False
    finally:
        connection.close()


def lifecycle(state, package, version, cleanup, action):
    pending = state / PENDING
    if action == "preinst" and os.environ.get("SYNOPKG_PKG_STATUS") == "UPGRADE":
        return
    if action in ("preinst", "preupgrade") and package == "EmbyServerSSPKS":
        preflight_emby(state)
    if action == "preupgrade":
        if pending.is_file() or pending.is_symlink():
            pending.unlink()
        if POLICY is not None:
            managed_snapshot(state, package, POLICY)
        elif package in ARCHIVES:
            snapshot(state, package)
    elif action == "postupgrade" and cleanup:
        with pending.open("x") as marker:
            marker.write(package + "/" + version)
    elif action == "check" and cleanup and pending.is_file() and not pending.is_symlink():
        if pending.read_text() != package + "/" + version:
            return
        for attempt in range(30):
            if ready(package, version):
                if POLICY is None:
                    retire(state, package)
                else:
                    for item in managed_directory(state).iterdir():
                        if (re.fullmatch(re.escape(package) + r"-[a-f0-9]{24}\.tar", item.name)
                                and not item.is_symlink() and item.is_file()):
                            item.unlink()
                pending.unlink()
                return
            time.sleep(1)
        raise ValueError("新版本尚未就绪，保留升级备份。")


if __name__ == "__main__":
    os.umask(0o077)
    name, revision, enabled, phase = sys.argv[1:]
    try:
        root = os.environ.get("SYNOPKG_PKGVAR") or ("/var/packages/" + name + "/var")
        lifecycle(Path(root), name, revision, enabled == "1", phase)
    except (OSError, ValueError, KeyError, tarfile.TarError) as error:
        message = str(error) if type(error) is ValueError else "SSPKS 升级备份检查失败，请检查空间和目录权限。"
        if os.environ.get("SYNOPKG_TEMP_LOGFILE"):
            Path(os.environ["SYNOPKG_TEMP_LOGFILE"]).write_text(message + "\n")
        sys.exit(message)
