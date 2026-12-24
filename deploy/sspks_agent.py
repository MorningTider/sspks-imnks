#!/usr/bin/env python3
"""群晖只读清单上报客户端。仅执行与程序一起安装的 inventory.sh。"""
import argparse
import contextlib
import fcntl
import getpass
import hashlib
import http.client
import json
import os
from pathlib import Path
import re
import secrets
import ssl
import stat
import subprocess
import sys
import tempfile
import time
from urllib.parse import urlsplit

SCRIPT = Path(__file__).resolve().with_name("inventory.sh")
LIMIT = 2 * 1024 * 1024
HEARTBEAT = {"capabilities": ["heartbeat"]}
UUID = re.compile("[0-9a-f]{8}(?:-[0-9a-f]{4}){3}-[0-9a-f]{12}")


class Invalid(Exception):
    """只记录不含凭证和原文的固定错误。"""


class Unauthorized(Invalid):
    """服务器明确拒绝了当前身份。"""


def endpoint(config):
    url = config["url"]
    if not isinstance(url, str) or not re.fullmatch(r"https://[a-zA-Z0-9.:_\[\]-]+/?", url):
        raise Invalid("平台地址须为 HTTPS 服务根地址")
    parsed = urlsplit(url)
    if not parsed.hostname or parsed.port == 0 or not UUID.fullmatch(config["device"]):
        raise Invalid("请核对平台地址和设备 ID")
    return parsed


def send(config, operation, body, token):
    parsed = endpoint(config)
    if not re.fullmatch(r"(pair|agent)_[A-Za-z0-9_-]{43}", token):
        raise Invalid("配对码或令牌格式不正确")
    data = json.dumps(body, ensure_ascii=False).encode("utf-8")
    if len(data) > LIMIT:
        raise Invalid("采集结果超出平台限制")
    context = ssl.create_default_context(cafile=config.get("ca"))
    context.minimum_version = ssl.TLSVersion.TLSv1_2
    connection = http.client.HTTPSConnection(parsed.hostname, parsed.port, timeout=20, context=context)
    try:
        # HTTPSConnection 不跟随重定向，也不将响应中的字段用作本机命令。
        connection.request("POST", "/api/device-agent/" + config["device"] + "/" + operation,
                           data, {"Content-Type": "application/json", "Authorization": "Bearer " + token})
        result = connection.getresponse()
        if result.status in (401, 403):
            raise Unauthorized("身份未通过验证，请检查设备是否启用、配对状态和 HTTPS 反代设置")
        if result.status != 200:
            raise Invalid("平台拒绝此次上报，请核对系统时钟、地址与协议")
        payload = json.loads(result.read(4096))
        if not isinstance(payload, dict) or payload.get("code") != "0":
            raise Invalid("平台响应无效")
    finally:
        connection.close()


@contextlib.contextmanager
def locked(directory):
    directory.mkdir(mode=0o700, parents=True, exist_ok=True)
    info = directory.lstat()
    if not stat.S_ISDIR(info.st_mode) or info.st_uid != os.getuid() or info.st_mode & 0o077:
        raise Invalid("请使用当前账号专属的 0700 状态目录")
    fd = os.open(directory / ".lock", os.O_CREAT | os.O_RDWR | os.O_NOFOLLOW, 0o600)
    try:
        fcntl.flock(fd, fcntl.LOCK_EX)
        yield
    finally:
        os.close(fd)


def read_state(path):
    info = path.lstat()
    if not stat.S_ISREG(info.st_mode) or info.st_uid != os.getuid() or info.st_mode & 0o077:
        raise Invalid("令牌文件权限错误，请设为当前账号所有的 0600 常规文件")
    state = json.loads(path.read_text(encoding="utf-8"))
    endpoint(state)
    return state


def save_pending(path, config):
    fd, tmp = tempfile.mkstemp(dir=path.parent)
    try:
        with os.fdopen(fd, "w", encoding="utf-8") as stream:
            json.dump(config, stream)
            stream.flush()
            os.fsync(stream.fileno())
        os.replace(tmp, path)
    finally:
        Path(tmp).unlink(missing_ok=True)


def exchange(directory, config, operation, proof):
    current, pending = directory / "agent.json", directory / "pending.json"
    if pending.exists():
        raise Invalid("有未确认的配对或轮换，请先运行 recover")
    token = "agent_" + secrets.token_urlsafe(32)
    candidate = {**config, "token": token}
    save_pending(pending, candidate)
    try:
        send(config, operation, {"nextDigest": hashlib.sha256(token.encode()).hexdigest()}, proof)
    except Unauthorized:
        pending.unlink()
        raise
    # 若应答丢失，保留 pending 供 recover 用新令牌主动验证。
    os.replace(pending, current)


def recover(directory):
    current, pending = directory / "agent.json", directory / "pending.json"
    config = read_state(pending)
    try:
        send(config, "report", HEARTBEAT, config["token"])
    except Unauthorized:
        if not current.exists():
            raise Invalid("待确认令牌被拒绝，请核实设备状态，必要时解绑并重新配对到新目录")
        old = read_state(current)
        send(old, "report", HEARTBEAT, old["token"])
        pending.unlink()
        return
    os.replace(pending, current)


def collect():
    info = SCRIPT.lstat()
    if not stat.S_ISREG(info.st_mode) or info.st_uid not in (0, os.getuid()) or info.st_mode & 0o022:
        raise Invalid("inventory.sh 来源或权限异常")
    at = time.time_ns() // 1000000
    result = subprocess.run(["/bin/sh", str(SCRIPT)], stdin=subprocess.DEVNULL,
                            stdout=subprocess.PIPE, stderr=subprocess.DEVNULL, timeout=90,
                            env={"PATH": os.defpath, "LC_ALL": "C"}, check=False)
    if result.returncode or len(result.stdout) > LIMIT or not result.stdout.endswith(b"END\n"):
        raise Invalid("无法读取完整的 DSM 清单，请检查本机权限")
    return {"capabilities": ["heartbeat", "inventory-v1", "packages", "tcp-listeners", "volume-space"],
            "capturedAt": at, "inventory": result.stdout.decode("utf-8")}


def report(directory):
    failure = False
    try:
        body = collect()
    except (Invalid, OSError, UnicodeError, subprocess.TimeoutExpired):
        body = HEARTBEAT
        failure = True
    with locked(directory):
        config = read_state(directory / "agent.json")
        send(config, "report", body, config["token"])
    if failure:
        raise Invalid("本次仅发送心跳，请检查本机采集脚本和权限")


def main():
    os.umask(0o077)
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--state", type=Path, default=Path.home() / ".config/sspks-agent")
    actions = parser.add_subparsers(dest="action", required=True)
    pair = actions.add_parser("pair")
    pair.add_argument("--url", required=True)
    pair.add_argument("--device", required=True)
    pair.add_argument("--ca", type=Path)
    actions.add_parser("rotate")
    actions.add_parser("recover")
    run = actions.add_parser("run")
    run.add_argument("--once", action="store_true")
    args = parser.parse_args()
    if args.action == "run":
        while True:
            try:
                report(args.state)
            except (Unauthorized, FileNotFoundError):
                raise
            except (Invalid, OSError, http.client.HTTPException, ValueError):
                if args.once:
                    raise
                print("本次未能完整上报，稍后重试", file=sys.stderr, flush=True)
            if args.once:
                return
            time.sleep(60)
    with locked(args.state):
        if args.action == "pair":
            if (args.state / "agent.json").exists():
                raise Invalid("本机已有配对，先在工作台解绑再使用新的 --state 目录")
            config = {"url": args.url, "device": args.device,
                      "ca": str(args.ca.resolve(strict=True)) if args.ca else None}
            endpoint(config)
            if not sys.stdin.isatty():
                raise Invalid("请在交互式终端输入配对码")
            exchange(args.state, config, "pair", getpass.getpass("一次性配对码 ").strip())
        elif args.action == "rotate":
            config = read_state(args.state / "agent.json")
            exchange(args.state, config, "rotate", config["token"])
        else:
            recover(args.state)
    print("已更新本机 Agent 凭证")


if __name__ == "__main__":
    try:
        main()
    except Invalid as error:
        print(error, file=sys.stderr)
        sys.exit(1)
    except (KeyError, TypeError, ValueError, OSError, EOFError, http.client.HTTPException):
        print("连接或读取配置失败，请检查本地状态文件、网络与证书，若配对或轮换中断请运行 recover", file=sys.stderr)
        sys.exit(1)
