#!/usr/bin/env python3
"""离线预览已审批组包修订的生命周期变更，按预览摘要另存待审批请求。"""

import argparse
import hashlib
import json
import os
from pathlib import Path
import re
import runpy
import sys
import tempfile

# 与构建时共用同一份规则和脚本生成器，无须启动服务或访问 DSM。
WORKER = Path(__file__).resolve().parents[2] / "worker"
sys.path.insert(0, str(WORKER))
from sspks.packaging.sspks_package import local_application_payload, prepare_package_metadata
from sspks.upgrade.sspks_upgrade import IDENTIFIER, install_hooks

REVISION_FIELDS = {
    "id", "projectId", "template", "image", "workDirectory", "artifactPath",
    "packageInfo", "serviceScript", "approvedBy", "preUpgrade", "postUpgrade",
    "cleanupAfterUpgrade", "upgradePolicy", "packageStep", "schemaVersion", "stages",
    "packageIconSource", "payloadIconPath", "packageInfoSource",
}


def require(ok, message):
    if not ok:
        raise ValueError(message)


def unique_object(pairs):
    obj = dict(pairs)
    require(len(obj) == len(pairs), "JSON 中存在重复字段")
    return obj


def invalid_constant(_):
    raise ValueError("JSON 包含非法数值")


def read_json(path, limit):
    require(path.is_file(), "请选择 JSON 文件")
    with path.open("rb") as stream:
        data = stream.read(limit + 1)
    require(len(data) <= limit, "输入文件过大")
    return json.loads(data.decode("utf-8"), object_pairs_hook=unique_object, parse_constant=invalid_constant)


def select_revision(source, project_id, revision_id):
    if isinstance(source, dict) and "code" in source:
        require(source["code"] == "0", "导出的 API 响应未成功")
        source = source.get("data")
    if isinstance(source, dict):
        require(source.get("schema") != "sspks.workflow/v1",
                "工作流模板只含配方引用，请导出构建项目的 pipelines 接口响应")
        source = [source]
    require(isinstance(source, list), "需要组包修订或 pipelines 接口响应")
    matches = [row for row in source if isinstance(row, dict) and
               row.get("projectId") == project_id and row.get("id") == revision_id]
    require(len(matches) == 1, "项目和修订 ID 必须唯一匹配")
    row = matches[0]
    require(not row.keys() - REVISION_FIELDS, "组包修订包含未识别字段，请核对版本")
    require(isinstance(row.get("approvedBy"), str) and row["approvedBy"].strip(), "原修订须已审批")
    require(row.get("template") == "package" and row.get("stages") == [] and row.get("packageStep") is None
            and type(row.get("schemaVersion")) is int and row["schemaVersion"] == 1,
            "仅支持独立组包修订，请选择生成正式 SPK 节点引用的修订")
    require(row.get("cleanupAfterUpgrade") is None or type(row["cleanupAfterUpgrade"]) is bool,
            "原修订清理开关无效")
    return row


def info_id(info):
    require(isinstance(info, str), "缺少套件 INFO")
    names = re.findall(r'''(?m)^[ \t]*package[ \t]*=[ \t]*(["'])(.*?)\1[ \t]*$''', info)
    require(len(names) == 1 and len(re.findall(r"(?m)^[ \t]*version[ \t]*=", info)) == 1,
            "INFO 须有唯一的套件 ID 与版本")
    return names[0][1]


def draft_for(row, package_id, policy, cleanup):
    """与组包表单相同，沿用原始 INFO、原脚本和图标。不得复制审批状态。"""
    info = row.get("packageInfoSource")
    if info is None:
        info = row.get("packageInfo")
    require(info_id(info) == package_id == info_id(row.get("packageInfo")), "套件 ID 不匹配")
    require(row.get("serviceScript"), "缺少原服务脚本")
    require(isinstance(policy, dict), "需要独立的生命周期策略 JSON")
    draft = dict(template="package", stages=[], packageInfo=info, cleanupAfterUpgrade=cleanup, upgradePolicy=policy)
    for key in ("serviceScript", "preUpgrade", "postUpgrade"):
        script = row.get(key)
        require(script is None or (isinstance(script, str) and script.startswith("#!/")
                and "\r" not in script and "\x00" not in script), "原脚本的解释器或换行格式有误")
        draft[key] = script
    source = row.get("packageIconSource")
    if source == "PAYLOAD":
        require(isinstance(row.get("payloadIconPath"), str) and row["payloadIconPath"].strip(),
                "缺少应用归档图标路径")
        draft["payloadIconPath"] = row["payloadIconPath"]
    else:
        require(not row.get("payloadIconPath"), "图标来源与路径冲突")
        draft["packageIcon"] = dict(mode="KEEP", revisionId=row["id"]) if source else dict(mode="ARCHIVE")
    return draft


def render_hooks(draft, application):
    """预生成包内钩子，仅读取脚本字节，不执行任何应用代码。"""
    validate_script = runpy.run_path(str(WORKER / "package-spk.py"))["validate_script"]
    with tempfile.TemporaryDirectory() as root:
        metadata = prepare_package_metadata(Path(root), draft, None)
        if application is not None:
            require((application / "sspks-application.json").is_file(), "应用目录缺少 sspks-application.json")
            local_application_payload(application, metadata)
        install_hooks(metadata, draft["cleanupAfterUpgrade"], draft["upgradePolicy"])
        hooks = {}
        for file in sorted((metadata / "scripts").iterdir()):
            validate_script(file)
            hooks[file.name] = [file.stat().st_mode, hashlib.sha256(file.read_bytes()).hexdigest()]
        return hooks


def changes(old, new, path=""):
    """按字段列出变化，隐藏脚本、路径值和其他用户输入。"""
    if old is None and isinstance(new, dict):
        old = {}
    if isinstance(old, dict) and isinstance(new, dict):
        for key in sorted(old.keys() | new.keys()):
            child = path + "/" + key.replace("~", "~0").replace("/", "~1")
            if key not in old and isinstance(new[key], dict) and new[key]:
                yield from changes({}, new[key], child)
            elif key not in old or key not in new:
                yield {"path": child, "change": "add" if key in new else "remove"}
            else:
                yield from changes(old[key], new[key], child)
    elif old != new or type(old) is not type(new):
        yield {"path": path, "change": "replace"}


def preview(args):
    for name in (args.project, args.revision, args.package):
        require(re.fullmatch(IDENTIFIER, name), "标识格式错误")
    row = select_revision(read_json(args.revisions, 16 * 1024 * 1024), args.project, args.revision)
    policy = read_json(args.policy, 64 * 1024)
    draft = draft_for(row, args.package, policy, args.cleanup == "after-start")
    hooks = render_hooks(draft, args.application)
    after = {name: draft[name] for name in ("upgradePolicy", "cleanupAfterUpgrade")}
    before = {name: row.get(name) for name in after}
    review = json.dumps([row, draft, hooks], sort_keys=True, allow_nan=False, separators=(",", ":")).encode()
    warnings = []
    rules = policy.get("rules") or {}
    if (rules.get("lifecycle") or {}).get("restoreOnStartFailure"):
        warnings.append("高风险操作。启动检查失败后将尝试自动替换数据目录。须确认停写、备份可用性和版本兼容性。")
    if draft["cleanupAfterUpgrade"] and (policy["paths"] or rules.get("scriptBackup")):
        warnings.append("启动检查通过后将清理本次升级副本。请先在隔离设备验证恢复。")
    return draft, {
        "projectId": args.project, "revisionId": args.revision, "packageId": args.package,
        "requestPath": f"/api/admin/builds/projects/{args.project}/pipelines",
        "cleanupAfterUpgrade": {"before": before["cleanupAfterUpgrade"], "after": after["cleanupAfterUpgrade"]},
        "changes": list(changes(before, after)), "hooks": sorted(hooks), "warnings": warnings,
        "reviewSha256": hashlib.sha256(review).hexdigest(),
    }


def write_draft(output, draft):
    data = (json.dumps(draft, ensure_ascii=False, indent=2, allow_nan=False) + "\n").encode()
    # 输出可能含有项目脚本。私有文件与目标在同一目录，硬链接只在目标不存在时创建。
    with tempfile.NamedTemporaryFile(dir=output.parent) as temporary:
        temporary.write(data)
        temporary.flush()
        os.link(temporary.name, output)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--revisions", type=Path, required=True, help="pipelines 响应或单个已审批组包修订")
    parser.add_argument("--project", required=True, help="项目 ID")
    parser.add_argument("--revision", required=True, help="原修订 ID")
    parser.add_argument("--package", required=True, help="预期的套件 ID")
    parser.add_argument("--policy", type=Path, required=True, help="组包表单使用的策略 JSON")
    parser.add_argument("--cleanup", required=True, choices=("retain", "after-start"), help="保留或启动检查后清理")
    parser.add_argument("--application", type=Path, help="可选，已解包且含 sspks-application.json 的应用目录")
    parser.add_argument("--output", type=Path, help="另存请求文件，省略时只预览")
    parser.add_argument("--expect", help="预览返回的 reviewSha256")
    args = parser.parse_args()
    if (args.output is None) != (args.expect is None):
        parser.error("--output 和 --expect 需同时提供")
    try:
        draft, report = preview(args)
        if args.output is not None:
            require(args.expect == report["reviewSha256"], "输入或生成的脚本已变化，请重新预览")
            require(report["changes"], "配置没有变化，无需新增修订")
            write_draft(args.output, draft)
        report["written"] = args.output is not None
        print(json.dumps(report, ensure_ascii=False, indent=2))
    except FileExistsError:
        parser.error("目标已存在，拒绝覆盖文件或链接")
    except (OSError, UnicodeError, TypeError, KeyError, RecursionError, json.JSONDecodeError):
        parser.error("文件读写、JSON 格式或配置字段有误")
    except ValueError as error:
        parser.error(str(error))


if __name__ == "__main__":
    main()
