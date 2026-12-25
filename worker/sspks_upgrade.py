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
HOLD = ".sspks-acceptance"
MANAGED = ".sspks-snapshots"
POLICY = None
IDENTIFIER = r"[A-Za-z0-9_][A-Za-z0-9_.-]{0,127}"
RELATIVE = r"(?:[A-Za-z0-9_][A-Za-z0-9_.-]*/)*(?:[A-Za-z0-9_][A-Za-z0-9_.-]*|\*\.[A-Za-z0-9_-]+)"
FIELD = r"[A-Za-z_][A-Za-z0-9_]*(?:\.[A-Za-z_][A-Za-z0-9_]*)*"
RULE_KEYS = {"optionalPaths", "checkPorts", "conflictPackages", "migrationMarker", "usePackagePort",
             "healthStatuses", "versionField", "versionMode", "attempts", "scriptBackup", "lifecycle"}
VERSION = r"[0-9]+(?:[._-][0-9]+)+"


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


def validate_lifecycle(config, paths):
    flags = {"verifyStart", "verifyStop", "protectUninstall", "allowRestore"}
    if (not isinstance(config, dict) or set(config) - flags - {"persistentPaths", "minimumFreeMiB", "minimumVersion"}
            or any(type(config.get(key, False)) is not bool for key in flags)):
        raise ValueError("Invalid lifecycle rules")
    directories = config.get("persistentPaths", [])
    minimum = config.get("minimumVersion")
    space = config.get("minimumFreeMiB")
    if (not valid_items(directories, lambda p: valid_name(p, RELATIVE) and "*" not in p)
            or (minimum is not None and not valid_name(minimum, VERSION))
            or (space is not None and (type(space) is not int or not 1 <= space <= 2147483647))
            or (config.get("protectUninstall") and not directories)
            or (config.get("allowRestore") and not paths)
            or not any(config.values())):
        raise ValueError("Invalid lifecycle settings")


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
    if rules.get("lifecycle") is not None:
        validate_lifecycle(rules["lifecycle"], paths)
    port, path = policy.get("healthPort"), policy.get("healthPath")
    if not paths and not ports and not conflicts and not rules.get("scriptBackup") and not rules.get("lifecycle") and port is None:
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


def version_parts(version):
    if not valid_name(version, VERSION):
        raise ValueError("无法确认已安装的套件版本，已停止升级。")
    parts = [int(part) for part in re.split(r"[._-]", version)]
    while parts and parts[-1] == 0:
        parts.pop()
    return parts


def persistent_directories(state, config, action):
    for relative in config.get("persistentPaths", []):
        directory = state
        for part in Path(relative).parts:
            directory /= part
            if directory.is_symlink() or directory.is_mount():
                raise ValueError(f"持久化目录 {relative} 包含链接或挂载点。")
            if action == "postinst":
                directory.mkdir(mode=0o700, exist_ok=True)
            if action == "preuninst" and not directory.exists():
                break
            if not directory.is_dir() or not os.access(directory, os.R_OK | os.W_OK | os.X_OK):
                raise ValueError(f"持久化目录 {relative} 不存在或权限不足。")
        else:
            if action == "preuninst" and any(directory.iterdir()):
                raise ValueError(f"目录 {relative} 仍有数据，请先备份并移出后再卸载。")


def preflight(state, rules, upgrading=False):
    config = rules.get("lifecycle") or {}
    space = config.get("minimumFreeMiB")
    if space:
        volume = state if state.is_dir() else Path(os.environ.get("SYNOPKG_PKGDEST_VOL") or state)
        if shutil.disk_usage(volume).free < space * 1024 * 1024:
            raise ValueError(f"套件数据卷可用空间不足 {space} MiB。")
    if upgrading:
        minimum = config.get("minimumVersion")
        if minimum and version_parts(os.environ.get("SYNOPKG_OLD_PKGVER")) < version_parts(minimum):
            raise ValueError(f"当前套件低于最低升级起点 {minimum}。")
        persistent_directories(state, config, "preupgrade")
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


def snapshot_digest(source):
    digest = hashlib.sha256()
    for chunk in iter(lambda: source.read(1024 * 1024), b""):
        digest.update(chunk)
    return digest.hexdigest()


def managed_snapshot(state, package, policy, version):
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
        item = directory / (package + "-" + os.urandom(12).hex() + ".tar")
        os.link(output.name, item)
    record = {"package": package, "version": version, "file": item.name, "identity": identity(item)}
    if ((policy.get("rules") or {}).get("lifecycle") or {}).get("allowRestore"):
        with item.open("rb") as source:
            record["sha256"] = snapshot_digest(source)
    with item.with_suffix(".json").open("x") as manifest:
        json.dump(record, manifest)
        manifest.flush()
        os.fsync(manifest.fileno())
    return item.name


def snapshot_record(item, package):
    manifest = item.with_suffix(".json")
    if (not re.fullmatch(re.escape(package) + r"-[a-f0-9]{24}\.tar", item.name)
            or not manifest.is_file() or manifest.is_symlink() or manifest.stat().st_size > 4096):
        return None
    record = json.loads(manifest.read_text())
    if not isinstance(record, dict) or record.get("package") != package or record.get("file") != item.name:
        return None
    if not item.is_file() or not record.get("identity") or record["identity"] != identity(item):
        raise ValueError("受管快照已变化，请核对归档。")
    return record


def current_snapshot(state, package, version):
    directory = managed_directory(state)
    receipt = directory / "current"
    if receipt.is_symlink() or not receipt.is_file() or receipt.stat().st_size > 256:
        raise ValueError("缺少本次升级的快照凭据。")
    filename = receipt.read_text()
    if not filename or Path(filename).name != filename:
        raise ValueError("升级快照凭据无效。")
    item = directory / filename
    record = snapshot_record(item, package)
    if not record or record.get("version") != version:
        raise ValueError("快照与当前套件版本不符，保留副本。")
    return item, receipt


def retire_snapshot(state, package, version):
    item, receipt = current_snapshot(state, package, version)
    item.unlink()
    item.with_suffix(".json").unlink()
    receipt.unlink()


def unpack_snapshot(source, target):
    # DSM Python versions differ in their tar extraction filters. Only materialize
    # regular files and directories inside an empty private staging directory.
    with tarfile.open(fileobj=source, mode="r:") as archive:
        files = {}
        for member in archive:
            path = Path(member.name)
            if not path.parts or path.is_absolute() or ".." in path.parts:
                raise ValueError("快照含越界路径。")
            destination = target / path
            destination.parent.mkdir(mode=0o700, parents=True, exist_ok=True)
            if member.isdir():
                destination.mkdir(mode=0o700, exist_ok=True)
            elif member.isfile():
                with archive.extractfile(member) as data, destination.open("xb") as output:
                    shutil.copyfileobj(data, output)
                files[member.name] = destination
            elif member.islnk() and member.linkname in files:
                os.link(files[member.linkname], destination)
            else:
                raise ValueError("快照含不安全的链接或特殊文件。")


def restore_snapshot(state, package, filename):
    directory = managed_directory(state)
    if not filename or Path(filename).name != filename:
        raise ValueError("请指定本套件的受管快照文件名。")
    item = directory / filename
    record = snapshot_record(item, package)
    if not record or not record.get("sha256"):
        raise ValueError("快照未启用隔离恢复，或缺少可验证的清单。")
    with item.open("rb") as source:
        if snapshot_digest(source) != record["sha256"]:
            raise ValueError("快照摘要不匹配。")
        source.seek(0)
        target = Path(tempfile.mkdtemp(prefix="restore-", dir=directory))
        try:
            unpack_snapshot(source, target)
            if identity(item) != record["identity"]:
                raise ValueError("恢复过程中快照发生变更。")
        except (OSError, ValueError, tarfile.TarError):
            shutil.rmtree(target)
            raise
    return target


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
    if not re.fullmatch(VERSION, version):
        raise ValueError("Invalid managed package version")
    scripts = metadata / "scripts"
    if rules.get("scriptBackup") and not (scripts / "preupgrade").is_file():
        raise ValueError("脚本副本需要原有 preupgrade 脚本。")
    helper = scripts / "sspks-upgrade"
    if helper.exists() or helper.is_symlink():
        raise ValueError("Reserved upgrade script name")
    protection = "NONE"
    if policy["paths"] or rules.get("scriptBackup"):
        protection = "RETAIN" if cleanup is False else "CLEANUP"
    body = Path(__file__).read_text().replace("POLICY = None", "POLICY = " + repr(policy), 1)
    helper.write_text(body + "\n# SSPKS-ACCEPTANCE-V1 " + protection + "\n")
    helper.chmod(0o755)
    hooks = ["preupgrade", "postupgrade", "start-stop-status"]
    config = rules.get("lifecycle") or {}
    if rules.get("checkPorts") or rules.get("conflictPackages") or config.get("minimumFreeMiB"):
        hooks.append("preinst")
    if config.get("persistentPaths"):
        hooks.append("postinst")
    if config.get("protectUninstall"):
        hooks.append("preuninst")
    command = f'"$here/sspks-upgrade" {package} {version} {int(cleanup is not False)} '
    prologue = '#!/bin/sh\nset -e\nhere=$(CDPATH= cd "$(dirname "$0")" && pwd)\n'
    if config.get("allowRestore"):
        restore = scripts / "sspks-restore"
        with restore.open("x") as script:
            script.write(prologue + command + 'restore "$@"\n')
        restore.chmod(0o755)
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
        body = prologue
        if hook in ("preinst", "preupgrade", "preuninst"):
            body += command + hook + "\n" + call
            if hook == "preupgrade" and rules.get("scriptBackup") and cleanup is not False:
                body += command + 'capture || echo "无法确认升级副本，保留原文件。" >&2\n'
        elif hook in ("postinst", "postupgrade"):
            body += call + command + hook + "\n"
        else:
            body += call
            if config.get("verifyStop"):
                body += 'if [ "$1" = stop ]; then\n    ' + command + 'stopped\nfi\n'
            if config.get("verifyStart"):
                body += 'if [ "$1" = start ]; then\n    ' + command + 'check\nfi\n'
            elif cleanup is not False:
                body += 'if [ "$1" = start ] && [ -f "$' + '{SYNOPKG_PKGVAR:?}/' + PENDING + '" ]; then\n'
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


def service_status():
    service = Path(__file__).parent / "sspks-original-start-stop-status"
    try:
        return subprocess.call([str(service), "status"], stdout=subprocess.DEVNULL, timeout=5)
    except subprocess.TimeoutExpired:
        return None


def ready(version, policy):
    if service_status() != 0:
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


def wait_for_service(version, stopping=False):
    rules = POLICY.get("rules") or {}
    attempts = rules.get("attempts", 30)
    for attempt in range(attempts):
        if (service_status() == 3 if stopping else ready(version, POLICY)):
            return
        if attempt + 1 < attempts:
            time.sleep(1)
    if stopping:
        raise ValueError("无法确认服务已停止。")
    raise ValueError("服务尚未就绪，保留升级备份。")


def acceptance_owner(state, package, version):
    marker = state / HOLD
    if not marker.is_symlink() and not marker.exists():
        return None
    if marker.is_symlink() or not marker.is_file() or marker.stat().st_size > 320:
        raise ValueError("测试机验收标记无效，保留副本。")
    prefix = package + "/" + version + "/"
    value = marker.read_text()
    if not value.startswith(prefix) or not re.fullmatch(r"[a-f0-9-]{36}", value[len(prefix):]):
        raise ValueError("存在未完成的设备验收，请先核对测试机现场。")
    return value[len(prefix):]


def lifecycle(state, package, version, cleanup, action, approval=None):
    rules = POLICY.get("rules") or {}
    config = rules.get("lifecycle") or {}
    spec = rules.get("scriptBackup")
    pending = state / PENDING
    if action in ("preinst", "postinst", "preuninst") and os.environ.get("SYNOPKG_PKG_STATUS") == "UPGRADE":
        return
    if action in ("preinst", "preupgrade"):
        preflight(state, rules, action == "preupgrade")
    if action == "preupgrade":
        if acceptance_owner(state, package, version) and (pending.exists() or pending.is_symlink()):
            raise ValueError("已有待验收的升级副本。")
        if pending.is_file() or pending.is_symlink():
            pending.unlink()
        if POLICY["paths"]:
            filename = managed_snapshot(state, package, POLICY, version)
            if cleanup:
                receipt = managed_directory(state) / "current"
                if receipt.is_file() or receipt.is_symlink():
                    receipt.unlink()
                with receipt.open("x") as output:
                    output.write(filename)
        if cleanup and spec:
            track_script(state, version, spec, True)
    elif action == "postinst" or (action == "preuninst" and config.get("protectUninstall")):
        persistent_directories(state, config, action)
    elif action == "capture" and cleanup and spec:
        track_script(state, version, spec, False)
    elif action == "postupgrade":
        persistent_directories(state, config, action)
        if cleanup:
            with pending.open("x") as marker:
                marker.write(package + "/" + version)
    elif action == "stopped" and config.get("verifyStop"):
        wait_for_service(version, stopping=True)
    elif action == "check":
        can_retire = (cleanup and pending.is_file() and not pending.is_symlink()
                      and pending.read_text() == package + "/" + version)
        owner = acceptance_owner(state, package, version) if can_retire or approval else None
        if approval is not None and (not can_retire or not owner or owner != approval):
            raise ValueError("测试机验收任务不匹配，保留副本。")
        if can_retire or config.get("verifyStart"):
            wait_for_service(version)
        if not can_retire or (owner is not None and approval is None):
            return
        persistent_directories(state, config, action)
        if approval and POLICY["paths"]:
            current_snapshot(state, package, version)
        if approval and spec:
            receipt = script_record(state, version)
            if (receipt.is_symlink() or not receipt.is_file() or receipt.stat().st_size > 65536
                    or not json.loads(receipt.read_text()).get("identity")):
                raise ValueError("未确认本次脚本副本，保留升级备份。")
        if spec:
            retire_script(state, version, spec)
        if POLICY["paths"]:
            retire_snapshot(state, package, version)
        pending.unlink()
        if approval:
            (state / HOLD).unlink()


if __name__ == "__main__":
    os.umask(0o077)
    try:
        name, revision, enabled, phase, *args = sys.argv[1:]
        root = os.environ.get("SYNOPKG_PKGVAR") or ("/var/packages/" + name + "/var")
        if phase == "restore":
            config = (POLICY.get("rules") or {}).get("lifecycle") or {}
            if not config.get("allowRestore") or len(args) != 1:
                raise ValueError("请启用隔离恢复并指定单个快照文件名。")
            print(restore_snapshot(Path(root), name, args[0]))
        elif phase == "accept":
            if len(args) != 1:
                raise ValueError("缺少设备验收任务编号。")
            lifecycle(Path(root), name, revision, enabled == "1", "check", args[0])
        else:
            lifecycle(Path(root), name, revision, enabled == "1", phase)
    except (OSError, ValueError, KeyError, tarfile.TarError) as error:
        message = str(error) if type(error) is ValueError else "SSPKS 升级备份检查失败，请检查空间和目录权限。"
        if os.environ.get("SYNOPKG_TEMP_LOGFILE"):
            Path(os.environ["SYNOPKG_TEMP_LOGFILE"]).write_text(message + "\n")
        sys.exit(message)
