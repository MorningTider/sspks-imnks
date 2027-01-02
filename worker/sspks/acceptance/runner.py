"""Project-independent acceptance entrypoint for verified SPK candidates."""
from __future__ import annotations

import argparse
import hashlib
from pathlib import Path
import re
import sqlite3
import subprocess
import sys
import tarfile
import tempfile
import time
from types import SimpleNamespace

from sspks.acceptance import sspks_accept_discovery as discovery
from sspks.acceptance.sspks_accept_openapi import anonymous_groups
from sspks.acceptance.sspks_accept_plan import MODULES, SERVICES, encoded, fingerprint, parse, read_policy, require
from sspks.acceptance.sspks_accept_runtime import candidate_checks
from sspks.acceptance import sspks_accept_sandbox as sandbox
from sspks.acceptance import sspks_app_probe as extensions
from sspks.upgrade import sspks_upgrade_contract as store

HINTS = {
    "service-image": "依赖服务镜像不可用，请核对来源连通性和版本。",
    "service-start": "临时依赖服务未就绪，请核对服务版本和可用资源。",
    "service-data": "临时依赖服务未通过读写检查。",
    "PORT_BUSY": "端口已占用，检查应用与依赖是否使用相同端口。",
    "START_TIMEOUT": "启动超时，核对入口、运行时和就绪时间。",
    "READY_TIMEOUT": "服务未就绪，请核对端口和健康检查路径。",
    "api": "核对接口阶段、响应状态和变量提取字段。",
    "process": "核对启动脚本、运行环境及服务权限。",
    "install": "核对候选包的安装脚本、空数据目录初始化和首次启动条件。",
    "uninstall": "核对候选包卸载脚本、服务停止情况与持久化目录的卸载保护。",
    "backup": "核对备份数据及还原后的旧版启动结果。",
    "sqlite": "检查迁移前后的表和外键，保留原始数据库。",
    "upgrade": "检查升级脚本、迁移状态和待处理副本。",
    "files": "检查持久化路径与升级前后的文件内容。",
    "extension": "附加升级演练失败，请核对运行环境和应用协议。",
    "runner": "隔离运行环境不可用，请检查 Docker、平台镜像及目标架构。",
    "timeout": "隔离演练超时，已经停止执行。",
    "baseline": "已发布旧版无法读取或与登记的摘要、版本或架构不符。",
    "history": "未能只读查询历史安装包，无法判断是否存在旧版。",
}


def check(report, name, status, detail):
    report["checks"].append({"id": name, "status": status, "detail": detail})


def failure(report, key, message):
    check(report, key, "FAILED", message)
    report["status"] = "FAILED"
    if message not in report["diagnostics"]:
        report["diagnostics"].append(message)
    return report


def classify(report, plan, needs_runtime):
    states = {item["id"]: item["status"] for item in report["checks"]}
    required = set(plan.get("required", []))
    required.update(candidate_checks(plan))
    if plan.get("mode") == "REQUIRED":
        required.update(("process", "restart"))
    if needs_runtime:
        required.add("process")
    for option, module in (("checks", "api"), ("services", "services"), ("healthPath", "http"),
                           ("port", "tcp"), ("dataPaths", "files"), ("sqlitePaths", "sqlite")):
        if plan.get(option):
            required.add(module)
    missing = sorted(key for key in required if states.get(key) != "PASSED")
    if missing:
        failure(report, "coverage", "以下必检项未通过：" + "、".join(missing))
    for key, status in states.items():
        if status == "FAILED":
            report["status"] = "FAILED"
            hint = HINTS.get(key)
            if hint and hint not in report["diagnostics"]:
                report["diagnostics"].append(hint)
    if report["status"] != "FAILED":
        report["status"] = "UNCOVERED" if "UNCOVERED" in states.values() else "PASSED"
    return report


def evidence(target, source, digest):
    rows = []
    for files, label in ((discovery.walk(target / "scripts"), "scripts"),
                         (discovery.walk(target / "payload"), "payload")):
        rows.extend(discovery.collect(files, label))
    if source:
        require(source.is_dir() and not source.is_symlink(), "source")
        rows.extend(discovery.collect(discovery.walk(source), "source"))
    rows.extend(discovery.cached(digest))
    return rows


def properties(target, info, rows):
    for port in re.findall(r"""(?m)^adminport\s*=\s*["']([0-9]{1,5})["']""", info):
        if 0 < int(port) <= 65535:
            rows.insert(0, {"kind": "port", "source": "INFO", "value": port})
    script = target / "scripts/start-stop-status"
    startup = script.is_file() and bool(re.search(rb"\b(?:start|status)\b", script.read_bytes()))
    if re.search(r"(?im)^install_dep_packages\s*=.*\b(?:ContainerManager|Docker)\b", info):
        rows.insert(0, {"kind": "container", "source": "INFO", "value": "external-runtime"})
        startup = False
    return startup


def inspect_archive(artifact, expected, target, source):
    with tarfile.open(artifact, "r:") as archive:
        package, version, arch = store.identity(archive)
        require(package and re.fullmatch(r"[A-Za-z0-9_][A-Za-z0-9_.-]{0,127}", package)
                and version and arch and re.fullmatch("[A-Za-z0-9_ -]{1,512}", arch), "identity")
        store.version_key(version)
        item = next(m for m in archive if Path(m.name) == Path("INFO"))
        info = archive.extractfile(item).read().decode()
    store.extract(artifact, target / "payload", expected, artifact.stat().st_size, expected=(package, version, arch))
    require((target / "payload").is_dir(), "payload")
    rows = evidence(target, source, expected)
    start = properties(target, info, rows)
    return package, version, arch, rows[:140], start


def previous_candidate(package, version, arch):
    rows = store.baselines(store.data_root({}), package, store.version_key(version), arch, numeric=True)
    return max(rows, key=lambda row: store.version_key(row.version), default=None)


def delivery_evidence(root, contract, version):
    # This check binds the report to the final bytes. It never substitutes for a live exercise.
    def material(key, limit):
        path = root / contract[key]
        require(path.resolve(strict=True) == path.absolute() and path.is_file() and path.stat().st_size <= limit)
        return path.read_bytes()

    meta = parse(material("metadata", 1 << 20))
    receipt_path = root / contract["receipt"]
    if not receipt_path.exists() and not receipt_path.is_symlink() and "schemaUpgradeAcceptanceSha256" not in meta:
        return False
    raw = material("receipt", 1 << 20)
    receipt = parse(raw)
    require(meta["packageVersion"] == version and meta["schemaUpgradeAcceptanceSha256"] == hashlib.sha256(raw).hexdigest()
            and meta["payloadInventorySha256"] == hashlib.sha256(material("inventory", 64 << 20)).hexdigest()
            and receipt["kind"] == contract["kind"] and receipt["passed"] is True
            and all(receipt[key] == meta[key] for key in ("packageVersion", "sourceCommit",
                                                          "applicationMigrationSha256", "payloadInventorySha256"))
            and all(receipt["checks"][key] is True for key in contract["checks"])
            and all(receipt[key] == value for key, value in contract["requirements"].items()))
    return True


def exercise_history(gate, target, previous, baseline, version, arch, package, work, present):
    """Always test the latest package. A same-ledger rebuild cannot replace the last migration."""
    def run(prior, old_version, folder):
        if store.exercise_delivery(gate, target, prior, version, old_version, folder, present) is not True:
            raise gate.BackupRefused("missing restore evidence")

    if not baseline:
        require(not present, "missing historical packages for migration receipt")
        run(previous, None, work)
        return ""
    current = gate.migrations(target / "payload")
    count = len(current["ledger"])
    counts = {}
    required = None
    if present:
        receipt = parse((target / "payload" / gate.REPORT).read_bytes())
        counts = receipt["previousMigrationCounts"]
        require(isinstance(counts, dict) and counts and all(
            type(n) is int and 0 < n <= count for n in counts.values()), "invalid migration counts")
        required = max((n for n in counts.values() if n < count), default=None)
        require(required is not None, "missing migration baseline in receipt")

    def difference(prior, old_version, folder):
        data = gate.migrations(prior / "payload")
        size = len(data["ledger"])
        if size == count:
            store.check_prior_baseline(gate, prior / "payload", count, counts)
            return ""
        if not present or counts.get(data["fingerprint"]) != size or size != required:
            raise store.MissingMigrationBaseline(required or size, count)
        run(prior, old_version, folder)
        return f"实包迁移 {old_version}（{size} → {count} 条）通过。"

    if result := difference(previous, baseline.version, work):
        return result
    run(previous, baseline.version, work)
    rows = store.baselines(store.data_root({}), package, store.version_key(baseline.version), arch, numeric=True)
    for row in sorted(rows, key=lambda item: store.version_key(item.version), reverse=True):
        with tempfile.TemporaryDirectory(dir=work) as folder:
            prior = Path(folder)
            store.extract(row.path, prior / "payload", row.digest, row.size,
                          expected=(package, row.version, row.arch), scripts=False)
            if result := difference(prior, row.version, prior):
                return result
    if required is not None:
        raise store.MissingMigrationBaseline(required, count)
    return ""


def prepare(report, policy, rows, startup, extra, dedicated):
    fulfilled = {"archive"}
    if dedicated:
        fulfilled.update(("process", "restart", "upgrade", "backup"))
    if extra:
        fulfilled.update(("process", "restart", "upgrade", "backup"))
    explicit = bool(policy.get("entrypoint") or policy.get("checks") or policy.get("services")
                    or policy.get("healthPath") or policy.get("port") or policy.get("dataPaths")
                    or policy.get("sqlitePaths") or set(policy.get("required", [])) - fulfilled)
    # Old signed delivery checks are still mandatory. Their runtime cannot be inferred
    # from a subset of the app's internal ports or configuration files.
    plan = dict(policy) if (extra or dedicated) and not explicit else discovery.propose(policy, rows)
    runnable = bool(plan.get("entrypoint") or (startup and (explicit or not (extra or dedicated))))
    caps = {"archive"}
    if extra:
        caps.update(("extension", "process", "restart", "backup", "upgrade"))
    if runnable:
        caps.update(("process", "restart", "upgrade", "backup"))
        caps.update(candidate_checks(plan))
        if business_checks(plan.get("checks", [])):
            caps.add("business")
        elif "checks" not in policy and any(r["kind"] == "resource" for r in rows):
            report["diagnostics"].append("资源接口缺少可配对的写入和读回字段、存在冲突或端口未确定，请指定业务检查。")
        if any(r["kind"] == "warning" and r["value"] == "openapi-unreadable" for r in rows):
            report["diagnostics"].append("接口文档未能完整解析，请检查文档格式或提供 OpenAPI JSON。")
    for option, module in (("port", "tcp"), ("healthPath", "http"), ("checks", "api"),
                           ("dataPaths", "files"), ("sqlitePaths", "sqlite"), ("services", "services")):
        if plan.get(option):
            caps.add(module)
    caps.update(r["value"] for r in rows if r["kind"] == "dependency")
    if any(r["kind"] == "operation" for r in rows):
        caps.add("api")
    if dedicated:
        caps.update(("delivery", "extension", "process", "upgrade", "restart", "backup"))
    if runnable:
        expected = SERVICES & caps
        declared = {item["kind"] for item in plan.get("services", [])}
        for service in sorted(expected - declared):
            report["diagnostics"].append(f"识别到 {service} 依赖，未确定唯一版本，未创建临时服务。")
            check(report, "dependency." + service, "UNCOVERED", "只有依赖线索，缺少可验证的版本。")
        if "port" not in plan and any(row["kind"] == "port" for row in rows):
            report["diagnostics"].append("发现多个端口，未自动选择，请在策略中指定应用端口。")
    report.update(plan=plan, capabilities=sorted(caps))
    return runnable, explicit


def run_supplement(gate, report, previous, target, work, standalone):
    package = report["packageId"]
    args = SimpleNamespace(package=package, version=report["version"], previous_version=report["previousVersion"],
                           cleanup=store.cleanup_mode(target, package),
                           previous=previous / "payload", target=target / "payload",
                           previous_scripts=previous / "scripts", target_scripts=target / "scripts")
    extensions.run(gate, args, work)
    for key, label in (("extension", "已有附加业务检查"), ("process", "进程启停"),
                       ("upgrade", "旧数据读写"), ("restart", "重启复读"), ("backup", "备份还原")):
        if standalone or key == "extension":
            check(report, key, "PASSED", label + "通过")


def business_checks(steps):
    """Link an actual sample write to a later assertion on that sample."""
    def sample(value):
        if isinstance(value, list):
            return any(sample(item) for item in value)
        if isinstance(value, dict):
            return any(sample(item) for item in value.values())
        return isinstance(value, str) and "{{sample}}" in value

    writes = [step for step in steps if step["phase"] == "SEED" and step.get("method") in {"POST", "PUT", "PATCH"}
              and step.get("status", 200) < 300 and sample(step.get("body"))]
    # A second request that submits the same sample can pass by echoing it, without retaining data.
    reads = [step for step in steps if step["phase"] in {"VERIFY", "RESTART", "RESTORE"}
             and step.get("status", 200) < 300 and sample(step.get("expect"))
             and not any(sample(step.get(key)) for key in ("body", "path", "headers"))]
    return {item["id"] for item in writes + reads} if writes and reads else set()


def record_business(report, results):
    steps = report["plan"].get("checks", [])
    keys = business_checks(steps)
    outcomes = {row["id"]: row["status"] for row in results}
    status = {outcomes.get("api." + key) for key in keys}
    if status == {"PASSED"}:
        phases = {step["phase"] for step in steps if step["id"] in keys}
        labels = [name for phase, name in (("VERIFY", "升级"), ("RESTART", "重启"), ("RESTORE", "恢复")) if phase in phases]
        check(report, "business", "PASSED", "旧版写入的随机样本已在" + "、".join(labels) + "后读回并比对。")
    elif "FAILED" in status:
        check(report, "business", "FAILED", "样本写入或读回校验失败，请查看对应的接口步骤。")
    elif keys:
        check(report, "business", "SKIPPED", "写入或读取样本的接口步骤未全部通过。")
    else:
        check(report, "business", "UNCOVERED", "未配置旧版写入 {{sample}} 并在升级、重启或恢复后比对响应的步骤。")


def run_plan(gate, report, previous, target, work, architecture):
    options = report["plan"]
    if (options.get("checks") or options.get("healthPath")) and not options.get("port"):
        return failure(report, "api", "未识别到接口端口，请在策略中填写端口。")
    plan = dict(options, packageId=report["packageId"], version=report["version"],
                previousVersion=report["previousVersion"] or report["version"], capabilities=report["capabilities"])
    plan["anonymousGroups"] = anonymous_groups(report.get("evidence", []), options.get("checks", []))
    deadline = time.monotonic() + 830
    for attempt in range(options.get("retries", 1) + 1):
        folder = work / ("attempt-" + str(attempt))
        folder.mkdir()
        try:
            results, retry = sandbox.run(gate, plan, previous, target, folder, architecture)
        except ValueError as exc:
            key = str(exc)
            if key not in ("service-image", "service-start", "service-data"):
                raise
            results = [{"id": "services", "status": "FAILED", "detail": HINTS[key]}]
            retry = key if key != "service-data" else None
        failures = [r for r in results if r["status"] == "FAILED"]
        if retry:
            report["diagnostics"].append(HINTS[retry])
        if not retry or not failures or attempt >= options.get("retries", 1) or time.monotonic() >= deadline - 90:
            break
        plan["startupSeconds"] = min(120, plan.get("startupSeconds", 30) * 2)
        report["diagnostics"].append(f"第 {attempt + 1} 次遇到临时故障，重新创建隔离环境，就绪时限调整为 {plan['startupSeconds']} 秒。")
    report["checks"].extend(results)
    record_business(report, results)
    if any(key["status"] == "FAILED" for key in results):
        report["status"] = "FAILED"


def inspect(artifact, digest, policy, work, *, preview=False, source=None):
    require(re.fullmatch("[0-9a-f]{64}", digest), "digest")
    target = work / "target"
    target.mkdir()
    package, version, arch, rows, startup = inspect_archive(artifact, digest, target, source)
    report = {"schemaVersion": 1, "packageId": package, "version": version, "sha256": digest,
              "previousVersion": None, "scope": "STATIC", "status": "PREVIEW" if preview else "UNCOVERED",
              "checks": [], "diagnostics": [], "evidence": rows, "fingerprint": fingerprint([1, package, arch, rows]),
              "plan": policy, "capabilities": ["archive"]}
    check(report, "archive", "PASSED", "安装包摘要、标识、文件结构及可解包性已核对")
    contracts, script = store.runtime()
    dedicated = package in contracts
    extra = package in extensions.active_extensions()
    supplemental = dedicated or extra
    runnable, explicit = prepare(report, policy, rows, startup, extra, dedicated)
    if not runnable:
        for module in candidate_checks(policy):
            check(report, module, "UNCOVERED", "没有可在独立容器中启动候选包的服务入口")
    if dedicated:
        try:
            present = delivery_evidence(target / "payload", contracts[package], version)
        except (OSError, ValueError, KeyError, TypeError):
            return failure(report, "delivery", "随包迁移报告或清单与制品不符。")
        if present:
            check(report, "delivery", "PASSED", "随包迁移报告与版本、提交及文件清单摘要一致。")
        else:
            check(report, "delivery", "UNCOVERED", "无独立的结构迁移回执。结构变化时必须提供，回放只验证实际执行的路径。")
    if not (supplemental or runnable or policy.get("requireBaseline")):
        check(report, "process", "UNCOVERED", "没有可直接在隔离环境运行的服务入口")
        return report if preview else classify(report, policy, explicit)
    try:
        baseline = previous_candidate(package, version, arch)
    except (store.UpgradeError, TypeError, ValueError, OSError, KeyError, sqlite3.Error):
        return failure(report, "history", HINTS["history"])
    if baseline:
        report["previousVersion"] = baseline.version
        report["scope"] = "CROSS"
    else:
        report["scope"] = "REPLAY"
        report["diagnostics"].append("无同架构已发布旧版，同版重放无法验证跨版本迁移。")
    if preview:
        for module in report["capabilities"]:
            if module in MODULES - {"archive"}:
                check(report, module, "SKIPPED", "计划预览，尚未执行")
        return report
    if not baseline and policy.get("requireBaseline"):
        return failure(report, "baseline", "策略要求有可用的同架构已发布旧版。")
    if not (supplemental or runnable):
        report["scope"] = "STATIC"
        return failure(report, "process", "无法执行必需的升级检查。")
    previous = target
    if baseline:
        previous = work / "previous"
        previous.mkdir()
        try:
            store.extract(baseline.path, previous / "payload", baseline.digest, baseline.size,
                          expected=(package, baseline.version, baseline.arch))
        except (OSError, ValueError, tarfile.TarError, TypeError):
            return failure(report, "baseline", HINTS["baseline"])
    runtime_arch = baseline.arch if arch == "noarch" and baseline else arch
    platform = "amd64" if runtime_arch == "noarch" else store.architecture(runtime_arch)
    if not platform:
        return failure(report, "architecture", "当前隔离运行环境未覆盖该目标架构。")
    if dedicated:
        target_platform = extensions.active_configuration()["migrations"][contracts[package]["verifier"]]["sourceChecks"]["platform"]
        if not store.matches_arch(arch, target_platform):
            return failure(report, "architecture", "迁移验收环境与套件架构不匹配。")
    if extra and extensions.active_extensions()[package].get("platform", "linux/amd64") != "linux/" + platform:
        return failure(report, "architecture", "附加检查的运行镜像与架构不匹配。")
    gate = store.load_verifier(script, package) if dedicated else store.load_verifier(script)
    stage = "extension" if supplemental else "runner"
    try:
        with gate.cancel_on_term():
            if dedicated:
                history = exercise_history(gate, target, previous, baseline, version, arch, package, work, present)
                if any((target / "scripts" / name).is_file() for name in ("preinst", "postinst")):
                    history += "普通账号安装钩子、依赖私有目录权限隔离及中断重装读回通过。"
                check(report, "extension", "PASSED", "已核对交付清单，隔离数据库、随包生命周期脚本及应用读写检查通过。" + history)
                if not runnable:
                    check(report, "process", "PASSED", "迁移前后应用已启动并通过健康检查。")
                    check(report, "upgrade", "PASSED", "已执行升级前后脚本并核对迁移结果和备份内容。")
                    check(report, "restart", "PASSED", "重新启动后已复核应用数据。")
                    check(report, "backup", "PASSED", "已销毁原隔离环境，在全新数据库和应用容器中恢复数据库及状态目录，核对文件、迁移记录与业务样本。")
            elif extra:
                run_supplement(gate, report, previous, target, work, not runnable)
            if runnable:
                stage = "runner"
                run_plan(gate, report, previous, target, work, platform)
    except sandbox.RunnerUnavailable:
        return failure(report, "runner", f"无法核验 linux/{platform} 通用验收镜像。请核对受信目录 acceptance-runners.json 中的清单摘要、本地镜像 ID 和架构。")
    except subprocess.TimeoutExpired:
        return failure(report, "timeout", HINTS["timeout"])
    except store.MissingMigrationBaseline as exc:
        return failure(report, "baseline", str(exc))
    except gate.BackupRefused:
        return failure(report, "backup", "独立环境备份还原失败。请检查数据库导出与恢复、应用状态目录、迁移记录和样本读回。")
    except gate.RestartRefused:
        return failure(report, "restart", "目标应用重启验收失败。请检查二次启动、旧样本读回和数据库迁移记录。")
    except gate.Refused as exc:
        if match := re.fullmatch(r"isolated application probe failed: lifecycle-((?:reinstall-)?(?:preinst|postinst))", str(exc)):
            return failure(report, "upgrade", f"随包安装脚本 {match[1]} 失败。请核对普通套件账号的权限、依赖私有目录及保留配置。")
        if str(exc) == "isolated application probe failed: reinstall-receipt":
            return failure(report, "upgrade", "中断重装后缺少迁移回执。请确认安装脚本在 INSTALL 状态下完成迁移。")
        if str(exc) == "isolated application probe failed: protection-capture":
            return failure(report, "backup", "备份捕获失败（protection-capture）。请核对随包脚本的备份清单与实际生成的文件。")
        return failure(report, stage, HINTS[stage])
    except (ValueError, KeyError, OSError, TypeError, tarfile.TarError, subprocess.SubprocessError):
        return failure(report, stage, HINTS[stage])
    if explicit and not runnable:
        return failure(report, "process", "没有可执行配置的通用入口。")
    return classify(report, policy, explicit)


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--validate-policy", type=Path)
    parser.add_argument("--artifact", type=Path)
    parser.add_argument("--policy", type=Path)
    parser.add_argument("--output", type=Path)
    parser.add_argument("--source", type=Path)
    parser.add_argument("--sha256")
    parser.add_argument("--preview", action="store_true")
    args = parser.parse_args()
    try:
        if args.validate_policy:
            read_policy(args.validate_policy)
            return 0
        require(args.artifact and args.policy and args.output and args.sha256, "arguments")
        policy = read_policy(args.policy)
        with tempfile.TemporaryDirectory(prefix="acceptance-") as temporary:
            # macOS 的 /var 可能指向 /private/var。只规范化受信的临时根，包内路径仍逐项拒绝链接。
            report = inspect(args.artifact, args.sha256, policy, Path(temporary).resolve(strict=True),
                             preview=args.preview, source=args.source)
        data = encoded(report)
        require(len(data) <= 256 * 1024, "report")
        with args.output.open("xb") as result:
            result.write(data)
        return 2 if report["status"] == "FAILED" else 0
    except (OSError, ValueError, TypeError, KeyError, RecursionError, tarfile.TarError, sqlite3.Error):
        print("无法核实验收配置、安装包或执行环境", file=sys.stderr)
        return 2


if __name__ == "__main__":
    raise SystemExit(main())
