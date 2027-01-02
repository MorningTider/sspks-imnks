#!/usr/bin/python3
"""Generate DSM hooks from the approved revision. No package registry is required."""
import hashlib
import http.client
import json
import os
from pathlib import Path
import re
import shutil
import stat
import subprocess
import sys
import tarfile
import tempfile
import time

from sspks.upgrade.sspks_database import Database, database_errors, validate_database
from sspks.upgrade.sspks_upgrade_protocol import NativeUpgrade

PENDING = ".sspks-upgrade-pending"
HOLD = ".sspks-acceptance"
FIRST_START = ".sspks-recovery-ready"
REVIEW = ".sspks-recovery-review"
MANAGED = ".sspks-snapshots"
ORIGINAL_MASK = None
POLICY = None
DELIVERY = None
IDENTIFIER = r"[A-Za-z0-9_][A-Za-z0-9_.-]{0,127}"
RELATIVE = r"(?:[A-Za-z0-9_][A-Za-z0-9_.-]*/)*(?:[A-Za-z0-9_][A-Za-z0-9_.-]*|\*\.[A-Za-z0-9_-]+)"
FIELD = r"[A-Za-z_][A-Za-z0-9_]*(?:\.[A-Za-z_][A-Za-z0-9_]*)*"
RULE_KEYS = {"optionalPaths", "checkPorts", "conflictPackages", "migrationMarker", "usePackagePort",
             "healthStatuses", "versionField", "versionMode", "attempts", "scriptBackup", "lifecycle", "database"}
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
    flags = {"verifyStart", "verifyStop", "protectUninstall", "allowRestore", "restoreOnStartFailure"}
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
        config = rules["lifecycle"]
        validate_lifecycle(config, paths or rules.get("database"))
        if config.get("restoreOnStartFailure") and (not config.get("allowRestore") or not config.get("verifyStart")
                or len(paths) != 1 or not valid_name(paths[0]) or optional or rules.get("scriptBackup")
                or rules.get("database")):
            raise ValueError("自动恢复需要隔离恢复、启动检查和单一顶层备份目录。")
    if "database" in rules:
        validate_database(rules["database"], (rules.get("lifecycle") or {}).get("allowRestore"), paths + optional)
    port, path = policy.get("healthPort"), policy.get("healthPath")
    if (not paths and not ports and not conflicts and not rules.get("scriptBackup")
            and not rules.get("lifecycle") and not rules.get("database") and port is None):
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
    auto = ((policy.get("rules") or {}).get("lifecycle") or {}).get("restoreOnStartFailure")

    original_tree = recovery_tree(state, policy["paths"][0]) if auto else None

    def safe_member(member):
        if not (member.isfile() or member.isdir() or member.islnk()) or (state / member.name).is_mount():
            raise ValueError("升级备份范围内存在链接、挂载点或特殊文件。")
        if auto and (member.uid != os.geteuid() or member.gid != os.getegid() or member.mode & 0o7000
                     or member.islnk() or (member.isfile() and (state / member.name).stat().st_nlink != 1)):
            raise ValueError("自动恢复仅支持套件账号独占且无硬链接的普通目录和文件。")
        return member

    with tempfile.NamedTemporaryFile(dir=directory) as output:
        with tarfile.open(fileobj=output, mode="w") as archive:
            for path in selected:
                archive.add(str(path), arcname=str(path.relative_to(state)), filter=safe_member)
        if auto and original_tree != recovery_tree(state, policy["paths"][0]):
            raise ValueError("升级快照生成时数据仍在变化，已停止升级。")
        output.flush()
        os.fsync(output.fileno())
        item = directory / (package + "-" + os.urandom(12).hex() + ".tar")
        os.link(output.name, item)
    record = {"package": package, "version": version, "file": item.name, "identity": identity(item)}
    if auto:
        record["root"] = policy["paths"][0]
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


def unpack_snapshot(source, target, recovery_root=None):
    # DSM Python versions differ in their tar extraction filters. Only materialize
    # regular files and directories inside an empty private staging directory.
    with tarfile.open(fileobj=source, mode="r:") as archive:
        files = {}
        permissions = {}
        for member in archive:
            path = Path(member.name)
            if not path.parts or path.is_absolute() or ".." in path.parts:
                raise ValueError("快照含越界路径。")
            destination = target / path
            if recovery_root:
                if (path.parts[0] != recovery_root or destination in permissions or member.islnk()
                        or member.uid != os.geteuid() or member.gid != os.getegid() or member.mode & 0o7000
                        or (destination.parent != target and destination.parent not in permissions)):
                    raise ValueError("快照不符合独占目录恢复约束。")
                permissions[destination] = member.mode & 0o777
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
        for destination, mode in reversed(permissions.items()):
            destination.chmod(mode)


def restore_snapshot(state, package, filename, recovery_root=None):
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
            unpack_snapshot(source, target, recovery_root)
            if identity(item) != record["identity"]:
                raise ValueError("恢复过程中快照发生变更。")
        except (OSError, ValueError, tarfile.TarError):
            shutil.rmtree(target)
            raise
    return target


def exchange_directories(first, second):
    """One filesystem operation or no change. Never use a pair of ordinary renames."""
    import ctypes

    libc = ctypes.CDLL(None, use_errno=True)
    if sys.platform.startswith("linux") and hasattr(libc, "renameat2"):
        # AT_FDCWD, RENAME_EXCHANGE
        result = libc.renameat2(-100, os.fsencode(first), -100, os.fsencode(second), 2)
    elif sys.platform == "darwin" and hasattr(libc, "renamex_np"):
        # RENAME_SWAP for local macOS drills.
        result = libc.renamex_np(os.fsencode(first), os.fsencode(second), 2)
    else:
        raise ValueError("系统不支持原子交换目录，无法启用自动恢复。")
    if result != 0:
        raise ValueError("文件系统拒绝交换目录，保留两个目录。")


def recovery_directory(state, name):
    directory = state / name
    if (not valid_name(name) or not identity(directory) or not directory.is_dir()
            or directory.stat().st_uid != os.geteuid() or directory.stat().st_dev != state.stat().st_dev):
        raise ValueError("自动恢复仅支持当前套件账号独占的顶层数据目录。")
    return directory


def recovery_tree(state, name):
    """Fingerprint the entire private tree, including nested writes that leave the parent mtime intact."""
    directory = recovery_directory(state, name)
    if sys.platform.startswith("linux"):
        # Path.is_mount() alone cannot identify a bind mount on the same filesystem.
        root = directory.resolve()
        for line in Path("/proc/self/mountinfo").read_bytes().splitlines():
            mount = Path(os.fsdecode(re.sub(rb"\\([0-7]{3})", lambda m: bytes([int(m[1], 8)]), line.split()[4])))
            if mount == root or root in mount.parents:
                raise ValueError("自动恢复目录内不能存在挂载点。")
    check_owned(directory)
    return [identity(directory), directory_signature(directory, private=True)]


def check_owned(path, entry=None):
    if entry is None:
        entry = path.stat()
    if (entry.st_uid != os.geteuid() or entry.st_gid != os.getegid() or entry.st_mode & 0o7000
            or (stat.S_ISREG(entry.st_mode) and entry.st_nlink != 1)
            or (sys.platform.startswith("linux") and os.listxattr(path, follow_symlinks=False))):
        raise ValueError("自动恢复需要同一套件账号的普通文件和目录，不能包含硬链接或扩展属性。")


def sync_directory(directory):
    fd = os.open(directory, os.O_RDONLY | os.O_DIRECTORY)
    try:
        os.fsync(fd)
    finally:
        os.close(fd)


def check_recovery_account(state):
    if os.geteuid() == 0 or state.stat().st_uid != os.geteuid():
        raise ValueError("自动恢复只能由拥有数据目录的非 root 套件账号执行。")


def check_recovery_target(state, name):
    check_recovery_account(state)
    directory = recovery_directory(state, name)
    if service_status() != 3:
        raise ValueError("自动恢复要求非 root 套件账号，且升级前服务已停止。")
    managed = managed_directory(state)
    if not os.access(state, os.W_OK | os.X_OK) or directory.stat().st_dev != managed.stat().st_dev:
        raise ValueError("自动恢复需要同卷且可写的数据目录。")
    with tempfile.TemporaryDirectory(dir=managed) as first, tempfile.TemporaryDirectory(dir=managed) as second:
        exchange_directories(first, second)


def save_first_start(state, package, version):
    item, _ = current_snapshot(state, package, version)
    record = snapshot_record(item, package)
    if not record or record.get("root") != POLICY["paths"][0] or not record.get("sha256"):
        raise ValueError("没有匹配的自动恢复快照。")
    attempt = dict(record, baseline=recovery_tree(state, record["root"]))
    with tempfile.NamedTemporaryFile(mode="w", dir=managed_directory(state)) as marker:
        json.dump(attempt, marker)
        marker.flush()
        os.fsync(marker.fileno())
        os.link(marker.name, state / FIRST_START)
    sync_directory(state)


def read_recovery_marker(marker, package, version):
    if not identity(marker) or not marker.is_file() or marker.stat().st_size > 4096:
        raise ValueError("自动恢复标记不可用。")
    record = json.loads(marker.read_text())
    if (not isinstance(record, dict) or record.get("package") != package or record.get("version") != version
            or record.get("root") != POLICY["paths"][0] or not record.get("sha256")
            or not re.fullmatch(re.escape(package) + r"-[a-f0-9]{24}\.tar", str(record.get("file")))):
        raise ValueError("自动恢复标记与当前修订不匹配。")
    return record


def switch_after_failure(state, package, version, attempt):
    record = {key: value for key, value in attempt.items() if key != "baseline"}
    if service_status() != 3:
        raise ValueError("服务仍在运行或状态不明，未切换数据。请先复核启动失败现场。")
    item, _ = current_snapshot(state, package, version)
    if snapshot_record(item, package) != record:
        raise ValueError("启动时快照凭据发生变化，保留现场。")
    name = record["root"]
    current = recovery_directory(state, name)
    before = recovery_tree(state, name)
    staged = restore_snapshot(state, package, item.name, recovery_root=name)
    replacement = recovery_directory(staged, name)
    restored = recovery_tree(staged, name)
    # Write the review record before the exchange. Both trees remain if power is lost.
    review = state / REVIEW
    evidence = dict(attempt, staging=staged.name, previousDirectory=before[0][:2])
    with tempfile.NamedTemporaryFile(mode="w", dir=staged) as marker:
        json.dump(evidence, marker)
        marker.flush()
        os.fsync(marker.fileno())
        if read_recovery_marker(review, package, version) != attempt:
            raise ValueError("恢复任务已改变，请检查现场。")
        os.link(marker.name, staged / REVIEW)
        os.replace(staged / REVIEW, review)
    sync_directory(state)
    if (recovery_tree(staged, name) != restored or recovery_tree(state, name) != before
            or snapshot_record(item, package) != record or read_recovery_marker(review, package, version) != evidence
            or service_status() != 3 or identity(current) != before[0] or identity(replacement) != restored[0]):
        raise ValueError("服务、数据目录或快照已变化，取消切换并保留现场。")
    exchange_directories(current, replacement)
    sync_directory(staged)
    sync_directory(state)
    print(f"已恢复升级前数据，失败时的数据在 {replacement}。请核对版本与数据，复核后才能再次启动。", file=sys.stderr)


def acknowledge_recovery(state, package, version, filename):
    marker = state / REVIEW
    record = read_recovery_marker(marker, package, version)
    if not filename or record.get("file") != filename or service_status() != 3 or os.path.lexists(state / FIRST_START):
        raise ValueError("请确认服务已停止并核对待复核的快照文件名。")
    # Acknowledgement never makes a failed acceptance eligible for cleanup.
    pending = state / PENDING
    if os.path.lexists(pending):
        if not identity(pending) or not pending.is_file() or pending.read_text() != package + "/" + version:
            raise ValueError("待清理标记已变化，请检查现场。")
        pending.unlink()
    destination = managed_directory(state) / (filename + ".reviewed")
    if os.path.lexists(destination):
        if destination.is_symlink() or not destination.samefile(marker):
            raise ValueError("已存在其他复核记录。")
    else:
        os.link(marker, destination, follow_symlinks=False)
    sync_directory(destination.parent)
    marker.unlink()
    sync_directory(state)


def guarded_start(state, package, version, cleanup, arguments):
    """Reserve the first attempt before starting. An interrupted attempt requires review."""
    if not arguments or arguments[0] != "start":
        raise ValueError("启动参数不正确。")
    marker = state / FIRST_START
    review = state / REVIEW
    if os.path.lexists(review):
        raise ValueError("上次升级启动失败或中断，请复核后执行 sspks-restore --acknowledge。")
    record = None
    if os.path.lexists(marker):
        record = read_recovery_marker(marker, package, version)
        item, _ = current_snapshot(state, package, version)
        snapshot = snapshot_record(item, package)
        if not snapshot or record != dict(snapshot, baseline=record.get("baseline")) or service_status() != 3:
            raise ValueError("快照凭据变化或服务未停止，取消升级后首次启动。")
        marker.rename(review)
        sync_directory(state)
        if recovery_tree(state, record["root"]) != record.get("baseline"):
            raise ValueError("升级后首次启动前数据已经改变，保留现场等待复核。")
    service = Path(__file__).parent / "sspks-original-start-stop-status"
    mask = os.umask(ORIGINAL_MASK if ORIGINAL_MASK is not None else 0o077)
    try:
        code = subprocess.call([str(service), *arguments])
    finally:
        os.umask(mask)
    try:
        if code != 0:
            raise ValueError("套件启动脚本失败。")
        wait_for_service(version)
    except ValueError:
        if record:
            switch_after_failure(state, package, version, record)
        if code > 0:
            sys.exit(code)
        raise
    if record:
        if read_recovery_marker(review, package, version) != record:
            raise ValueError("启动期间复核标记已变化，保留副本。")
        review.unlink()
        sync_directory(state)
    lifecycle(state, package, version, cleanup, "check", checked=True)


def recovery_action(state, package, version, cleanup, action, args):
    import fcntl

    check_recovery_account(state)
    # Refuse a simultaneous review or launch until the first script finishes.
    fd = os.open(state, os.O_RDONLY | os.O_DIRECTORY)
    try:
        fcntl.flock(fd, fcntl.LOCK_EX | fcntl.LOCK_NB)
        if action == "guarded-start":
            guarded_start(state, package, version, cleanup, args)
        else:
            acknowledge_recovery(state, package, version, args[1])
    finally:
        os.close(fd)


def helper_source(policy, cleanup, contract=None):
    rules = policy.get("rules") or {}
    protection = "NONE"
    if policy["paths"] or rules.get("scriptBackup") or rules.get("database"):
        protection = "RETAIN" if cleanup is False else "CLEANUP"
    database = rules.get("database")
    module = Path(__file__).with_name("sspks_database.py").read_text() if database else ""
    body = Path(__file__).read_text().replace(
        "from sspks.upgrade.sspks_database import Database, database_errors, validate_database", module, 1)
    protocol = Path(__file__).with_name("sspks_upgrade_protocol.py").read_text() if contract else ""
    body = body.replace("from sspks.upgrade.sspks_upgrade_protocol import NativeUpgrade", protocol, 1)
    body = body.replace("DELIVERY = None", "DELIVERY = " + repr(contract), 1)
    body = body.replace("POLICY = None", "POLICY = " + repr(policy), 1)
    if database:
        if database["engine"] == "SQLITE":
            body += "\n# SSPKS-SQLITE-V1"
        body += "\n# SSPKS-DATABASE-V1"
    return body + "\n# SSPKS-ACCEPTANCE-V1 " + protection + "\n"


def hook_prefix(package, version, cleanup):
    command = f'"$here/sspks-upgrade" {package} {version} {int(cleanup is not False)} '
    prologue = '#!/bin/sh\nset -e\nhere=$(CDPATH= cd "$(dirname "$0")" && pwd)\n'
    return prologue, command


def install_script(package, version, cleanup, hook, has_original):
    prologue, command = hook_prefix(package, version, cleanup)
    call = '"$here/sspks-original-' + hook + '" "$@"\n' if has_original else ""
    managed = command + hook + "\n"
    return prologue + (managed + call if hook == "preinst" else call + managed)


def install_hooks(metadata, cleanup, policy=None, contract=None):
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
    database = rules.get("database")
    helper.write_text(helper_source(policy, cleanup, contract))
    helper.chmod(0o755)
    hooks = ["preupgrade", "postupgrade", "start-stop-status"]
    config = rules.get("lifecycle") or {}
    if rules.get("checkPorts") or rules.get("conflictPackages") or config.get("minimumFreeMiB"):
        hooks.append("preinst")
    if config.get("persistentPaths"):
        hooks.append("postinst")
    if config.get("protectUninstall"):
        hooks.append("preuninst")
    prologue, command = hook_prefix(package, version, cleanup)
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
        if hook in ("preinst", "postinst"):
            body = install_script(package, version, cleanup, hook, original.exists())
        elif hook in ("preupgrade", "preuninst"):
            body += command + hook + "\n" + call
            if hook == "preupgrade" and rules.get("scriptBackup") and cleanup is not False:
                body += command + 'capture || :\n'
        elif hook == "postupgrade":
            body += call + command + hook + "\n"
        else:
            if config.get("restoreOnStartFailure"):
                body += 'if [ "$1" = start ]; then\n    exec ' + command + 'guarded-start "$@"\nfi\n'
            body += call
            if config.get("verifyStop"):
                body += 'if [ "$1" = stop ]; then\n    ' + command + 'stopped\nfi\n'
            if (config.get("verifyStart") or database) and not config.get("restoreOnStartFailure"):
                body += 'if [ "$1" = start ]; then\n    ' + command + 'check\nfi\n'
            elif not config.get("verifyStart") and cleanup is not False:
                body += 'if [ "$1" = start ] && [ -f "$' + '{SYNOPKG_PKGVAR:?}/' + PENDING + '" ]; then\n'
                body += "    " + command + 'check || :\nfi\n'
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
    return file_identity(item.stat())


def file_identity(info):
    return [info.st_dev, info.st_ino, info.st_size, info.st_mtime_ns, info.st_ctime_ns]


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
        names = set()
        for member in archive:
            path = Path(member.name)
            if path.is_absolute() or ".." in path.parts or not (member.isfile() or member.isdir()):
                raise ValueError("升级归档包含异常路径或链接，请核对归档。")
            if path.parts:
                names.add(path.parts[0])
        return names


def script_candidate(state, spec):
    if spec.get("archive"):
        item = state / spec["archive"]
        if identity(item) is None or not item.is_file() or item.stat().st_nlink != 1:
            raise ValueError("归档副本不存在或路径无效。")
        names = read_archive_entries(item)
    else:
        item = read_pointer(state, spec)
        if identity(item) is None or not item.is_dir():
            raise ValueError("目录副本不存在或路径无效。")
        names = {child.name for child in item.iterdir()}
    required = set(spec["requiredEntries"])
    if not required <= names:
        raise ValueError("升级备份缺少必需文件，已保留。请核对原升级脚本和备份规则。")
    if not names <= required.union(spec.get("optionalEntries") or []):
        raise ValueError("升级备份含未声明的文件，已保留。请核对备份清单，暂勿删除。")
    return item


def directory_signature(folder, private=False, *, audit=None):
    """Keep the existing depth-first fingerprint format, reusing one lstat per entry."""
    started = time.monotonic()
    digest = hashlib.sha256()
    entries = regular = size = 0

    def fail(error):
        raise error

    for root, dirs, files in os.walk(folder, onerror=fail):
        parent = os.stat(root, follow_symlinks=False)
        if not stat.S_ISDIR(parent.st_mode):
            raise ValueError("目录副本已变化，保留副本。")
        prefix = os.path.relpath(root, folder)
        dirs.sort()
        for is_directory, names in ((True, dirs), (False, sorted(files))):
            for name in names:
                path = os.path.join(root, name)
                info = os.stat(path, follow_symlinks=False)
                # Match POSIX mount checks without repeating stat for each child and parent.
                if (info.st_dev != parent.st_dev or info.st_ino == parent.st_ino
                        or (is_directory and not stat.S_ISDIR(info.st_mode))
                        or (not is_directory and (not stat.S_ISREG(info.st_mode) or info.st_nlink != 1))):
                    raise ValueError("目录副本含有链接、挂载点或特殊文件，保留副本。")
                if private:
                    check_owned(path, info)
                relative = name if prefix == "." else os.path.join(prefix, name)
                digest.update(json.dumps([relative, file_identity(info)]).encode())
                entries += 1
                if not is_directory:
                    regular += 1
                    size += info.st_size
    if audit:
        elapsed = round((time.monotonic() - started) * 1000)
        upgrade_log(*audit, f"entries={entries} files={regular} bytes={size} elapsed_ms={elapsed}")
    return digest.hexdigest()


def script_record(state, version):
    return managed_directory(state) / ("script-" + version + ".json")


def delivery_file(path):
    if (identity(path) is None or not path.is_file() or path.stat().st_nlink != 1
            or path.stat().st_size > 1024 * 1024):
        raise ValueError("升级配置或验收文件无效，请核对文件类型、大小及权限。")
    return path.read_bytes()


def delivery_json(path):
    try:
        value = json.loads(delivery_file(path))
        if isinstance(value, dict):
            return value
    except (UnicodeError, json.JSONDecodeError):
        pass
    raise ValueError("升级配置或验收记录损坏，请检查应用的升级日志。")


def delivery_contents(folder):
    # The application moves prior receipts into its new configuration backup.
    expected = DELIVERY["protection"]
    return {key: hashlib.sha256(delivery_file(folder / key)).hexdigest()
            for key in (expected["requiredEntries"] + expected["optionalEntries"])
            if key in expected["requiredEntries"] or os.path.lexists(folder / key)}


def verify_delivery(state, item, data):
    if not data.get("contents") or data["contents"] != delivery_contents(item):
        raise ValueError("升级备份与升级前的文件不同，请核对配置及历史验收记录。")
    expected = DELIVERY["protection"]
    protocol = NativeUpgrade(expected)
    config = state / protocol.config
    if any(hashlib.sha256(delivery_file(state / key)).hexdigest() != data["contents"][key]
           for key in expected["requiredEntries"]):
        raise ValueError("当前服务配置已变化，已保留备份。请确认服务端口和数据库连接配置。")
    result = delivery_json(state / expected["result"])
    guard = delivery_json(state / expected["pointer"])
    if not protocol.accepts(result, DELIVERY, guard.get(protocol.previous_digest)):
        raise ValueError("数据库验收记录未通过或与当前版本不符。请检查迁移日志，暂勿删除备份。")
    port = delivery_json(config).get(protocol.port)
    if not valid_port(port) or port <= 1024:
        raise ValueError("服务端口无效，请核对服务配置。")
    connection = http.client.HTTPConnection("127.0.0.1", port, timeout=3)
    try:
        connection.request("GET", expected["health"])
        response = connection.getresponse()
        if response.status == 200:
            value = json.loads(response.read(65536))
            if isinstance(value, dict) and all(value.get(k) == v for k, v in expected["response"].items()):
                return
    except (OSError, ValueError, http.client.HTTPException):
        pass
    finally:
        connection.close()
    raise ValueError("应用健康检查未通过，已保留备份。请检查服务日志和数据库连接。")


def check_script_retry(state, version, spec):
    # A historical pointer may predate this attempt. Once the original script
    # publishes a new one, preserve both the pre-capture and captured records.
    pointer = state / spec["pointer"]
    if not os.path.lexists(pointer):
        return
    record = script_record(state, version)
    if os.path.lexists(record):
        previous = delivery_json(record)
        current = identity(pointer)
        if "identity" in previous or current is None or previous.get("pointer") != current:
            raise ValueError("已有待验收的升级副本，请先核对升级日志和备份标记。")


def track_script(state, version, spec, before):
    # Only a new snapshot reported by the original preupgrade hook can be retired.
    record = script_record(state, version)
    if before:
        if spec.get("archive"):
            previous = {"archiveExisted": os.path.lexists(state / spec["archive"])}
        else:
            parent = backup_parent(state, spec)
            existing = {}
            if parent.is_dir():
                for entry in parent.iterdir():
                    info = entry.lstat()
                    existing[entry.name] = [info.st_dev, info.st_ino]
            previous = {"existing": existing, "pointer": identity(state / spec["pointer"])}
            if DELIVERY:
                previous["contents"] = delivery_contents(state)
        if record.is_file() or record.is_symlink():
            record.unlink()
        data = previous
    else:
        if record.is_symlink() or not record.is_file() or record.stat().st_size > 1024 * 1024:
            raise ValueError("缺少升级前的备份清单。请检查升级日志，暂勿删除备份。")
        previous = json.loads(record.read_text())
        item = script_candidate(state, spec)
        data = {"item": item.name, "identity": identity(item)}
        if spec.get("archive"):
            if previous.get("archiveExisted") is not False:
                return
        else:
            data["pointer"] = identity(state / spec["pointer"])
            existing = previous["existing"]
            if (not isinstance(existing, dict) or previous["pointer"] == data["pointer"]
                    or item.name in existing or data["identity"][:2] in existing.values()):
                return
            if DELIVERY:
                if (previous.get("contents") != delivery_contents(item)
                        or os.path.lexists(state / DELIVERY["protection"]["result"])):
                    raise ValueError("未确认本次升级的完整配置备份。请检查历史验收记录，暂勿删除。")
                data["contents"] = previous["contents"]
            data["entries"] = directory_signature(item, audit=(state, version, "capture-scan"))
        record.unlink()
    with record.open("x") as output:
        json.dump(data, output)


def retire_script(state, version, spec):
    record = script_record(state, version)
    if record.is_symlink() or not record.is_file() or record.stat().st_size > 65536:
        return False
    data = json.loads(record.read_text())
    if not isinstance(data, dict) or not data.get("identity"):
        # Explain a refused capture without ever adopting a path at cleanup time.
        script_candidate(state, spec)
        return False
    item = script_candidate(state, spec)
    if data["item"] != item.name or data["identity"] != identity(item):
        raise ValueError("升级副本已变化，保留副本。")
    if spec.get("archive"):
        item.unlink()
    else:
        pointer = state / spec["pointer"]
        if DELIVERY:
            verify_delivery(state, item, data)
        if data["pointer"] != identity(pointer) or not shutil.rmtree.avoids_symlink_attacks:
            raise ValueError("无法安全清理目录副本。")
        current = directory_signature(item, audit=(state, version, "check-scan"))
        if data.get("entries") != current or data["identity"] != identity(item):
            raise ValueError("目录副本内容已变化，保留副本。")
        shutil.rmtree(item)
        pointer.unlink()
    record.unlink()
    return True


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
    raise ValueError("服务尚未就绪，已保留升级备份。请检查服务日志和监听端口。")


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


def upgrade_log(state, version, phase, event):
    """Keep routine events out of DSM's user-facing temporary log."""
    try:
        path = managed_directory(state) / "upgrade.log"
        flags = os.O_WRONLY | os.O_CREAT | os.O_APPEND | os.O_NOFOLLOW | os.O_NONBLOCK
        with os.fdopen(os.open(path, flags, 0o600), "ab") as output:
            info = os.fstat(output.fileno())
            if (not stat.S_ISREG(info.st_mode) or info.st_nlink != 1
                    or info.st_uid != os.geteuid() or info.st_mode & 0o077):
                return
            if info.st_size >= 65536:
                output.truncate(0)
            stamp = time.strftime("%Y-%m-%dT%H:%M:%SZ", time.gmtime())
            output.write(f"{stamp} {version} {phase} {event}\n".encode())
    except (OSError, ValueError):
        # Logging is best-effort, and can never determine whether a backup is deleted.
        pass


def lifecycle(state, package, version, cleanup, action, approval=None, *, checked=False):
    rules = POLICY.get("rules") or {}
    config = rules.get("lifecycle") or {}
    spec = rules.get("scriptBackup")
    database = rules.get("database")
    db = Database(state, package, version, database) if database and action in ("preupgrade", "check") else None
    pending = state / PENDING
    auto = config.get("restoreOnStartFailure")
    if action in ("preupgrade", "check") and (os.path.lexists(state / REVIEW) or os.path.lexists(state / FIRST_START)):
        raise ValueError("已有未完成的首次启动或恢复复核，保留副本。")
    if action in ("preinst", "postinst", "preuninst") and os.environ.get("SYNOPKG_PKG_STATUS") == "UPGRADE":
        return
    if action in ("preinst", "preupgrade"):
        preflight(state, rules, action == "preupgrade")
    if action == "preupgrade":
        directory_backup = spec and spec.get("pointer")
        if (acceptance_owner(state, package, version) or directory_backup) and os.path.lexists(pending):
            raise ValueError("已有待验收的升级副本。")
        if directory_backup:
            check_script_retry(state, version, spec)
        # DSM 不一定先调用本版的 stop。拒绝给仍有写入者的目录做离线快照。
        if config.get("verifyStop") and (POLICY["paths"] or db):
            wait_for_service(version, stopping=True)
        if auto:
            check_recovery_target(state, POLICY["paths"][0])
        if db:
            with database_errors():
                db.backup()
        if pending.is_file() or pending.is_symlink():
            pending.unlink()
        if POLICY["paths"]:
            filename = managed_snapshot(state, package, POLICY, version)
            if cleanup or auto:
                receipt = managed_directory(state) / "current"
                if receipt.is_file() or receipt.is_symlink():
                    receipt.unlink()
                with receipt.open("x") as output:
                    output.write(filename)
        if cleanup and spec:
            track_script(state, version, spec, True)
        upgrade_log(state, version, action, "已登记升级前状态")
    elif action == "postinst" or (action == "preuninst" and config.get("protectUninstall")):
        persistent_directories(state, config, action)
    elif action == "capture" and cleanup and spec:
        track_script(state, version, spec, False)
        upgrade_log(state, version, action, "已检查原脚本生成的备份")
    elif action == "postupgrade":
        persistent_directories(state, config, action)
        if auto:
            save_first_start(state, package, version)
        if cleanup or database:
            with pending.open("x") as marker:
                marker.write(package + "/" + version)
        upgrade_log(state, version, action, "等待启动验证" if cleanup else "按策略保留升级备份")
    elif action == "stopped" and config.get("verifyStop"):
        wait_for_service(version, stopping=True)
    elif action == "check":
        upgrading = (pending.is_file() and not pending.is_symlink()
                     and pending.read_text() == package + "/" + version)
        if db and os.path.lexists(pending) and not upgrading:
            raise ValueError("数据库升级标记不匹配，保留副本。")
        can_retire = cleanup and upgrading
        owner = acceptance_owner(state, package, version) if can_retire or approval else None
        if approval is not None and (not can_retire or not owner or owner != approval):
            raise ValueError("测试机验收任务不匹配，保留副本。")
        if not checked and (db or can_retire or config.get("verifyStart")):
            wait_for_service(version)
        if db:
            with database_errors():
                verified = db.check(upgrading)
            if upgrading and not cleanup:
                pending.unlink()
        if not can_retire or (owner is not None and approval is None):
            return
        persistent_directories(state, config, action)
        if POLICY["paths"]:
            snapshot_paths(state, POLICY["paths"])
            current_snapshot(state, package, version)
        if spec and not retire_script(state, version, spec):
            raise ValueError("无法确认备份由本次升级创建，已保留。请检查升级日志和备份清单。")
        if POLICY["paths"]:
            retire_snapshot(state, package, version)
        if db:
            with database_errors():
                db.retire(verified)
        pending.unlink()
        if approval:
            (state / HOLD).unlink()
        upgrade_log(state, version, action, "启动验证通过，已完成本次升级清理")


if __name__ == "__main__":
    ORIGINAL_MASK = os.umask(0o077)
    try:
        name, revision, enabled, phase, *args = sys.argv[1:]
        root = os.environ.get("SYNOPKG_PKGVAR") or ("/var/packages/" + name + "/var")
        config = (POLICY.get("rules") or {}).get("lifecycle") or {}
        if phase in ("verify-database", "backup-database") or (phase == "restore" and args[:1] == ["--database"]):
            spec = (POLICY.get("rules") or {}).get("database")
            if not spec:
                sys.exit(3)
            with database_errors():
                db = Database(Path(root), name, revision, spec)
                if phase == "verify-database" and args in ([], ["--upgrade"]):
                    db.check(bool(args))
                elif not config.get("allowRestore"):
                    raise ValueError("当前组包修订未授权数据库隔离恢复。")
                elif phase == "backup-database" and not args:
                    print(db.backup(detached=True))
                elif phase == "restore" and len(args) == 2:
                    print(db.restore(args[1]))
                else:
                    raise ValueError("数据库操作参数无效。")
        elif config.get("restoreOnStartFailure") and (phase == "guarded-start" or
                (phase == "restore" and len(args) == 2 and args[0] == "--acknowledge")):
            recovery_action(Path(root), name, revision, enabled == "1", phase, args)
        elif phase == "restore":
            if not config.get("allowRestore") or not POLICY["paths"] or len(args) != 1:
                raise ValueError("请启用隔离恢复并指定单个快照文件名。")
            print(restore_snapshot(Path(root), name, args[0]))
        elif phase == "accept":
            if len(args) != 1:
                raise ValueError("缺少设备验收任务编号。")
            lifecycle(Path(root), name, revision, enabled == "1", "check", args[0])
        else:
            lifecycle(Path(root), name, revision, enabled == "1", phase)
    except (OSError, ValueError, KeyError, TypeError, tarfile.TarError) as error:
        message = str(error) if type(error) is ValueError else "SSPKS 升级备份检查失败，请检查空间和目录权限。"
        upgrade_log(Path(root), revision, phase, message)
        if phase != "capture" and os.environ.get("SYNOPKG_TEMP_LOGFILE"):
            Path(os.environ["SYNOPKG_TEMP_LOGFILE"]).write_text(message + "\n")
        sys.exit(message)
