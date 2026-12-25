#!/usr/bin/python3 -I
"""离线测试机按已核对的计划串行升级，失败时逆序恢复，禁止用于生产设备。"""
import argparse
import contextlib
import fcntl
import hashlib
import importlib.util
import json
import os
from pathlib import Path
import re
import shutil
import stat
import subprocess
import sys
import time
import uuid


def executor():
    # 发布包中的同版验收执行器，源码树内从资源目录读取。
    path = Path(__file__).resolve().with_name("execute.py")
    if not path.exists():
        path = path.parent.parent / "server/src/main/resources/acceptance/execute.py"
    spec = importlib.util.spec_from_file_location("sspks_acceptance", path)
    module = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(module)
    return module


nas = executor()
HEXDIGEST = re.compile(r"[0-9a-f]{64}")


class Halt(Exception):
    """只输出固定错误信息。"""


def check(condition, text):
    if not condition:
        raise Halt(text)


def digest(path):
    with path.open("rb") as source:
        h = hashlib.sha256()
        for block in iter(lambda: source.read(1024 * 1024), b""):
            h.update(block)
        return h.hexdigest()


def installed(name):
    root = nas.PACKAGES / name
    if not os.path.lexists(root):
        return None
    fields = nas.metadata(nas.read(root / "INFO"))
    check(fields["package"] == name, "已安装套件标识不同")
    return fields["version"]


def confirm_machine(plan):
    check(os.geteuid() == 0, "需要隔离测试机本地管理员")
    for file, expected in (("device-id", plan["deviceId"]), ("test-plan-enabled", "TEST " + plan["deviceId"])):
        path = nas.STATE / file
        info = path.lstat()
        check(info.st_uid == 0 and not info.st_mode & 0o077 and nas.read(path, 256).decode().strip() == expected,
              "测试设备未独立授权")
    unique = re.findall(rb'(?m)^unique="([^"\n]+)"[ \t]*$', nas.read(Path("/etc.defaults/synoinfo.conf"), 2 * 1024 ** 2))
    version = nas.metadata(nas.read(Path("/etc.defaults/VERSION")))
    release = "{majorversion}.{minorversion}-{buildnumber}".format(**version)
    check(unique == [plan["model"].encode()] and release == plan["dsmVersion"], "机型或 DSM 版本已变化")


def version(value):
    check(len(value) <= 128 and re.fullmatch(nas.VERSION, value), "版本格式无效")
    numbers = [int(v) for v in re.split(r"[._-]", value)]
    return numbers + [0] * (128 - len(numbers))


def file_for(folder, name, info):
    version(info["version"])
    check(HEXDIGEST.fullmatch(info["sha256"]), "缺少精确摘要")
    path = folder / (name + "-" + info["version"] + ".spk")
    meta = path.lstat()
    check(stat.S_ISREG(meta.st_mode) and meta.st_nlink == 1 and meta.st_uid == os.geteuid() and
          not meta.st_mode & 0o022 and 0 < meta.st_size <= 16 * 1024**3, "制品类型、权限或长度异常")
    check(digest(path) == info["sha256"], "制品内容已变化")
    helper = nas.archive_info(path, {"packageId": name, "version": info["version"]})
    if helper and b"\n# SSPKS-DATABASE-V1\n" in helper:
        # 指定外部库的计划须使用独立恢复演练，不能用旧 SPK 替换正在使用的数据库。
        check(b"\n# SSPKS-SQLITE-V1\n" in helper, "外部数据库须先隔离恢复并复核，禁止自动切换")
    return path


def variable(name):
    root = (nas.PACKAGES / name / "var").resolve(strict=True)
    check(re.fullmatch(r"/volume[0-9]+/@appdata/" + re.escape(name), str(root)) and root.is_dir()
          and not os.path.ismount(root) and root.parent.stat().st_uid == 0 and not root.parent.stat().st_mode & 0o022,
          "只能恢复 DSM 独占的套件数据目录")
    return root


def tree(path):
    # 拒绝符号链接、特殊文件、硬链接、跨卷与嵌套挂载。依次记录路径、权限、所有者和内容。
    h = hashlib.sha256()
    total = 0
    def failed(exc):
        raise exc
    for folder, dirs, files, fd in os.fwalk(path, onerror=failed, follow_symlinks=False):
        dirs.sort()
        for name in [".", *dirs, *sorted(files)]:
            item = Path(folder) / name
            info = item.lstat()
            check(stat.S_ISDIR(info.st_mode) or (stat.S_ISREG(info.st_mode) and info.st_nlink == 1), "数据中存在链接或特殊文件")
            if name != ".":
                child = os.open(name, os.O_RDONLY | os.O_NOFOLLOW | os.O_NONBLOCK, dir_fd=fd)
                try:
                    check(nas.mount_id(fd) == nas.mount_id(child), "数据目录包含额外挂载")
                finally:
                    os.close(child)
            h.update(json.dumps([str(item.relative_to(path)),info.st_uid,info.st_gid,info.st_mode]).encode())
            if name in files:
                total += info.st_size
                h.update(digest(item).encode())
    return h.hexdigest(), total


def copy_tree(source, target, expected):
    check(not os.path.lexists(target), "恢复目标已存在")
    subprocess.run(["/bin/cp", "-a", "--", str(source), str(target)], check=True,
                   stdin=subprocess.DEVNULL, stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)
    check(tree(target)[0] == expected, "恢复目录与快照摘要不一致")


def snapshot(name, job):
    source = variable(name)
    check(not set(os.listdir(source)).intersection({nas.HOLD, nas.REVIEW, nas.FIRST_START, nas.PENDING}),
          "已有待复核的升级，保留现场")
    before, size = tree(source)
    check(shutil.disk_usage(job).free > size + 128 * 1024**2, "快照空间不足")
    copy_tree(source, job / name, before)
    check(tree(source)[0] == before, "备份期间数据发生变化")
    return before


def restore(name, job, before):
    source = job / name
    check(tree(source)[0] == before, "快照损坏")
    current = variable(name)
    staged = current.parent / (".sspks-restore-" + job.name + "-" + name)
    failed = current.parent / (".sspks-failed-" + job.name + "-" + name)
    check(not os.path.lexists(failed), "故障目录已存在")
    copy_tree(source, staged, before)
    current.rename(failed)
    try:
        staged.rename(current)
    except BaseException:
        failed.rename(current)
        raise
    check(tree(current)[0] == before, "恢复结果不一致")


def stop(name):
    root = nas.PACKAGES / name
    state, previous = nas.service(root)
    if state == "active":
        check(previous, "无法核实原进程")
        nas.synopkg("stop", name)
        nas.wait(lambda: nas.stopped(root, previous))
        return True
    check(state in ("inactive", "failed"), "进程状态不确定")
    return False


def start(name, expected):
    root = nas.PACKAGES / name
    check(installed(name) == expected, "实际安装版本不符")
    if nas.service(root)[0] != "active":
        nas.synopkg("start", name)
    nas.wait(lambda: nas.running(root))
    check(installed(name) == expected, "启动后版本不符")


def remove_new(name):
    subprocess.run([nas.SYNOPKG, "uninstall", name], check=True, stdin=subprocess.DEVNULL,
                   stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)
    check(installed(name) is None, "首装回退无法确认")


def event(job, name, status, evidence=None):
    row = {"packageId": name, "state": status, "at": int(time.time()), "evidence": evidence}
    with (job / "events.jsonl").open("a", encoding="utf-8") as out:
        out.write(json.dumps(row) + "\n")
        out.flush()
        os.fsync(out.fileno())


def validate(plan, folder):
    check(plan["environment"] == "TEST" and str(uuid.UUID(plan["id"])) == plan["id"]
          and str(uuid.UUID(plan["deviceId"])) == plan["deviceId"], "只接受指定测试机的计划")
    now = int(time.time() * 1000)
    check(plan["sampledAt"] <= now < plan["expiresAt"] <= plan["sampledAt"] + 2100000, "计划已过期或设备时间不符")
    check(1 <= len(plan["steps"]) <= 33 and len(plan["required"]) <= 128, "计划过大")
    confirm_machine(plan)
    names = set()
    for name, required in plan["required"].items():
        check(re.fullmatch(nas.ID, name) and installed(name) == required, "已满足的依赖发生变化")
        names.add(name)
    for step in plan["steps"]:
        name, old, target = step["packageId"], step["baseline"], step["target"]
        check(re.fullmatch(nas.ID, name) and name not in names, "套件重复或名称无效")
        names.add(name)
        check(installed(name) == (old["version"] if old else None), "安装基线已经改变")
        file_for(folder, name, target)
        if old:
            check(version(target["version"]) > version(old["version"]), "禁止降级或重复安装")
            file_for(folder, name, old)
            variable(name)


def rollback(folder, job, record):
    step = record["step"]
    name, old, target = step["packageId"], step["baseline"], step["target"]
    current = installed(name)
    if not record["submitted"]:
        check(old and current == old["version"] and "running" in record, "准备阶段状态不明")
        if record["running"]:
            start(name, old["version"])
        else:
            check(nas.service(nas.PACKAGES / name)[0] in ("inactive", "failed"), "准备阶段运行状态已变")
        return
    if not old:
        if current is not None:
            check(current == target["version"], "首装后状态异常，拒绝卸载")
            stop(name)
            remove_new(name)
        return
    check(current in (old["version"], target["version"]), "回退前版本未知")
    stop(name)
    if current != old["version"]:
        nas.synopkg("install", file_for(folder, name, old))
        check(installed(name) == old["version"], "DSM 拒绝回装旧版")
        stop(name)
    restore(name, job, record["snapshot"])
    if record["running"]:
        start(name, old["version"])


def apply(plan, folder, approved, allow_remove_new):
    validate(plan, folder)
    check(approved == digest(folder / "plan.json") and json.loads(nas.read(folder / "plan.json", 262144)) == plan,
          "审批摘要或计划内容已变化")
    check(allow_remove_new or all(step["baseline"] for step in plan["steps"]), "含首装的计划须另行授权失败时卸载本次新增的测试套件")
    job = nas.STATE / ("plan-" + plan["id"])
    job.mkdir(mode=0o700)
    (job / "plan.json").write_bytes(nas.read(folder / "plan.json", 262144))
    history = []
    try:
        for step in plan["steps"]:
            name, old = step["packageId"], step["baseline"]
            event(job, name, "PREPARE")
            confirm_machine(plan)
            target = file_for(folder, name, step["target"])
            check(installed(name) == (old["version"] if old else None), "执行期间基线变化")
            check(int(time.time() * 1000) < plan["expiresAt"], "授权已过期")
            record = {"step": step, "submitted": False}
            if old:
                history.append(record)
                record["running"] = stop(name)
                event(job, name, "STOPPED", record["running"])
                record["snapshot"] = snapshot(name, job)
                file_for(folder, name, old)
                target = file_for(folder, name, step["target"])
                check(nas.service(nas.PACKAGES / name)[0] in ("inactive", "failed"), "快照期间服务已重启")
            # 复制和校验可能耗时，最后一刻核对目标、授权、基线和前置步骤。
            confirm_machine(plan)
            check(approved == digest(folder / "plan.json") and installed(name) == (old["version"] if old else None),
                  "计划或基线在准备期间变化")
            check(all(installed(pkg) == expected for pkg, expected in plan["required"].items()), "依赖版本已变化")
            check(all(installed(done["step"]["packageId"]) == done["step"]["target"]["version"]
                      for done in history if done["submitted"]), "先前安装的依赖已变化")
            check(int(time.time() * 1000) < plan["expiresAt"], "授权已过期")
            event(job, name, "INSTALLING", record.get("snapshot"))
            if not old:
                history.append(record)
            record["submitted"] = True
            nas.synopkg("install", target)
            start(name, step["target"]["version"])
            event(job, name, "RUNNING")
        for record in history:
            step=record["step"]
            name=step["packageId"]
            check(installed(name)==step["target"]["version"] and nas.running(nas.PACKAGES/name), "最终复核未通过")
        event(job, None, "PASSED")
    except Exception:
        if not history:
            event(job, None, "BLOCKED")
            raise
        for record in reversed(history):
            name = record["step"]["packageId"]
            try:
                event(job, name, "ROLLING_BACK")
                rollback(folder, job, record)
                event(job, name, "ROLLED_BACK")
            except Exception as exc:
                event(job, name, "REVIEW")
                raise Halt("恢复未确认，已停止回退其余依赖并保留快照和故障记录") from exc
        event(job, None, "REVERTED")
        raise Halt("安装失败，本次已提交的步骤均已回退")
    # 仅成功后清理本次独占快照，不删除审计记录。
    for record in history:
        if record.get("snapshot"):
            saved = job / record["step"]["packageId"]
            check(tree(saved)[0] == record["snapshot"], "快照内容已改变，停止清理")
            shutil.rmtree(saved)
    event(job, None, "CLEANED")


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("folder", type=Path)
    parser.add_argument("--approve", help="管理员独立复核的计划文件 SHA-256，省略时只读")
    parser.add_argument("--allow-remove-new", action="store_true", help="仅回退本次新装的可丢弃套件")
    args = parser.parse_args()
    os.umask(0o077)
    os.environ.clear()
    os.environ.update({"PATH":nas.PATH, "LC_ALL":"C"})
    folder = args.folder.resolve(strict=True)
    check(folder.stat().st_uid==0 and not folder.stat().st_mode & 0o077, "请使用 root 独占的 0700 目录")
    plan = json.loads(nas.read(folder / "plan.json",262144))
    with contextlib.ExitStack() as stack:
        lock = os.open(nas.STATE,os.O_DIRECTORY | os.O_NOFOLLOW)
        stack.callback(os.close,lock)
        nas.check_state(lock)
        fcntl.flock(lock, fcntl.LOCK_EX | fcntl.LOCK_NB)
        if args.approve:
            apply(plan,folder,args.approve,args.allow_remove_new)
            print("已安装并复核，审计记录",plan["id"])
        else:
            validate(plan,folder)
            for step in plan["steps"]:
                print(step["packageId"], (step["baseline"] or {}).get("version","首装"), "→",step["target"]["version"])
            print("计划 SHA-256",digest(folder / "plan.json"))


if __name__ == "__main__":
    try:
        main()
    except Halt as error:
        sys.exit(str(error))
    except Exception:
        sys.exit("计划未完成，请检查测试机状态、包文件及本次事件记录")
