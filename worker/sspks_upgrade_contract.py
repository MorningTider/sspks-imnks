"""Prepare trusted upgrade evidence from the final payload and published SPKs."""
from __future__ import annotations

from contextlib import closing
import hashlib
import importlib.util
import json
import os
from pathlib import Path
import re
import shutil
import signal
import sqlite3
import subprocess
import sys
import tarfile
import tempfile
import zipfile

import sspks_app_probe
from sspks_core import INSTALL_DIR, record_build_output, require_active_attempt, run_build_command

CONTRACTS = "upgrade-contracts.json"
# Multi-platform manifests tested offline. Never accept an image or a command from the candidate.
PG = "sha256:63e9cea029fb69c2afb405eadc3e39e40d0619028d7745d203c04fd3352d3f2d"
RUNNER = "sha256:44cf1793efa7c7a476bb0f2cff81443f4a072c90c1cb127e2924933daa3e8c64"
MAX_BYTES = 4 << 30
NEW_CANDIDATE = object()
INFO = re.compile(r"""(?m)^[ \t]*(package|version|arch|install_dep_packages)[ \t]*=[ \t]*(["'])([^"'\r\n]+)\2[ \t]*$""")


class UpgradeError(ValueError):
    """Only fixed descriptions are shown to operators."""


def require(ok, message):
    if not ok:
        raise UpgradeError(message)


def runtime(directory=INSTALL_DIR, *, installed=False):
    jar = directory / "platform.jar"
    if installed or jar.exists() or (directory / CONTRACTS).exists():
        raw = (directory / CONTRACTS).read_bytes()
        with zipfile.ZipFile(jar) as archive:
            require(archive.read("BOOT-INF/classes/" + CONTRACTS) == raw, "升级验收配置与服务版本不一致")
        tools = directory
    else:
        raw = (directory.parent / "server/src/main/resources" / CONTRACTS).read_bytes()
        tools = directory.parent / "deploy/bookorbit"
    contracts = json.loads(raw)
    require(contracts and all(rule["verifier"] == "bookorbit-pg18" for rule in contracts.values()),
            "未安装所需的升级验收器")
    for name in ("verify_schema_upgrade.py", "native_probe.py"):
        path = tools / name
        require(path.is_file() and not path.is_symlink(), "缺少升级验收脚本")
    for name in ("sspks_app_probe.py", *(f"sspks_probe_{item}.py" for item in sspks_app_probe.PROBES.values())):
        path = directory / name
        require(path.is_file() and not path.is_symlink(), "缺少应用升级验收脚本")
    return contracts, tools / "verify_schema_upgrade.py"


def load_verifier(script):
    spec = importlib.util.spec_from_file_location("sspks_schema_verifier", script)
    module = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(module)
    return module


def data_root(environment):
    if data := os.environ.get("SPK_UPGRADE_DATA_ROOT"):
        return Path(data)
    if "SPK_UPGRADE_DATABASE" in os.environ:
        return Path(os.environ["SPK_UPGRADE_DATABASE"]).parent
    return Path(environment["SPK_BUILD_DEPENDENCY_ARCHIVES"]).parent


def baselines(root, package, version, arch):
    # No administrative session, write connection or production application database.
    db = Path(os.environ.get("SPK_UPGRADE_DATABASE", root / "platform.db")).resolve(strict=True)
    artifacts = Path(os.environ.get("SPK_UPGRADE_ARTIFACTS", root / "artifacts"))
    with closing(sqlite3.connect(db.as_uri() + "?mode=ro", uri=True)) as connection:
        rows = connection.execute(
            "SELECT id,version,sha256,size_bytes,arch FROM spk_artifacts "
            "WHERE package_id=? AND state='PUBLISHED' ORDER BY version", (package,)).fetchall()
    for identifier, previous, digest, size, targets in rows:
        if not ({arch, "noarch"} & set(targets.lower().split())):
            continue
        if package in sspks_app_probe.PROBES:
            if version_key(previous) >= version:
                continue
        elif (not re.fullmatch(r"\d+(?:[.-]\d+)*", previous)
              or tuple(map(int, re.split("[.-]", previous))) >= version):
            continue
        require(re.fullmatch("[a-zA-Z0-9_-]{1,36}", identifier), "已发布基线标识无效")
        yield artifacts / (identifier + ".spk"), previous, digest, size


def extract(path, destination, digest, size, *, expected=None):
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
        return actual


def identity(spk):
    items = [m for m in spk if Path(m.name) == Path("INFO")]
    require(len(items) == 1 and items[0].isreg() and items[0].size <= 65536, "无法读取升级验收 INFO")
    fields = INFO.findall(spk.extractfile(items[0]).read().decode())
    values = {key: value for key, _, value in fields}
    if any(value in sspks_app_probe.PROBES for key, _, value in fields if key == "package"):
        require(len(fields) == len(values), "升级验收 INFO 含重复字段")
    return tuple(values.get(k) for k in ("package", "version", "arch"))


def extract_scripts(spk, scripts):
    # Flat lifecycle directory only. Never execute these files on the host.
    scripts.mkdir(mode=0o700)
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
    if package == "postgresql18":
        return "0"
    helper = root / "scripts/sspks-upgrade"
    marker = re.search(rb"\n# SSPKS-ACCEPTANCE-V1 (CLEANUP|RETAIN)\n(?:# SSPKS-REHEARSAL-V1 [0-9a-f]{64}\n)?\Z",
                       helper.read_bytes() if helper.is_file() else b"")
    require(marker, "应用升级验收缺少备份保护策略，请核对组包修订")
    return "1" if marker[1] == b"CLEANUP" else "0"


def prepare_finished_upgrade(artifact, environment, lock_fd, *, verified_digest=None, workspace=None):
    """Exercise the actual SPK delivered by either the pipeline or the standalone recipe."""
    try:
        with tarfile.open(artifact, "r:") as spk:
            package, version, arch = identity(spk)
        if verified_digest is not None:
            require(package == "postgresql18" and re.fullmatch(r"[a-f0-9]{64}", verified_digest),
                    "成品包验收标识或摘要不匹配")
        if package not in sspks_app_probe.PROBES:
            return
        require(arch == "x86_64", "应用升级验收目前仅支持 x86_64")
        candidates = baselines(data_root(environment), package, version_key(version), arch)
        latest = max(candidates, key=lambda row: version_key(row[1]), default=None)
        with tempfile.TemporaryDirectory(dir=workspace or artifact.parent, prefix="application-upgrade-") as temporary:
            work = Path(temporary)
            target = work / "target"
            target.mkdir()
            digest = extract(artifact, target / "payload", verified_digest or NEW_CANDIDATE, artifact.stat().st_size,
                             expected=(package, version, arch))
            cleanup = cleanup_mode(target, package)
            if latest:
                path, old_version, old_digest, size = latest
                previous = work / "previous"
                previous.mkdir()
                extract(path, previous / "payload", old_digest, size, expected=(package, old_version, arch))
                scope = f"跨版本升级 {old_version} → {version}，旧包 SHA256 {old_digest}"
            else:
                previous = target
                scope = f"无同架构已发布旧版，同版重放 {version}，未验证跨版本升级"
            stage_log = (workspace or artifact.parent) / "validate-spk.log"

            def report(message):
                data = (message + "\n").encode()
                record_build_output(data)
                with stage_log.open("ab") as log:
                    log.write(data)

            report(f"应用升级验收 · {package} · {scope}，目标 SHA256 {digest}")
            command = [sys.executable, "-IB", str(INSTALL_DIR / "sspks_app_probe.py"),
                       "--package", package, "--version", version, "--cleanup", cleanup,
                       "--previous", str(previous / "payload"), "--previous-scripts", str(previous / "scripts"),
                       "--target", str(target / "payload"), "--target-scripts", str(target / "scripts")]
            run_build_command(command, environment, lock_fd, stage_log, timeout=940)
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


def verify(payload, contract, script, meta, roots, workspace, environment, lock_fd, *, check_delivery=False, protection_scripts=None):
    output = workspace / "report.json"
    command = [sys.executable, "-IB", str(script), "--stage", str(payload),
               "--package-version", meta["packageVersion"], "--source-commit", meta["sourceCommit"],
               "--pg-image", PG, "--runner-image", RUNNER]
    command.extend(["--check-delivery"] if check_delivery else ["--output", str(output)])
    if check_delivery and protection_scripts is not None:
        command.extend(["--protection-scripts", str(protection_scripts)])
    for root in roots.values():
        command.extend(["--previous-root", str(root)])
    phase = "演练随包升级脚本、配置备份及服务启动" if check_delivery else "PostgreSQL 18 隔离升级"
    record_build_output(f"\n升级验收 · {phase} · {len(roots)} 组历史迁移\n".encode())
    try:
        run_build_command(command, environment, lock_fd, workspace / "check.log", timeout=1800)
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
            and all(report["checks"][key] is True for key in contract["checks"])
            and all(report[key] == value for key, value in contract["requirements"].items()),
            "隔离验收报告与本次构建不匹配")
    write_file(payload / contract["receipt"], data)
    meta["schemaUpgradeAcceptanceSha256"] = hashlib.sha256(data).hexdigest()
    write_json(payload / contract["metadata"], meta)
    record_build_output(b"Upgrade acceptance passed: " + meta["schemaUpgradeAcceptanceSha256"].encode() + b"\n")


def check_hooks(payload, metadata, gate):
    # Compare the application's own scripts before install_hooks wraps them.
    with tarfile.open(payload / "sources/bookorbit-source.tar", "r:") as source:
        for hook in ("preupgrade", "postupgrade"):
            path = metadata / "scripts" / hook
            member = source.getmember("scripts/synology/native/spk/scripts/" + hook)
            require(member.isreg() and member.size <= 1024 * 1024 and not path.is_symlink()
                    and gate.sha(path) == hashlib.sha256(source.extractfile(member).read()).hexdigest(),
                    "随包升级脚本与源码提交不一致")


def effective_policy(policy, delivery):
    # Only the verified PG18 project may extend this legacy, exact backup shape.
    if delivery is None or policy is None:
        return policy
    rules = policy.get("rules") or {}
    spec = rules.get("scriptBackup")
    if not spec:
        return policy
    history = ["upgrade-guard.json", "schema-upgrade-result.json"]
    require(spec.get("pointer") == "upgrade-guard.json" and spec.get("pointerField") == "configurationBackup"
            and spec.get("parent") == "backups" and spec.get("requiredEntries") == ["service.json"]
            and set(spec.get("optionalEntries") or []) <= set(history),
            "升级脚本的配置备份与组包规则不匹配，请核对备份指针和清单")
    record_build_output("配置备份核对 service.json，按升级前记录核对历史标记及数据库验收文件。\n".encode())
    return {**policy, "rules": {**rules, "scriptBackup": {**spec, "optionalEntries": history}}}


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
        require(fields["arch"] == "x86_64" and fields.get("install_dep_packages") == contract["dependency"],
                "升级验收架构或数据库依赖不符合项目约定")
        gate = load_verifier(script)
        payload = payload.resolve(strict=True)
        try:
            meta = bind_payload(payload, contract, gate, fields["version"], environment["SPK_SOURCE_COMMIT"])
            target = gate.package(payload, candidate=True)
            check_hooks(payload, metadata, gate)
            root = data_root(environment)
            with tempfile.TemporaryDirectory(dir=workspace, prefix="upgrade-") as temporary:
                work = Path(temporary)
                previous = {}
                for path, version, digest, size in baselines(root, package, gate.version(fields["version"]), fields["arch"]):
                    dest = work / path.stem
                    dest.mkdir(mode=0o700)
                    extract(path, dest, digest, size)
                    previous[dest] = version
                selected = gate.select_sources(previous, target)
                roots = {}
                for path, baseline in selected:
                    require(previous[path] == baseline["meta"]["packageVersion"],
                            "升级基线版本与已发布记录不一致")
                    roots[baseline["fingerprint"]] = path
                if set(roots) - {target["fingerprint"]}:
                    verify(payload, contract, script, meta, roots, work, environment, lock_fd)
                delivery = {"sourceCommit": meta["sourceCommit"], "applicationMigrationSha256": target["fingerprint"],
                            "verifiedMigrations": len(target["ledger"])}
                protection = prepare_scripts(delivery) if prepare_scripts else None
                if roots:
                    verify(payload, contract, script, meta, roots, work, environment, lock_fd, check_delivery=True,
                           protection_scripts=protection)
                    record_build_output("历史版本升级演练通过。\n".encode())
                else:
                    record_build_output("没有同架构的已发布旧版，跳过历史版本升级演练。\n".encode())
        except gate.Refused as exc:
            raise UpgradeError("升级验收未通过，请检查源码归档、迁移历史和最终文件清单") from exc
    except UpgradeError:
        raise
    except (OSError, KeyError, TypeError, ValueError, sqlite3.Error, tarfile.TarError, zipfile.BadZipFile) as exc:
        raise UpgradeError("无法核对升级验收配置、构建材料或已发布基线") from exc


def verify_postgresql(artifact, digest):
    """The finished-SPK workflow has no worker build or package step."""
    def stop(signum, _frame):
        signal.signal(signal.SIGTERM, signal.SIG_IGN)
        raise SystemExit(128 + signum)

    original = signal.signal(signal.SIGTERM, stop)
    try:
        with tempfile.TemporaryDirectory(prefix="verify-spk-") as temporary:
            work = Path(temporary)
            with (work / "lease").open("xb") as lease:
                return prepare_finished_upgrade(artifact, dict(os.environ, TMPDIR=temporary), lease.fileno(),
                                                verified_digest=digest, workspace=work)
    finally:
        signal.signal(signal.SIGTERM, original)


if __name__ == "__main__":
    if sys.argv[1:] == ["--check-runtime"]:
        runtime(installed=True)
    elif len(sys.argv) == 4 and sys.argv[1] == "--verify-postgresql18":
        try:
            print(verify_postgresql(Path(sys.argv[2]), sys.argv[3]))
        except (UpgradeError, subprocess.TimeoutExpired):
            raise SystemExit("PostgreSQL 成品包验收失败") from None
    else:
        raise SystemExit("usage: sspks_upgrade_contract.py --check-runtime | --verify-postgresql18 SPK SHA256")
