#!/usr/bin/python3
"""Generate DSM hooks from the approved revision. No package registry is required."""
import hashlib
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

PENDING = ".sspks-upgrade-pending"
MANAGED = ".sspks-snapshots"
POLICY = None
IDENTIFIER = r"[A-Za-z0-9_][A-Za-z0-9_.-]{0,127}"
RELATIVE = r"(?:[A-Za-z0-9_][A-Za-z0-9_.-]*/)*(?:[A-Za-z0-9_][A-Za-z0-9_.-]*|\*\.[A-Za-z0-9_-]+)"
FIELD = r"[A-Za-z_][A-Za-z0-9_]*(?:\.[A-Za-z_][A-Za-z0-9_]*)*"
RULE_KEYS = {"optionalPaths", "checkPorts", "conflictPackages", "migrationMarker", "usePackagePort",
             "healthStatuses", "versionField", "versionMode", "attempts", "scriptBackup"}


def valid_name(value, pattern=IDENTIFIER):
    return isinstance(value, str) and len(value) <= 240 and re.fullmatch(pattern, value)


def valid_port(port):
    return type(port) is int and 1 <= port <= 65535


def valid_items(items, check):
    return (isinstance(items, list) and len(items) <= 32 and all(check(i) for i in items)
            and len(set(items)) == len(items))


def validate_script_backup(spec):
    if not isinstance(spec, dict) or set(spec) - {"archive", "pointer", "pointerField", "parent",
                                                 "requiredEntries", "optionalEntries"}:
        raise ValueError("Invalid script backup")
    archive, pointer = spec.get("archive"), spec.get("pointer")
    entries, optional = spec.get("requiredEntries"), spec.get("optionalEntries") or []
    if ((archive is None) == (pointer is None) or not entries
            or not valid_items(entries, valid_name) or not valid_items(optional, valid_name)
            or set(entries).intersection(optional)):
        raise ValueError("Invalid script backup entries")
    if archive is not None:
        if (not valid_name(archive) or not archive.endswith(".tar")
                or spec.get("pointerField") is not None or spec.get("parent") is not None):
            raise ValueError("Invalid archive")
    elif (not valid_name(pointer, r"\.?[A-Za-z0-9_][A-Za-z0-9_.-]{0,127}") or pointer.startswith(".sspks-")
          or (spec.get("parent") is not None and not valid_name(spec["parent"]))
          or (spec.get("pointerField") is not None and not valid_name(spec["pointerField"], FIELD))):
        raise ValueError("Invalid backup pointer")


def status_matches(status, statuses):
    for item in statuses.split(","):
        parts = item.split("-")
        if int(parts[0]) <= status <= int(parts[-1]):
            return True
    return False


def validate_policy(policy):
    if not isinstance(policy, dict) or set(policy) - {"paths", "healthPort", "healthPath", "rules"}:
        raise ValueError("Invalid snapshot policy")
    rules = policy.get("rules")
    if rules is None:
        rules = {}
    if not isinstance(rules, dict) or set(rules) - RULE_KEYS:
        raise ValueError("Invalid upgrade rules")
    paths, optional = policy.get("paths"), rules.get("optionalPaths", [])
    ports, conflicts = rules.get("checkPorts", []), rules.get("conflictPackages", [])
    marker = rules.get("migrationMarker")
    if (not valid_items(paths, lambda p: valid_name(p, RELATIVE))
            or not valid_items(optional, lambda p: valid_name(p, RELATIVE))
            or set(paths).intersection(optional) or len(paths) + len(optional) > 32
            or (optional and not paths)):
        raise ValueError("Invalid snapshot paths")
    if (not valid_items(ports, valid_port) or not valid_items(conflicts, valid_name)
            or (marker is not None and (not conflicts or not valid_name(marker, RELATIVE) or "*" in marker))):
        raise ValueError("Invalid preflight rules")
    if rules.get("scriptBackup") is not None:
        validate_script_backup(rules["scriptBackup"])
    port, path = policy.get("healthPort"), policy.get("healthPath")
    if not paths and not ports and not conflicts and not rules.get("scriptBackup") and port is None:
        raise ValueError("Empty upgrade policy")
    if port is not None or path is not None:
        if not valid_port(port) or not valid_name(path, r"/[A-Za-z0-9_./~-]{0,199}") or path.startswith("//"):
            raise ValueError("Invalid readiness check")
    if port is None and any(rules.get(k) is not None for k in
                            ("usePackagePort", "healthStatuses", "versionField", "versionMode")):
        raise ValueError("Missing readiness endpoint")
    statuses = rules.get("healthStatuses", "200-299")
    if (not isinstance(statuses, str) or not 1 <= len(statuses) <= 128
            or any(not re.fullmatch(r"[1-5][0-9]{2}(?:-[1-5][0-9]{2})?", item) or item[:3] > item[-3:]
                   for item in statuses.split(","))):
        raise ValueError("Invalid HTTP statuses")
    attempts = rules.get("attempts", 30)
    if (type(attempts) is not int or not 1 <= attempts <= 300 or type(rules.get("usePackagePort", False)) is not bool
            or (rules.get("versionField") is not None and not valid_name(rules["versionField"], FIELD))
            or (rules.get("versionMode") is not None and
                (not rules.get("versionField") or rules["versionMode"] not in ("PACKAGE", "APPLICATION")))):
        raise ValueError("Invalid readiness rules")


def preflight(state, rules):
    ports = set(rules.get("checkPorts", []))
    if ports:
        for table in (Path("/proc/net/tcp"), Path("/proc/net/tcp6")):
            if not table.exists() and table.name == "tcp6":
                continue
            for line in table.read_text().splitlines()[1:]:
                fields = line.split()
                if fields[3] == "0A":
                    port = int(fields[1].split(":")[-1], 16)
                    if port in ports:
                        raise ValueError(f"TCP 端口 {port} 已被占用，请先释放端口。")
    for package in rules.get("conflictPackages", []):
        if (Path("/var/packages") / package).exists():
            marker = rules.get("migrationMarker")
            if not marker or not (state / marker).is_file() or not snapshot_paths(state, [marker])[0].is_file():
                raise ValueError(f"发现冲突套件 {package}，请核对迁移状态。")


def snapshot_paths(state, paths, optional=False):
    selected = set()
    for pattern in paths:
        parent = state
        for part in Path(pattern).parts[:-1]:
            parent = parent / part
            if parent.is_symlink() or parent.is_mount() or (not parent.is_dir() and (not optional or parent.exists())):
                raise ValueError("备份路径不可用，请检查套件数据目录。")
        matches = [state / pattern]
        if "*" in pattern:
            matches = [p for p in parent.glob(Path(pattern).name) if not p.name.startswith(".") and p.is_file()]
        if not matches and not optional:
            raise ValueError("升级备份规则未匹配到文件。")
        for entry in matches:
            if optional and not entry.is_symlink() and not entry.exists():
                continue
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
    selected = set(snapshot_paths(state, policy["paths"]))
    selected.update(snapshot_paths(state, (policy.get("rules") or {}).get("optionalPaths", []), True))
    selected = sorted(path for path in selected if not selected.intersection(path.parents))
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
    if policy is None:
        if cleanup is not None:
            raise ValueError("组包修订只有清理开关，缺少升级策略。请确认备份路径及检查规则后保存新修订。")
        return
    validate_policy(policy)
    rules = policy.get("rules") or {}
    if package in rules.get("conflictPackages", []):
        raise ValueError("冲突套件不能包含当前套件。")
    if not package or not re.fullmatch(r"[A-Za-z0-9_][A-Za-z0-9_.-]{0,127}", package):
        raise ValueError("Invalid managed package ID")
    version = info["version"]
    if not re.fullmatch(r"[0-9]+(?:[._-][0-9]+)+", version):
        raise ValueError("Invalid managed package version")
    scripts = metadata / "scripts"
    if rules.get("scriptBackup") and not (scripts / "preupgrade").is_file():
        raise ValueError("脚本副本需要原有 preupgrade 脚本。")
    helper = scripts / "sspks-upgrade"
    if helper.exists() or helper.is_symlink():
        raise ValueError("Reserved upgrade script name")
    helper.write_text(Path(__file__).read_text().replace("POLICY = None", "POLICY = " + repr(policy), 1))
    helper.chmod(0o755)
    hooks = ["preupgrade", "postupgrade", "start-stop-status"]
    if rules.get("checkPorts") or rules.get("conflictPackages"):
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
            if hook == "preupgrade" and rules.get("scriptBackup") and cleanup is not False:
                body += command + 'capture || echo "无法确认升级副本，保留原文件。" >&2\n'
        elif hook == "postupgrade":
            body += call + command + "postupgrade\n"
        else:
            body += call + 'if [ "$1" = start ] && [ -f "$' + '{SYNOPKG_PKGVAR:?}/' + PENDING + '" ]; then\n'
            body += "    " + command + 'check || echo "SSPKS 升级检查未完成，保留备份。" >&2\nfi\n'
        current.write_text(body)
        current.chmod(0o755)


def field(data, key):
    for part in key.split("."):
        if not isinstance(data, dict) or part not in data:
            raise ValueError("未找到配置的 JSON 字段。")
        data = data[part]
    return data


def identity(item):
    if not item.exists() or item.is_symlink() or item.is_mount():
        return None
    stat = item.stat()
    return [stat.st_dev, stat.st_ino, stat.st_size, stat.st_mtime_ns, stat.st_ctime_ns]


def backup_parent(state, spec):
    parent = state / spec["parent"] if spec.get("parent") else state
    if parent != state and (parent.is_symlink() or parent.is_mount()):
        raise ValueError("升级副本的父目录无效。")
    return parent


def read_pointer(state, spec):
    pointer = state / spec["pointer"]
    if not pointer.is_file() or pointer.is_symlink() or pointer.stat().st_size > 65536:
        raise ValueError("找不到有效的升级副本标记。")
    value = pointer.read_text().strip()
    if spec.get("pointerField"):
        value = field(json.loads(value), spec["pointerField"])
    if not isinstance(value, str):
        raise ValueError("升级副本标记格式不正确。")
    path = state / value
    parent = backup_parent(state, spec)
    if not valid_name(path.name) or ".." in path.parts or path.parent.resolve() != parent.resolve():
        raise ValueError("升级副本路径超出配置范围。")
    return parent / path.name


def read_archive_entries(item):
    with tarfile.open(str(item), "r:*") as archive:
        return {Path(member.name).parts[0] for member in archive if Path(member.name).parts}


def script_candidate(state, spec):
    if spec.get("archive"):
        item = state / spec["archive"]
        if identity(item) is None or not item.is_file():
            raise ValueError("归档副本不存在或路径无效。")
        names = read_archive_entries(item)
    else:
        item = read_pointer(state, spec)
        if identity(item) is None or not item.is_dir():
            raise ValueError("目录副本不存在或路径无效。")
        names = {child.name for child in item.iterdir()}
    required = set(spec["requiredEntries"])
    if not required <= names <= required.union(spec.get("optionalEntries") or []):
        raise ValueError("升级副本内容与配置不符，保留副本。")
    return item


def directory_signature(folder):
    """Do not remove a script snapshot if it changed while the new service was starting."""
    digest = hashlib.sha256()

    def fail(error):
        raise error

    for root, dirs, files in os.walk(folder, onerror=fail):
        dirs.sort()
        for name in dirs + sorted(files):
            entry = Path(root) / name
            info = identity(entry)
            if info is None or not (entry.is_dir() or entry.is_file()):
                raise ValueError("目录副本含有链接、挂载点或特殊文件，保留副本。")
            digest.update(json.dumps([str(entry.relative_to(folder)), info]).encode())
    return digest.hexdigest()


def script_record(state, version):
    return managed_directory(state) / ("script-" + version + ".json")


def track_script(state, version, spec, before):
    # Only a new snapshot reported by the original preupgrade hook can be retired.
    record = script_record(state, version)
    if before:
        if spec.get("archive"):
            previous = {"archive": identity(state / spec["archive"])}
        else:
            parent = backup_parent(state, spec)
            previous = {"existing": [p.name for p in parent.iterdir()] if parent.is_dir() else [],
                        "pointer": identity(state / spec["pointer"])}
        if record.is_file() or record.is_symlink():
            record.unlink()
        data = previous
    else:
        if record.is_symlink() or not record.is_file():
            return
        previous = json.loads(record.read_text())
        item = script_candidate(state, spec)
        data = {"item": item.name, "identity": identity(item)}
        if spec.get("archive"):
            if previous["archive"] == data["identity"]:
                return
        else:
            data["pointer"] = identity(state / spec["pointer"])
            if previous["pointer"] == data["pointer"] or item.name in previous["existing"]:
                return
            data["entries"] = directory_signature(item)
        record.unlink()
    with record.open("x") as output:
        json.dump(data, output)


def retire_script(state, version, spec):
    record = script_record(state, version)
    if record.is_symlink() or not record.is_file():
        return
    data = json.loads(record.read_text())
    if not isinstance(data, dict) or not data.get("identity"):
        return
    item = script_candidate(state, spec)
    if data["item"] != item.name or data["identity"] != identity(item):
        raise ValueError("升级副本已变化，保留副本。")
    if spec.get("archive"):
        item.unlink()
    else:
        pointer = state / spec["pointer"]
        if data["pointer"] != identity(pointer) or not shutil.rmtree.avoids_symlink_attacks:
            raise ValueError("无法安全清理目录副本。")
        if data.get("entries") != directory_signature(item):
            raise ValueError("目录副本内容已变化，保留副本。")
        shutil.rmtree(item)
        pointer.unlink()
    record.unlink()


def ready(version, policy):
    service = Path(__file__).parent / "sspks-original-start-stop-status"
    if subprocess.call([str(service), "status"], stdout=subprocess.DEVNULL) != 0:
        return False
    port = policy.get("healthPort")
    if port is None:
        return True
    rules = policy.get("rules") or {}
    if rules.get("usePackagePort"):
        port = int(os.environ.get("SYNOPKG_PKGPORT") or port)
        if not valid_port(port):
            return False
    connection = http.client.HTTPConnection("127.0.0.1", port, timeout=2)
    try:
        connection.request("GET", policy["healthPath"])
        response = connection.getresponse()
        if not status_matches(response.status, rules.get("healthStatuses", "200-299")):
            return False
        if rules.get("versionField"):
            expected = version.split("-")[0] if rules.get("versionMode") == "APPLICATION" else version
            return field(json.loads(response.read(65536)), rules["versionField"]) == expected
        return True
    except (OSError, ValueError, http.client.HTTPException):
        return False
    finally:
        connection.close()


def lifecycle(state, package, version, cleanup, action):
    rules = POLICY.get("rules") or {}
    spec = rules.get("scriptBackup")
    pending = state / PENDING
    if action == "preinst" and os.environ.get("SYNOPKG_PKG_STATUS") == "UPGRADE":
        return
    if action in ("preinst", "preupgrade"):
        preflight(state, rules)
    if action == "preupgrade":
        if pending.is_file() or pending.is_symlink():
            pending.unlink()
        if POLICY["paths"]:
            managed_snapshot(state, package, POLICY)
        if cleanup and spec:
            track_script(state, version, spec, True)
    elif action == "capture" and cleanup and spec:
        track_script(state, version, spec, False)
    elif action == "postupgrade" and cleanup:
        with pending.open("x") as marker:
            marker.write(package + "/" + version)
    elif action == "check" and cleanup and pending.is_file() and not pending.is_symlink():
        if pending.read_text() != package + "/" + version:
            return
        for attempt in range(rules.get("attempts", 30)):
            if ready(version, POLICY):
                if spec:
                    retire_script(state, version, spec)
                if POLICY["paths"]:
                    for item in managed_directory(state).iterdir():
                        if (re.fullmatch(re.escape(package) + r"-[a-f0-9]{24}\.tar", item.name)
                                and not item.is_symlink() and not item.is_mount() and item.is_file()):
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
