#!/usr/bin/env python3
"""默认只读上报。隔离 TEST 设备可独立启动固定协议验收客户端。"""
import argparse
import contextlib
import errno
import fcntl
import getpass
import hashlib
import http.client
import ipaddress
import json
import os
from pathlib import Path
import re
import secrets
import socket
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


TAILSCALE = Path("/var/packages/Tailscale/target/bin/tailscale")
TAILNET_V4 = ipaddress.IPv4Network("100.64.0.0/10")


def userspace_available(host):
    # Only the configured platform's literal tailnet address can use the DSM package.
    try:
        address = ipaddress.IPv4Address(host)
    except ipaddress.AddressValueError:
        return False
    return (address in TAILNET_V4 and not Path("/sys/class/net/tailscale0").exists()
            and TAILSCALE.is_file() and os.access(TAILSCALE, os.X_OK))


@contextlib.contextmanager
def platform_socket(host, port):
    # A DSM with no TUN may still have a working route. Only retry before TLS or any request.
    try:
        direct = socket.create_connection((host, port), timeout=3)
    except (socket.timeout, ConnectionError):
        pass
    except OSError as error:
        if error.errno not in (errno.ENETDOWN, errno.ENETUNREACH, errno.EHOSTUNREACH,
                               errno.EADDRNOTAVAIL, errno.EHOSTDOWN):
            raise
    else:
        with direct:
            direct.settimeout(20)
            yield direct
        return

    local, peer = socket.socketpair()
    with local, peer:
        local.settimeout(20)
        # Use the installed client as a byte stream. Only the Python TLS client sees credentials.
        client = subprocess.Popen([str(TAILSCALE), "nc", host, str(port)], stdin=peer, stdout=peer,
                                  stderr=subprocess.DEVNULL, env={"PATH": os.defpath})
        peer.close()
        try:
            yield local
        finally:
            local.close()
            if client.poll() is None:
                client.terminate()
            try:
                client.wait(timeout=2)
            except subprocess.TimeoutExpired:
                client.kill()
                client.wait()


@contextlib.contextmanager
def platform_connection(parsed, context):
    connection = http.client.HTTPSConnection(parsed.hostname, parsed.port, timeout=20, context=context)
    with contextlib.ExitStack() as stack:
        if userspace_available(parsed.hostname):
            stream = stack.enter_context(platform_socket(parsed.hostname, parsed.port or 443))
            connection.sock = context.wrap_socket(stream, server_hostname=parsed.hostname)
        stack.callback(connection.close)
        yield connection


@contextlib.contextmanager
def request(config, operation, body, token):
    parsed = endpoint(config)
    if not re.fullmatch(r"(pair|agent)_[A-Za-z0-9_-]{43}", token):
        raise Invalid("配对码或令牌格式不正确")
    data = json.dumps(body, ensure_ascii=False).encode("utf-8")
    if len(data) > LIMIT:
        raise Invalid("采集结果超出平台限制")
    context = ssl.create_default_context(cafile=config.get("ca"))
    context.minimum_version = ssl.TLSVersion.TLSv1_2
    with platform_connection(parsed, context) as connection:
        # HTTPSConnection 不跟随重定向，也不将响应中的字段用作本机命令。
        connection.request("POST", "/api/device-agent/" + config["device"] + "/" + operation,
                           data, {"Content-Type": "application/json", "Authorization": "Bearer " + token})
        result = connection.getresponse()
        if result.status in (401, 403):
            raise Unauthorized("身份未通过验证，请检查设备是否启用、配对状态和 HTTPS 反代设置")
        if result.status != 200:
            raise Invalid("平台拒绝此次上报，请核对系统时钟、地址与协议")
        yield result


def send(config, operation, body, token):
    with request(config, operation, body, token) as result:
        payload = json.loads(result.read(4096))
        if not isinstance(payload, dict) or payload.get("code") != "0":
            raise Invalid("平台响应无效")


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


def path_states(package, paths):
    if (not isinstance(package, str) or not re.fullmatch(r"[A-Za-z0-9_][A-Za-z0-9_.-]{0,127}", package)
            or not isinstance(paths, list) or not 1 <= len(paths) <= 64
            or any(not isinstance(p, str) or len(p) > 512 or not re.fullmatch(
                r"[A-Za-z0-9_][A-Za-z0-9_.-]*(?:/[A-Za-z0-9_][A-Za-z0-9_.-]*)*", p) for p in paths)):
        raise Invalid("路径参数不符合协议")
    script = SCRIPT.with_name("paths.sh")
    info = script.lstat()
    if not stat.S_ISREG(info.st_mode) or info.st_uid not in (0, os.getuid()) or info.st_mode & 0o022:
        raise Invalid("路径探针来源或权限异常")
    result = subprocess.run(["/bin/sh", str(script), package, *paths], stdin=subprocess.DEVNULL,
                            stdout=subprocess.PIPE, stderr=subprocess.DEVNULL, timeout=60, check=True,
                            env={"PATH": os.defpath, "LC_ALL": "C"})
    lines = result.stdout.decode("ascii")
    if len(lines.splitlines()) != len(paths) or not re.fullmatch(r"(?:[A-Z_]+\n)+", lines):
        raise Invalid("路径采集失败")
    return lines


def forward(response, action, output, size, device):
    if action == "HELLO":
        line = response.readline(32769)
        job = json.loads(line)
        size = job["bytes"]
        if (not line.endswith(b"\n") or len(line) > 32768 or response.read(1) or job["deviceId"] != device
                or type(size) is not int or not 0 <= size <= 16 * 1024 ** 3):
            raise Invalid("任务不匹配")
        output.write(line)
    elif action.startswith("ALLOW "):
        if response.read(3) != b"OK\n":
            raise Invalid("未获得本步许可")
        if action != "ALLOW UPLOAD" and response.read(1):
            raise Invalid("许可响应多出字节")
        output.write(b"OK\n")
        remaining = size if action == "ALLOW UPLOAD" else 0
        while remaining:
            block = response.read(min(remaining, 65536))
            if not block:
                raise Invalid("SPK 传输中断")
            output.write(block)
            remaining -= len(block)
        if action == "ALLOW UPLOAD" and response.read(1):
            raise Invalid("许可响应多出字节")
    elif response.read(1):
        raise Invalid("验收响应无效")
    if output:
        output.flush()
    return size


def relay(config, ticket, stream, output):
    size = 0
    lines = ""
    sequence = 1
    for _ in range(33):
        line = stream.readline(98)
        if not line.endswith(b"\n") or len(line) > 97:
            raise Invalid("本机验收程序已中断，保留现场等待复核")
        lines += line.decode("ascii")
        message = line.decode("ascii").rstrip("\n")
        action = "HELLO" if message.startswith("HELLO ") else message
        if not (action in ("HELLO", "END") or action.startswith("ALLOW ")):
            continue
        payload = {"ticket": ticket, "sequence": sequence, "lines": lines}
        with request(config, "acceptance", payload, config["token"]) as response:
            size = forward(response, action, output, size, config["device"])
        lines = ""
        sequence += 1
        if action == "END":
            return
    raise Invalid("验收报告超出限制")


def accept_once(directory, expected):
    with locked(directory):
        config = read_state(directory / "agent.json")
        if config["device"] != expected:
            raise Invalid("配对设备已变更")
        with request(config, "acceptance", {"sequence": 0}, config["token"]) as response:
            raw = response.read(65537)
        if not raw:
            return
        if len(raw) > 65536:
            raise Invalid("验收请求超出限制")
        offer = json.loads(raw)
        ticket = offer["ticket"]
        if not UUID.fullmatch(ticket):
            raise Invalid("验收票据错误")
        action = offer["action"]
        if action == "EXECUTE":
            with subprocess.Popen(["/usr/bin/sudo", "-n", "--", "/usr/local/sbin/sspks-acceptance"],
                                  env={"PATH": os.defpath, "LC_ALL": "C"}, stdin=subprocess.PIPE,
                                  stdout=subprocess.PIPE, stderr=subprocess.DEVNULL) as process:
                relay(config, ticket, process.stdout, process.stdin)
                if process.wait(timeout=10):
                    raise Invalid("本机验收程序异常退出")
            return
        if action == "INVENTORY":
            send(config, "report", collect(), config["token"])
            lines = "REPORTED\n"
        elif action == "PATHS":
            lines = path_states(offer["packageId"], offer["paths"])
        else:
            raise Invalid("验收请求无效")
        with request(config, "acceptance", {"ticket": ticket, "sequence": 1, "lines": lines},
                     config["token"]) as response:
            forward(response, "END", None, 0, config["device"])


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
    run.add_argument("--reported", action="store_true", help=argparse.SUPPRESS)
    test = actions.add_parser("accept-test", help="仅在独立授权的测试机上启动，绝不在生产机启用")
    test.add_argument("--device", required=True)
    test.add_argument("--once", action="store_true")
    args = parser.parse_args()
    if args.action == "accept-test":
        if read_state(args.state / "agent.json")["device"] != args.device:
            raise Invalid("验收设备标识不匹配")
        while True:
            try:
                accept_once(args.state, args.device)
            except (FileNotFoundError, ssl.SSLCertVerificationError):
                raise
            except (OSError, http.client.HTTPException):
                if args.once:
                    raise
                # 丢弃当前票据。只允许从空轮询领取新任务或只读复核。
                print("验收连接中断，等待新任务或只读复核", file=sys.stderr, flush=True)
                time.sleep(10)
                continue
            if args.once:
                return
            time.sleep(3)
    if args.action == "run":
        if args.reported:
            time.sleep(60)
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
    except (KeyError, TypeError, ValueError, OSError, EOFError, http.client.HTTPException, subprocess.SubprocessError):
        print("连接或读取配置失败，请检查本地状态文件、网络与证书，若配对或轮换中断请运行 recover", file=sys.stderr)
        sys.exit(1)
