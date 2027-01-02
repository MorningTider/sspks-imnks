"""Prepare trusted upgrade evidence from the final payload and published SPKs."""
from __future__ import annotations

from contextlib import closing, contextmanager
import hashlib
import importlib.util
import json
import os
from pathlib import Path
import re
import shutil
import sqlite3
import subprocess
import sys
import tarfile
import tempfile
import zipfile
from types import SimpleNamespace
from typing import NamedTuple

from sspks.acceptance import sspks_app_probe
from sspks.config import registry
from sspks.upgrade.sspks_upgrade import install_script
from sspks.config.registry import CONTRACTS, EXTENSIONS, architecture, load_config
from sspks.runtime.sspks_core import INSTALL_DIR, record_build_output, require_active_attempt, run_build_command

ACCEPTANCE_FILES = (
    "runner.py",
    "sspks_accept_discovery.py",
    "sspks_accept_openapi.py",
    "sspks_accept_plan.py",
    "sspks_accept_runtime.py",
    "sspks_accept_sandbox.py",
    "sspks_accept_services.py",
)

# Images are selected only by the distribution profile bound to the reviewed contract.
MIGRATIONS = sspks_app_probe.CONFIGURATION["migrations"]
MAX_BYTES = 4 << 30
NEW_CANDIDATE = object()
INFO = re.compile(r"""(?m)^[ \t]*(package|version|arch|install_dep_packages)[ \t]*=[ \t]*(["'])([^"'\r\n]+)\2[ \t]*$""")


class UpgradeError(ValueError):
    """Only fixed descriptions are shown to operators."""


class MissingMigrationBaseline(UpgradeError):
    def __init__(self, previous, current):
        super().__init__(f"缺少同架构历史实包或迁移摘要不符。请保留 {previous} → {current} 条迁移的起点。")


def require(ok, message):
    if not ok:
        raise UpgradeError(message)


@contextmanager
def managed_attempt(bundle):
    """Pin the lease to this task and to its isolated verifier subprocesses."""
    with registry.lease_file(bundle):
        if bundle is None:
            yield
            return
        _, profiles = load_config()
        with sspks_app_probe.bind(profiles):
            yield


def _migrations():
    return sspks_app_probe.active_configuration()["migrations"]


def runtime(directory=INSTALL_DIR, *, installed=False):
    jar = directory / "platform.jar"
    if installed or jar.exists():
        with zipfile.ZipFile(jar) as archive:
            policy = directory / "sspks/config/architectures.json"
            require(policy.is_file() and not policy.is_symlink()
                    and archive.read("BOOT-INF/classes/architectures.json") == policy.read_bytes(),
                    "升级验收配置与服务版本不一致")
            require("BOOT-INF/classes/baseline.json" in archive.namelist(), "升级验收配置与服务版本不一致")
    tools = directory / "sspks/upgrade"
    contracts, profiles = load_config()
    require(profiles == sspks_app_probe.active_configuration(), "验收配置已修改，需要重新加载")
    require(all(rule["verifier"] in _migrations() for rule in contracts.values()), "未安装所需的升级验收器")
    for name in ("verify_schema_upgrade.py", "native_probe.py", "sspks_upgrade_protocol.py"):
        path = tools / name
        require(path.is_file() and not path.is_symlink(), "缺少升级验收脚本")
    for name in (*ACCEPTANCE_FILES, "sspks_app_probe.py", *sspks_app_probe.MODULES):
        path = directory / "sspks/acceptance" / name
        require(path.is_file() and not path.is_symlink(), "缺少应用升级验收脚本")
        if installed and name.endswith(".py"):
            compile(path.read_bytes(), name, "exec")
    return {package: dict(rule, package=package) for package, rule in contracts.items()}, tools / "verify_schema_upgrade.py"


def load_verifier(script, package=None):
    spec = importlib.util.spec_from_file_location("sspks_schema_verifier", script)
    module = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(module)
    if package:
        module.configure(package)
    return module


def data_root(environment):
    if data := os.environ.get("SPK_UPGRADE_DATA_ROOT"):
        return Path(data)
    if "SPK_UPGRADE_DATABASE" in os.environ:
        return Path(os.environ["SPK_UPGRADE_DATABASE"]).parent
    return Path(environment["SPK_BUILD_DEPENDENCY_ARCHIVES"]).parent


class Baseline(NamedTuple):
    path: Path
    version: str
    digest: str
    size: int
    arch: str


def overlaps(old, new):
    """Match the DSM targets of both packages, not just a shared CPU family."""
    before, after = set(old.lower().split()), set(new.lower().split())
    if not before or not after:
        raise UpgradeError("升级基线架构为空")
    if before & after or "noarch" in before | after:
        return True
    for family, generic in (("amd64", {"x86_64"}), ("arm64", {"armv8", "arm64", "aarch64"})):
        targets = set(registry.FAMILIES[family])
        if (before & generic and after & targets) or (after & generic and before & targets):
            return True
    return False


def baselines(root, package, version, arch, *, numeric=False):
    # No administrative session, write connection or production application database.
    db = Path(os.environ.get("SPK_UPGRADE_DATABASE", root / "platform.db")).resolve(strict=True)
    artifacts = Path(os.environ.get("SPK_UPGRADE_ARTIFACTS", root / "artifacts"))
    with closing(sqlite3.connect(db.as_uri() + "?mode=ro", uri=True)) as connection:
        rows = connection.execute(
            "SELECT id,version,sha256,size_bytes,arch FROM spk_artifacts "
            "WHERE package_id=? AND state='PUBLISHED' ORDER BY version", (package,)).fetchall()
    for identifier, previous, digest, size, targets in rows:
        if not overlaps(targets, arch):
            continue
        if numeric or package in sspks_app_probe.active_extensions():
            if version_key(previous) >= version:
                continue
        elif (not re.fullmatch(r"\d+(?:[.-]\d+)*", previous)
              or tuple(map(int, re.split("[.-]", previous))) >= version):
            continue
        require(re.fullmatch("[a-zA-Z0-9_-]{1,36}", identifier), "已发布基线标识无效")
        yield Baseline(artifacts / (identifier + ".spk"), previous, digest, size, targets)


def extract(path, destination, digest, size, *, expected=None, scripts=True):
    require(not path.is_symlink() and 0 < size <= MAX_BYTES, "升级基线文件无效")
    with path.open("rb") as stream:
        checksum = hashlib.sha256()
        while block := stream.read(1024 * 1024):
            require_active_attempt()
            checksum.update(block)
        actual = checksum.hexdigest()
        require((digest is NEW_CANDIDATE or actual == digest) and stream.tell() == size,
                "升级验收文件大小或摘要不匹配")
        stream.seek(0)
        with tarfile.open(fileobj=stream, mode="r:") as spk:
            payloads = [m for m in spk if m.name.removeprefix("./") == "package.tgz"]
            require(len(payloads) == 1 and payloads[0].isreg(), "升级基线的 package.tgz 无效")
            if expected is not None:
                require(identity(spk) == expected, "升级验收套件 ID、架构或版本与记录不一致")
                if scripts:
                    extract_scripts(spk, destination.parent / "scripts")
            with tarfile.open(fileobj=spk.extractfile(payloads[0]), mode="r|*") as payload:
                remaining = MAX_BYTES
                seen = set()
                for member in payload:
                    require_active_attempt()
                    name = Path(member.name)
                    remaining -= member.size
                    require(remaining >= 0 and len(seen) < 250000 and name not in seen
                            and not name.is_absolute() and ".." not in name.parts
                            and (member.isdir() or member.isreg() or member.issym()),
                            "升级基线中存在不安全或重复的文件")
                    seen.add(name)
                    payload.extract(member, destination, filter="data")
            # The private parent stays 0700. Only the temporary, read-only bind root
            # must also be traversable by the remapped non-root container user.
            require(destination.is_dir() and not destination.is_symlink(), "无效的隔离载荷目录")
            destination.chmod(0o755)
        return actual


def identity(spk):
    items = [m for m in spk if Path(m.name) == Path("INFO")]
    require(len(items) == 1 and items[0].isreg() and items[0].size <= 65536, "无法读取升级验收 INFO")
    fields = INFO.findall(spk.extractfile(items[0]).read().decode())
    values = {key: value for key, _, value in fields}
    require(len(fields) == len(values), "升级验收 INFO 含重复字段")
    return tuple(values.get(k) for k in ("package", "version", "arch"))


def extract_scripts(spk, scripts):
    # Flat lifecycle directory only. Never execute these files on the host.
    scripts.mkdir()
    scripts.chmod(0o755)
    budget = 8 << 20
    for item in spk:
        name = Path(item.name)
        if name.parent != Path("scripts"):
            continue
        budget -= item.size
        require(budget >= 0 and item.isreg() and re.fullmatch(r"[A-Za-z0-9_.-]{1,128}", name.name)
                and name.name != "..", "升级脚本目录包含不安全的文件")
        target = scripts / name.name
        with target.open("xb") as output:
            shutil.copyfileobj(spk.extractfile(item), output)
        target.chmod(0o755 if item.mode & 0o100 else 0o644)


def version_key(version):
    # Keep the same numeric ordering as SpkVersion.compare (1.2 == 1_2-0).
    require(version and re.fullmatch(r"[0-9]+(?:[._-][0-9]+)+", version), "无法比较升级验收版本")
    parts = list(map(int, re.split("[._-]", version)))
    while parts and parts[-1] == 0:
        parts.pop()
    return tuple(parts)


def cleanup_mode(root, package):
    if sspks_app_probe.active_extensions()[package].get("standalone"):
        return "0"
    helper = root / "scripts/sspks-upgrade"
    marker = re.search(rb"\n# SSPKS-ACCEPTANCE-V1 (CLEANUP|RETAIN)\n(?:# SSPKS-REHEARSAL-V1 [0-9a-f]{64}\n)?\Z",
                       helper.read_bytes() if helper.is_file() else b"")
    require(marker, "应用升级验收缺少备份保护策略，请核对组包修订")
    return "1" if marker[1] == b"CLEANUP" else "0"


def exercise_delivery(gate, target, previous, version, old_version, work, receipt):
    """Reuse the installed contract verifier on final bytes, including first-release replays."""
    root = target / "payload"
    scripts = target / "scripts"
    current = gate.package(root, delivery=True)
    require(current["meta"]["packageVersion"] == version, "版本清单不匹配")
    if old_version:
        prior = gate.package(previous / "payload")
        require(prior["meta"]["packageVersion"] == old_version, "迁移基线版本不匹配")
        gate.check_pair(prior, current)
        require(receipt or prior["fingerprint"] == current["fingerprint"], "结构变更缺少迁移证据")
    else:
        require(target == previous, "同版重放的载荷不一致")
        prior = current
    hooks = work / "hooks"
    hooks.mkdir()
    gate.stage_hooks(root, hooks)
    for name in ("preupgrade", "postupgrade"):
        original = scripts / ("sspks-original-" + name)
        delivered = original if original.exists() else scripts / name
        require(delivered.is_file() and not delivered.is_symlink()
                and gate.sha(delivered) == gate.sha(hooks / name), "随包脚本与源码不一致")
    check_install_scripts(scripts, hooks, gate, version=version)
    protected = None
    helper = scripts / "sspks-upgrade"
    if helper.is_file() and b"\n# SSPKS-ACCEPTANCE-V1 CLEANUP\n" in helper.read_bytes():
        require((scripts / "sspks-original-start-stop-status").is_file(), "缺少原服务入口")
        protected = scripts
    profile = gate.PROFILE
    gate.verify_image(profile["databaseImage"])
    gate.verify_image(profile["runnerImage"], platform=gate.PLATFORM)
    args = SimpleNamespace(stage=root, pg_image=profile["databaseImage"],
                           runner_image=profile["runnerImage"], protection_scripts=protected, delivery_scripts=scripts)
    return gate.run_pair(args, previous / "payload", prior, current, hooks=hooks, restart=True, restore=True)


def matches_arch(arch, platform):
    target = architecture(arch)
    return target is not None and platform == "linux/" + target


def verification_environment(environment):
    # Only the operator can supply the directory. Ignore any candidate-provided value.
    trusted = dict(environment)
    trusted.pop("SPK_ACCEPTANCE_CONFIG", None)
    trusted.pop(registry.MANAGED, None)
    trusted.pop(registry.MANAGED_DIGEST, None)
    source, digest = registry.managed_source()
    if source is not None:
        trusted[registry.MANAGED] = source
        if digest is not None:
            trusted[registry.MANAGED_DIGEST] = digest
    if location := os.getenv("SPK_ACCEPTANCE_CONFIG"):
        trusted["SPK_ACCEPTANCE_CONFIG"] = location
    return trusted


def prepare_finished_upgrade(artifact, environment, lock_fd):
    """Run mandatory build-time checks against the actual SPK before delivery."""
    try:
        with tarfile.open(artifact, "r:") as spk:
            package, version, arch = identity(spk)
        if sspks_app_probe.active_extensions().get(package, {}).get("phase") != "build":
            return
        platform = sspks_app_probe.active_extensions()[package].get("platform", "linux/amd64")
        require(matches_arch(arch, platform), "应用升级验收镜像与架构不匹配")
        candidates = baselines(data_root(environment), package, version_key(version), arch)
        latest = max(candidates, key=lambda row: version_key(row.version), default=None)
        with tempfile.TemporaryDirectory(dir=artifact.parent, prefix="application-upgrade-") as temporary:
            work = Path(temporary)
            target = work / "target"
            target.mkdir()
            digest = extract(artifact, target / "payload", NEW_CANDIDATE, artifact.stat().st_size,
                             expected=(package, version, arch))
            cleanup = cleanup_mode(target, package)
            if latest:
                previous = work / "previous"
                previous.mkdir()
                extract(latest.path, previous / "payload", latest.digest, latest.size,
                        expected=(package, latest.version, latest.arch))
                scope = f"跨版本升级 {latest.version} → {version}，旧包 SHA256 {latest.digest}"
            else:
                previous = target
                scope = f"无同架构已发布旧版，同版重放 {version}，未验证跨版本升级"
            stage_log = artifact.parent / "validate-spk.log"

            def report(message):
                data = (message + "\n").encode()
                record_build_output(data)
                with stage_log.open("ab") as log:
                    log.write(data)

            report(f"应用升级验收 · {package} · {scope}，目标 SHA256 {digest}")
            command = [sys.executable, "-IB", str(INSTALL_DIR / "sspks/acceptance/sspks_app_probe.py"),
                       "--package", package, "--version", version, "--cleanup", cleanup,
                       "--previous-version", latest.version if latest else version,
                       "--previous", str(previous / "payload"), "--previous-scripts", str(previous / "scripts"),
                       "--target", str(target / "payload"), "--target-scripts", str(target / "scripts")]
            run_build_command(command, verification_environment(environment), lock_fd, stage_log, timeout=940)
            report(f"应用升级验收通过 · {package} · 数据读写、重启与备份恢复")
            return "SSPKS_UPGRADE_CROSS" if latest else "SSPKS_UPGRADE_REPLAY"
    except UpgradeError:
        raise
    except subprocess.CalledProcessError as exc:
        raise UpgradeError("应用升级验收未通过，已阻止交付，请核对隔离演练检查点") from exc
    except (OSError, ValueError, TypeError, KeyError, sqlite3.Error, tarfile.TarError) as exc:
        raise UpgradeError("无法核对应用升级验收材料或已发布安装包") from exc


def write_json(path, value):
    data = (json.dumps(value, sort_keys=True, ensure_ascii=False, separators=(",", ":")) + "\n").encode()
    write_file(path, data)
    return hashlib.sha256(data).hexdigest()


def write_file(path, data):
    with tempfile.NamedTemporaryFile(dir=path.parent, delete=False) as tmp:
        tmp.write(data)
    os.chmod(tmp.name, 0o644)
    os.replace(tmp.name, path)


def bind_payload(payload, contract, gate, version, commit):
    meta_path = payload / contract["metadata"]
    inventory = payload / contract["inventory"]
    receipt = payload / contract["receipt"]
    require(all(not path.is_symlink() and path.resolve() == path for path in (meta_path, inventory, receipt)),
            "升级验收材料不能是链接")
    meta = json.loads(meta_path.read_bytes())
    require(meta["sourceCommit"] == commit and meta["packageVersion"] == version,
            "升级验收材料与构建提交或套件版本不匹配")
    # Discard source-provided receipts on the disposable staging copy, including stale hashes.
    receipt.unlink(missing_ok=True)
    meta.pop("schemaUpgradeAcceptanceSha256", None)
    files = gate.inventory(payload)
    meta["payloadInventorySha256"] = write_json(inventory, {"files": files})
    write_json(meta_path, meta)
    return meta


def verify(payload, contract, script, meta, roots, workspace, environment, lock_fd, *, check_delivery=False, protection_scripts=None, delivery_scripts=None):
    output = workspace / "report.json"
    profile = _migrations()[contract["verifier"]]
    command = [sys.executable, "-IB", str(script), "--stage", str(payload), "--package", contract["package"],
               "--package-version", meta["packageVersion"], "--source-commit", meta["sourceCommit"],
               "--pg-image", profile["databaseImage"], "--runner-image", profile["runnerImage"]]
    command.extend(["--check-delivery"] if check_delivery else ["--output", str(output)])
    if check_delivery and delivery_scripts is not None:
        command.extend(["--delivery-scripts", str(delivery_scripts)])
    if check_delivery and protection_scripts is not None:
        command.extend(["--protection-scripts", str(protection_scripts)])
    for root in roots.values():
        command.extend(["--previous-root", str(root)])
    phase = "演练随包升级脚本、配置备份及服务启动" if check_delivery else f"PostgreSQL {profile['postgresMajor']} 隔离升级"
    record_build_output(f"\n升级验收 · {phase} · {len(roots)} 组历史迁移\n".encode())
    try:
        run_build_command(command, verification_environment(environment), lock_fd, workspace / "check.log", timeout=1800)
    except subprocess.CalledProcessError as exc:
        if check_delivery:
            raise UpgradeError("升级演练未通过，请检查配置备份、数据库迁移和服务探测日志") from exc
        raise UpgradeError("隔离升级验收失败，请检查验收镜像、迁移重试和接口探测日志") from exc
    if check_delivery:
        return
    data = output.read_bytes()
    report = json.loads(data)
    require(report["kind"] == contract["kind"] and report["passed"] is True
            and all(report[key] == meta[key] for key in ("packageVersion", "sourceCommit",
                    "applicationMigrationSha256", "payloadInventorySha256"))
            and report["allowedPreviousMigrationSha256"] == sorted(roots)
            and isinstance(report.get("checks"), dict)
            and set(report["checks"]) == set(contract["checks"])
            and all(report["checks"][key] is True for key in contract["checks"])
            and all(json.dumps(report.get(key), sort_keys=True) == json.dumps(value, sort_keys=True)
                    for key, value in contract["requirements"].items()),
            "隔离验收报告与本次构建不匹配")
    write_file(payload / contract["receipt"], data)
    meta["schemaUpgradeAcceptanceSha256"] = hashlib.sha256(data).hexdigest()
    write_json(payload / contract["metadata"], meta)
    record_build_output(b"Upgrade acceptance passed: " + meta["schemaUpgradeAcceptanceSha256"].encode() + b"\n")


def check_hooks(payload, metadata, gate):
    # Compare the application's own scripts before install_hooks wraps them.
    with tempfile.TemporaryDirectory() as folder:
        hooks = Path(folder) / "hooks"
        hooks.mkdir()
        gate.stage_hooks(payload, hooks)
        for hook in ("preupgrade", "postupgrade"):
            path = metadata / "scripts" / hook
            require(path.is_file() and not path.is_symlink() and gate.sha(path) == gate.sha(hooks / hook),
                    "随包升级脚本与源码提交不一致")
        check_install_scripts(metadata / "scripts", hooks, gate)


def check_install_scripts(scripts, hooks, gate, *, version=None):
    for name in ("preinst", "postinst"):
        actual, source = scripts / name, hooks / name
        original = scripts / ("sspks-original-" + name)
        has_original = os.path.lexists(original)
        if not any(os.path.lexists(path) for path in (actual, source, original)):
            continue
        require(actual.is_file() and not actual.is_symlink() and actual.stat().st_mode & 0o100
                and 0 < actual.stat().st_size <= 1024 * 1024, "缺少可执行的随包安装脚本 " + name)
        if has_original or not source.exists():
            # Only an actual platform wrapper can introduce an extra hook or redirect to an original.
            helper = scripts / "sspks-upgrade"
            require(version and helper.is_file() and not helper.is_symlink() and helper.stat().st_mode & 0o100
                    and has_original == source.exists(), "随包安装脚本来源不明 " + name)
            body = actual.read_bytes()
            require(any(body == install_script(gate.PACKAGE, version, cleanup, name, has_original).encode()
                        for cleanup in (True, False)), "随包安装脚本包装不一致 " + name)
        if source.exists():
            candidate = original if has_original else actual
            require(candidate.is_file() and not candidate.is_symlink() and candidate.stat().st_mode & 0o100
                    and gate.sha(candidate) == gate.sha(source), "随包安装脚本与源码提交不一致 " + name)


def effective_policy(policy, delivery):
    # Expand only the exact bounded shape from the verified distribution profile.
    if delivery is None or policy is None:
        return policy
    rules = policy.get("rules") or {}
    spec = rules.get("scriptBackup")
    if not spec:
        return policy
    approved = delivery["protection"]
    history = approved["optionalEntries"]
    require(all(spec.get(key) == approved[key] for key in ("pointer", "pointerField", "parent", "requiredEntries"))
            and set(spec.get("optionalEntries") or []) <= set(history),
            "升级脚本的配置备份与组包规则不匹配，请核对备份指针和清单")
    record_build_output("已按交付契约核对配置文件、历史标记及数据库验收文件。\n".encode())
    return {**policy, "rules": {**rules, "scriptBackup": {**spec, "optionalEntries": history}}}


def check_prior_baseline(gate, root, count, available):
    """A rebuild must retain the last real migration documented by an already published peer."""
    receipt = root / gate.REPORT
    meta = json.loads((root / gate.META).read_bytes())
    if not os.path.lexists(receipt) and "schemaUpgradeAcceptanceSha256" not in meta:
        return
    require(receipt.is_file() and not receipt.is_symlink() and receipt.stat().st_size <= 1 << 20,
            "历史迁移回执无效")
    raw = receipt.read_bytes()
    require(meta.get("schemaUpgradeAcceptanceSha256") == hashlib.sha256(raw).hexdigest(),
            "历史迁移回执摘要不一致")
    recorded = json.loads(raw)["previousMigrationCounts"]
    require(isinstance(recorded, dict) and recorded and all(
        type(n) is int and 0 < n <= count for n in recorded.values()), "历史迁移条数无效")
    previous = max((n for n in recorded.values() if n < count), default=None)
    if previous and any(available.get(key) != previous for key, n in recorded.items() if n == previous):
        raise MissingMigrationBaseline(previous, count)


def prepare_upgrade(payload, metadata, workspace, environment, lock_fd, *, prepare_scripts=None):
    """Wrap hooks only after comparing originals with the application source archive."""
    try:
        contracts, script = runtime()
        fields = {key: value for key, _, value in INFO.findall((metadata / "INFO").read_text())}
        package = fields.get("package")
        if package not in contracts:
            if prepare_scripts:
                prepare_scripts(None)
            return
        contract = contracts[package]
        profile = _migrations()[contract["verifier"]]
        require(matches_arch(fields["arch"], profile["sourceChecks"]["platform"])
                and fields.get("install_dep_packages") == contract["dependency"],
                "升级验收架构或数据库依赖不符合项目约定")
        gate = load_verifier(script, package)
        payload = payload.resolve(strict=True)
        try:
            meta = bind_payload(payload, contract, gate, fields["version"], environment["SPK_SOURCE_COMMIT"])
            target = gate.package(payload, candidate=True)
            check_hooks(payload, metadata, gate)
            root = data_root(environment)
            with tempfile.TemporaryDirectory(dir=workspace, prefix="upgrade-") as temporary:
                work = Path(temporary)
                previous = {}
                for old in baselines(root, package, gate.version(fields["version"]), fields["arch"]):
                    dest = work / old.path.stem
                    dest.mkdir(mode=0o700)
                    extract(old.path, dest, old.digest, old.size,
                            expected=(package, old.version, old.arch), scripts=False)
                    previous[dest] = old.version
                selected = gate.select_sources(previous, target)
                counts = {item["fingerprint"]: len(item["ledger"]) for _, item in selected}
                roots = {}
                for path, baseline in selected:
                    require(previous[path] == baseline["meta"]["packageVersion"],
                            "升级基线版本与已发布记录不一致")
                    if baseline["fingerprint"] == target["fingerprint"]:
                        check_prior_baseline(gate, path, len(target["ledger"]), counts)
                    roots[baseline["fingerprint"]] = path
                if set(roots) - {target["fingerprint"]}:
                    verify(payload, contract, script, meta, roots, work, environment, lock_fd)
                delivery = {"sourceCommit": meta["sourceCommit"], "applicationMigrationSha256": target["fingerprint"],
                            "verifiedMigrations": len(target["ledger"]), "protection": gate.PROFILE["protection"]}
                protection = prepare_scripts(delivery) if prepare_scripts else None
                if roots:
                    verify(payload, contract, script, meta, roots, work, environment, lock_fd, check_delivery=True,
                           protection_scripts=protection, delivery_scripts=metadata / "scripts")
                    record_build_output("历史版本升级演练通过。\n".encode())
                else:
                    record_build_output("没有同架构的已发布旧版，跳过历史版本升级演练。\n".encode())
        except gate.Refused as exc:
            raise UpgradeError("升级验收未通过，请检查源码归档、迁移历史和最终文件清单") from exc
    except UpgradeError:
        raise
    except (OSError, KeyError, TypeError, ValueError, sqlite3.Error, tarfile.TarError, zipfile.BadZipFile) as exc:
        raise UpgradeError("无法核对升级验收配置、构建材料或已发布基线") from exc


def check_runtime():
    if sys.argv[1:] != ["--check-runtime"]:
        raise SystemExit("usage: sspks_upgrade_contract.py --check-runtime")
    contracts, script = runtime(installed=True)
    for package in contracts:
        load_verifier(script, package=package)
