"""Prepare trusted upgrade evidence from the final payload and published SPKs."""
from __future__ import annotations

from contextlib import closing
import hashlib
import importlib.util
import json
import os
from pathlib import Path
import re
import sqlite3
import subprocess
import sys
import tarfile
import tempfile
import zipfile

from sspks_core import INSTALL_DIR, record_build_output, require_active_attempt, run_build_command

CONTRACTS = "upgrade-contracts.json"
# Multi-platform manifests tested offline. Never accept an image or a command from the candidate.
PG = "sha256:63e9cea029fb69c2afb405eadc3e39e40d0619028d7745d203c04fd3352d3f2d"
RUNNER = "sha256:44cf1793efa7c7a476bb0f2cff81443f4a072c90c1cb127e2924933daa3e8c64"
MAX_BYTES = 4 << 30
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
    return contracts, tools / "verify_schema_upgrade.py"


def load_verifier(script):
    spec = importlib.util.spec_from_file_location("sspks_schema_verifier", script)
    module = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(module)
    return module


def baselines(root, package, version, arch):
    # No administrative session, write connection or production application database.
    db = Path(os.environ.get("SPK_UPGRADE_DATABASE", root / "platform.db")).resolve(strict=True)
    artifacts = Path(os.environ.get("SPK_UPGRADE_ARTIFACTS", root / "artifacts"))
    with closing(sqlite3.connect(db.as_uri() + "?mode=ro", uri=True)) as connection:
        rows = connection.execute(
            "SELECT id,version,sha256,size_bytes,arch FROM spk_artifacts "
            "WHERE package_id=? AND state='PUBLISHED' ORDER BY version", (package,)).fetchall()
    for identifier, previous, digest, size, targets in rows:
        if not re.fullmatch(r"\d+(?:[.-]\d+)*", previous):
            continue
        if tuple(map(int, re.split("[.-]", previous))) >= version:
            continue
        if not ({arch, "noarch"} & set(targets.lower().split())):
            continue
        require(re.fullmatch("[a-zA-Z0-9_-]{1,36}", identifier), "已发布基线标识无效")
        yield artifacts / (identifier + ".spk"), previous, digest, size


def extract(path, destination, digest, size):
    require(not path.is_symlink() and 0 < size <= MAX_BYTES, "升级基线文件无效")
    with path.open("rb") as stream:
        checksum = hashlib.sha256()
        while block := stream.read(1024 * 1024):
            require_active_attempt()
            checksum.update(block)
        require(checksum.hexdigest() == digest and stream.tell() == size, "升级基线文件大小或摘要不匹配")
        stream.seek(0)
        with tarfile.open(fileobj=stream, mode="r:") as spk:
            payloads = [m for m in spk if m.name.removeprefix("./") == "package.tgz"]
            require(len(payloads) == 1 and payloads[0].isreg(), "升级基线的 package.tgz 无效")
            with tarfile.open(fileobj=spk.extractfile(payloads[0]), mode="r|gz") as payload:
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


def verify(payload, contract, script, meta, roots, workspace, environment, lock_fd, *, check_delivery=False):
    output = workspace / "report.json"
    command = [sys.executable, "-IB", str(script), "--stage", str(payload),
               "--package-version", meta["packageVersion"], "--source-commit", meta["sourceCommit"],
               "--pg-image", PG, "--runner-image", RUNNER]
    command.extend(["--check-delivery"] if check_delivery else ["--output", str(output)])
    for root in roots.values():
        command.extend(["--previous-root", str(root)])
    phase = "校验随包升级脚本" if check_delivery else "PostgreSQL 18 隔离升级"
    record_build_output(f"\n升级验收 · {phase} · {len(roots)} 组历史迁移\n".encode())
    try:
        run_build_command(command, environment, lock_fd, workspace / "check.log", timeout=1800)
    except subprocess.CalledProcessError as exc:
        if check_delivery:
            raise UpgradeError("随包升级脚本未通过离线校验，请检查起点覆盖和验收报告") from exc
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


def prepare_upgrade(payload, metadata, workspace, environment, lock_fd):
    try:
        contracts, script = runtime()
        fields = {key: value for key, _, value in INFO.findall((metadata / "INFO").read_text())}
        package = fields.get("package")
        if package not in contracts:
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
            data = os.environ.get("SPK_UPGRADE_DATA_ROOT")
            if data:
                root = Path(data)
            elif "SPK_UPGRADE_DATABASE" in os.environ:
                root = Path(os.environ["SPK_UPGRADE_DATABASE"]).parent
            else:
                root = Path(environment["SPK_BUILD_DEPENDENCY_ARCHIVES"]).parent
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
                if roots:
                    verify(payload, contract, script, meta, roots, work, environment, lock_fd, check_delivery=True)
        except gate.Refused as exc:
            raise UpgradeError("升级验收未通过，请检查源码归档、迁移历史和最终文件清单") from exc
    except UpgradeError:
        raise
    except (OSError, KeyError, TypeError, ValueError, sqlite3.Error, tarfile.TarError, zipfile.BadZipFile) as exc:
        raise UpgradeError("无法核对升级验收配置、构建材料或已发布基线") from exc


if __name__ == "__main__":
    if sys.argv[1:] != ["--check-runtime"]:
        raise SystemExit("usage: sspks_upgrade_contract.py --check-runtime")
    runtime(installed=True)
