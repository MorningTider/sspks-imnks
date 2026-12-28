"""Offline simulation of file backups. No project code, real service or migration runs here."""
import importlib.util
import io
import json
from pathlib import Path
import re
import tarfile
import tempfile

from sspks.upgrade import sspks_upgrade as upgrade


def require(ok, message):
    if not ok:
        raise ValueError("升级副本演练失败，" + message)


def verify_hooks(metadata, policy, cleanup, contract):
    scripts = metadata / "scripts"
    helper = scripts / "sspks-upgrade"
    expected = upgrade.helper_source(policy, cleanup, contract).encode()
    require(not helper.is_symlink() and helper.is_file() and helper.stat().st_mode & 0o100
            and helper.read_bytes() == expected,
            "生成的升级脚本与生效策略不一致。")
    compile(expected, helper.name, "exec")
    info = {key: value for key, _, value in re.findall(
        r"""(?m)^[ \t]*(package|version)[ \t]*=[ \t]*(["'])(.*?)\2[ \t]*$""", (metadata / "INFO").read_text())}
    package, version = info.get("package"), info.get("version")
    require(upgrade.valid_name(package) and upgrade.valid_name(version, upgrade.VERSION), "套件名称或版本无效。")
    command = f'"$here/sspks-upgrade" {package} {version} {int(cleanup is not False)} '
    rules = policy.get("rules") or {}
    config = rules.get("lifecycle") or {}

    def position(body, action):
        call = re.search(r"(?m)^[ \t]*(?:exec )?" + re.escape(command + action) + r"(?: |$)", body)
        require(call, "升级入口与清理策略不一致。")
        return call.start()

    for hook in ("preupgrade", "postupgrade", "start-stop-status"):
        script = scripts / hook
        require(not script.is_symlink() and script.is_file() and script.stat().st_mode & 0o100, "缺少可执行的升级入口。")
        body = script.read_text()
        if hook == "start-stop-status":
            if cleanup is not False or config.get("verifyStart") or rules.get("database"):
                position(body, "guarded-start" if config.get("restoreOnStartFailure") else "check")
            continue
        start = position(body, hook)
        if hook == "preupgrade" and rules.get("scriptBackup") and cleanup is not False:
            original = body.find('\n"$here/sspks-original-preupgrade" "$@"\n')
            require(start < original < position(body, "capture"), "副本登记顺序有误。")
    return package, version


def simulation(policy):
    # Load only the trusted worker module, with private globals for each concurrent build.
    hooks = importlib.util.module_from_spec(upgrade.__spec__)
    upgrade.__spec__.loader.exec_module(hooks)
    hooks.POLICY = policy
    # DSM host checks, service launches and database side effects are outside this file exercise.
    hooks.preflight = lambda state, rules, upgrading: None
    hooks.service_status = lambda: 3
    hooks.check_recovery_target = hooks.recovery_directory
    hooks.Database = lambda *args: None
    return hooks


def seed(state, policy):
    rules = policy.get("rules") or {}
    config = rules.get("lifecycle") or {}
    upgrade.persistent_directories(state, config, "postinst")
    files = set()
    for pattern in policy["paths"] + rules.get("optionalPaths", []):
        target = state / pattern.replace("*", "example")
        if "*" not in pattern:
            target /= ".sample"
        target.parent.mkdir(parents=True, exist_ok=True)
        files.add(target)
    expected = {path.relative_to(state).as_posix() for path in files}
    spec = rules.get("scriptBackup") or {}
    for name in spec.get("requiredEntries", []):
        target = state / name
        files.add(target / ".sample" if target.is_dir() else target)
    history = upgrade.managed_directory(state) / "unmanaged.tar"
    files.add(history)
    for file in files:
        file.write_bytes(b"original")
    return files, expected


def script_copy(state, spec, unknown=False):
    names = spec["requiredEntries"] + (spec.get("optionalEntries") or [])
    if unknown:
        names.append(".unexpected")
    if spec.get("archive"):
        item = state / spec["archive"]
        with tarfile.open(item, "w") as archive:
            for name in names:
                member = tarfile.TarInfo(name)
                member.size = 4
                archive.addfile(member, io.BytesIO(b"copy"))
        return item
    parent = upgrade.backup_parent(state, spec)
    parent.mkdir(exist_ok=True)
    item = Path(tempfile.mkdtemp(prefix="copy-", dir=parent))
    for name in names:
        (item / name).write_bytes(b"copy")
    value = str(item.relative_to(state))
    if spec.get("pointerField"):
        for key in reversed(spec["pointerField"].split(".")):
            value = {key: value}
        value = json.dumps(value)
    (state / spec["pointer"]).write_text(value)
    return item


class NotReady(ValueError):
    pass


def unavailable(version):
    raise NotReady()


def contents(paths):
    return {file: file.read_bytes() for path in paths
            for file in (path.rglob("*") if path.is_dir() else [path]) if file.is_file()}


def exercise(hooks, state, package, version, cleanup, scenario):
    policy = hooks.POLICY
    spec = (policy.get("rules") or {}).get("scriptBackup")
    originals, expected = seed(state, policy)

    def phase(action):
        hooks.lifecycle(state, package, version, cleanup, action)

    existing = script_copy(state, spec) if scenario == "existing" else None
    config = (policy.get("rules") or {}).get("lifecycle") or {}
    if config.get("verifyStop") and policy["paths"]:
        stopped = hooks.wait_for_service
        def reject_running(version, stopping=False):
            require(stopping, "升级前未要求验证停止写入。")
            raise NotReady()
        hooks.wait_for_service = reject_running
        try:
            phase("preupgrade")
        except NotReady:
            require(not list((state / upgrade.MANAGED).glob(package + "-*.tar")), "停写验证失败后仍生成了快照。")
        else:
            raise ValueError("应用仍在运行时没有拦截快照。")
        finally:
            hooks.wait_for_service = stopped
    phase("preupgrade")
    copies = []
    if policy["paths"]:
        archives = list((state / upgrade.MANAGED).glob(package + "-*.tar"))
        require(len(archives) == 1, "缺少受管快照。")
        snapshot = archives[0]
        if config.get("allowRestore"):
            restored = hooks.restore_snapshot(state, package, snapshot.name)
            require(all((restored / name).read_bytes() == (state / name).read_bytes()
                        for name in expected), "隔离恢复后样本内容不一致。")
        with tarfile.open(snapshot) as archive:
            require(expected.issubset(archive.getnames()), "快照未覆盖声明的备份路径。")
        copies.extend([snapshot, snapshot.with_suffix(".json")])
    if spec:
        if existing and spec.get("pointer"):
            # A freshly written pointer is not proof that the referenced directory is new.
            pointer = state / spec["pointer"]
            pointer.write_text(" " + pointer.read_text())
            item = existing
        else:
            item = script_copy(state, spec, scenario == "unknown")
        copies.append(item)
        if spec.get("pointer"):
            copies.append(state / spec["pointer"])
        if cleanup:
            try:
                phase("capture")
            except ValueError:
                # The generated wrapper keeps the copy on capture failure.
                if scenario not in ("unknown", "existing"):
                    raise
        if scenario == "missing":
            hooks.script_record(state, version).unlink()
    phase("postupgrade")
    marker = state / upgrade.FIRST_START
    if marker.exists():
        # Simulate the guarded service start without invoking its command or exchanging live trees.
        hooks.read_recovery_marker(marker, package, version)
        marker.unlink()
    if cleanup:
        before = contents(copies)
        hooks.wait_for_service = unavailable
        try:
            phase("check")
        except NotReady:
            require(before and before == contents(copies), "服务未就绪时改动了副本。")
        else:
            raise ValueError("升级副本演练失败，未执行服务就绪检查。")
    if scenario == "changed":
        target = item if spec else snapshot
        if target.is_dir():
            target /= spec["requiredEntries"][0]
        with target.open("ab") as output:
            output.write(b"changed")
    before = contents(copies)
    hooks.wait_for_service = lambda version: None
    try:
        phase("check")
    except ValueError:
        if scenario == "normal":
            raise
    if scenario == "normal" and cleanup:
        require(not any(path.exists() for path in copies + [state / upgrade.PENDING]), "确认成功后副本仍有残留。")
    else:
        require(before and before == contents(copies), "误删或改动了需要保留的副本。")
        if cleanup:
            require((state / upgrade.PENDING).is_file(), "保护副本时误清除了待检查标记。")
    require(all(path.is_file() and path.read_bytes() == b"original" for path in originals), "改动了原始数据或历史副本。")


def run_rehearsal(metadata, policy, cleanup, contract=None):
    """Check generated hooks and simulate their effective file policy entirely in scratch storage."""
    if policy is None and cleanup is None:
        return
    upgrade.validate_policy(policy)
    try:
        package, version = verify_hooks(metadata, policy, cleanup, contract)
        spec = (policy.get("rules") or {}).get("scriptBackup")
        if not (policy["paths"] or spec):
            return
        scenarios = ["normal"]
        if cleanup is not False:
            scenarios.append("changed")
            if spec:
                scenarios.extend(["unknown", "missing", "existing"])
        for scenario in scenarios:
            with tempfile.TemporaryDirectory() as directory:
                exercise(simulation(policy), Path(directory), package, version, cleanup is not False, scenario)
    except (OSError, SyntaxError, tarfile.TarError) as error:
        raise ValueError("升级副本演练失败，请检查生成的脚本和临时文件。") from error
