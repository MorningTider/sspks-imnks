"""Run a trusted application-specific exercise on two read-only, untrusted Linux payloads."""
import argparse
import importlib.util
import json
import os
from pathlib import Path
import re
import subprocess
import sys
import tempfile


# Backwards-compatible, distribution-owned checks. Project policies cannot name a Python module.
def extensions():
    path = Path(__file__).with_name("acceptance-extensions.json")
    if not path.exists() and Path(__file__) == Path("/exercise.py"):
        return {}
    rules = json.loads(path.read_bytes())
    if not all(re.fullmatch("[a-z0-9_]+", item["module"])
               and item["phase"] in {"build", "verify"}
               and item["runtime"] in {"standard", "unix-user", "python-node"} for item in rules.values()):
        raise ValueError("invalid extension inventory")
    return rules


EXTENSIONS = extensions()
PROBES = {name: entry["module"] for name, entry in EXTENSIONS.items()}
# Official multi-platform manifest IDs. The worker must have their amd64 images.
RUNNER = "sha256:44cf1793efa7c7a476bb0f2cff81443f4a072c90c1cb127e2924933daa3e8c64"
PYTHON = "sha256:4d84f2ac464feeb211ba2fdc3e8766446938404b01ab71b16171404119d20b85"
NODE = "sha256:c88745c2d38bc82ba20d2bdfdb18423b1d2b8968dbcfc6dbae140044ed14b31e"
HERE = Path(__file__).resolve().parent


def probe_file(package):
    return HERE / ("sspks_probe_" + PROBES[package] + ".py")


def load(path):
    spec = importlib.util.spec_from_file_location("upgrade_probe", path)
    module = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(module)
    return module


def check(condition, reason):
    if not condition:
        raise ValueError(reason)


def exercise():
    """Entry point inside the isolated runner. No application output crosses the boundary."""
    # Docker Desktop exposes inactive tunnel devices even with --network none.
    live = {flags.parent.name for flags in Path("/sys/class/net").glob("*/flags")
            if int(flags.read_text().strip(), 16) & 1}
    check(os.geteuid() != 0 and os.environ.get("SSPKS_TEST") == "isolated"
          and Path("/.dockerenv").exists() and live == {"lo"}, "isolation")
    os.umask(0o077)
    state = Path("/tmp/state")
    state.mkdir()
    os.environ["HOME"] = "/tmp"
    result = os.dup(1)
    with open(os.devnull, "wb") as sink:
        os.dup2(sink.fileno(), 1)
        os.dup2(sink.fileno(), 2)
        try:
            load(Path("/adapter.py")).run(Path("/previous"), Path("/target"), state)
        except Exception as exc:
            reason = str(exc)
            if not isinstance(exc, ValueError) or not re.fullmatch(r"[a-z0-9_]{1,16}-[a-z0-9-]{1,55}", reason):
                reason = "application-check"
            os.write(result, reason.encode())
            return
    os.write(result, b"passed")


def mount(path, destination):
    absolute = path.resolve(strict=True)
    check(not path.is_symlink() and not any(c in str(absolute) for c in ',\n\r"'), "invalid-mount")
    return ["--mount", f"type=bind,src={absolute},dst={destination},readonly"]


def run(gate, args, work):
    uid, gid = os.getuid() or 1000, os.getgid() or 1000
    runtime = EXTENSIONS[args.package]["runtime"]
    image = PYTHON if runtime == "python-node" else RUNNER
    gate.verify_image(image, amd64=True)
    shim = work / "python3"
    shim.write_text('#!/bin/sh\nexec /usr/local/bin/python3 -IB "$@"\n')
    shim.chmod(0o555)
    mounts = []
    for path, target in [(args.previous, "/previous"), (args.target, "/target"),
                         (args.previous_scripts, "/previous-scripts"), (args.target_scripts, "/target-scripts"),
                         (Path(__file__), "/exercise.py"), (probe_file(args.package), "/adapter.py"),
                         (shim, "/usr/bin/python3")]:
        mounts.extend(mount(path, target))
    common = ["--network", "none", "--platform", "linux/amd64", "--user", f"{uid}:{gid}"]
    if runtime == "python-node":
        gate.verify_image(NODE, amd64=True)
        # This client reads only the executable of the pinned official image.
        node = work / "node"
        with gate.container(*common, "--entrypoint", "/bin/sleep", NODE, "120") as source:
            gate.docker("cp", source + ":/usr/local/bin/node", str(node), timeout=90)
        check(not node.is_symlink() and node.is_file(), "node")
        node.chmod(0o555)
        mounts.extend(mount(node, "/node"))
    if runtime == "unix-user":
        passwd = work / "passwd"
        passwd.write_text(f"root:x:0:0:root:/root:/bin/false\nsspks:x:{uid}:{gid}:Upgrade test:/tmp:/bin/false\n")
        passwd.chmod(0o444)
        mounts.extend(mount(passwd, "/etc/passwd"))
    with gate.container(*common, *mounts, "--tmpfs", "/var/packages:rw,nosuid,nodev,noexec,mode=1777,size=16m",
                        "--env", "SSPKS_TEST=isolated", "--env", "SSPKS_TARGET_VERSION=" + args.version,
                        "--env", "SSPKS_CLEANUP=" + args.cleanup,
                        "--entrypoint", "/bin/sleep", image, "870",
                        scratch="/tmp:rw,nosuid,nodev,exec,mode=1777,size=1536m") as container:
        result = gate.docker("exec", container, "/usr/local/bin/python3", "-IBS", "/exercise.py",
                             "--inside", timeout=810)
        if re.fullmatch(r"[a-z0-9_]{1,16}-[a-z0-9-]{1,55}", result):
            raise ValueError(result)
        check(result == "passed", "application-check")


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--package", choices=PROBES, required=True)
    parser.add_argument("--version", required=True)
    parser.add_argument("--cleanup", required=True, choices=("0", "1"))
    for name in ("previous", "previous-scripts", "target", "target-scripts"):
        parser.add_argument("--" + name, required=True, type=Path)
    args = parser.parse_args()
    check(re.fullmatch(r"[0-9]+(?:[._-][0-9]+)+", args.version), "invalid-version")
    location = HERE if (HERE / "platform.jar").exists() else HERE.parent / "deploy/bookorbit"
    gate = load(location / "verify_schema_upgrade.py")
    try:
        with gate.cancel_on_term(), tempfile.TemporaryDirectory(prefix="exercise-") as temp:
            run(gate, args, Path(temp))
    except gate.Refused as exc:
        if "inspect" in str(exc) or "image" in str(exc):
            raise SystemExit("验收镜像未就绪，请检查受信镜像摘要及 amd64 架构。") from None
        raise SystemExit("升级演练容器运行失败，请检查本机 Docker 和资源限制。") from None
    except (ValueError, OSError, subprocess.SubprocessError) as exc:
        code = str(exc) if type(exc) is ValueError and re.fullmatch("[a-z0-9-]{1,64}", str(exc)) else "runner"
        raise SystemExit("应用升级演练未通过，检查点 " + code) from None


if __name__ == "__main__":
    if sys.argv[1:] == ["--inside"]:
        exercise()
    else:
        main()
