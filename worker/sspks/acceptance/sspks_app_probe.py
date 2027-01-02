"""Run a trusted declarative exercise on two read-only, untrusted Linux payloads."""
import argparse
from contextlib import contextmanager
from contextvars import ContextVar
import importlib.util
import json
import os
from pathlib import Path
import re
import subprocess
import sys
import tempfile


# Candidate files and project API requests cannot add or select executable modules.
if Path(__file__) != Path("/exercise.py"):
    if not __package__:
        sys.path.insert(0, str(Path(__file__).resolve().parents[2]))
    from sspks.acceptance import sspks_probe_pg, sspks_probe_steps
    from sspks.config.registry import load_config
MODULES = ("sspks_probe_http.py", "sspks_probe_steps.py", "sspks_probe_pg.py")


def extensions(source):
    profiles = source["profiles"]
    rules = {}
    for package, name in source["bindings"].items():
        spec = profiles[name]
        if spec.get("platform", "linux/amd64") not in ("linux/amd64", "linux/arm64"):
            raise ValueError("Unsupported verification platform")
        if (not re.fullmatch(r"[a-zA-Z0-9_][a-zA-Z0-9_.-]{0,127}", package)
                or "module" in spec or spec["phase"] not in {"build", "verify"}
                or spec["runtime"] not in {"standard", "unix-user"}):
            raise ValueError("invalid extension inventory")
        for key in ("runnerImage", "nodeImage"):
            if key in spec and not re.fullmatch(r"sha256:[a-f0-9]{64}", spec[key]):
                raise ValueError("use a locally reviewed image digest")
        if ("node" in spec.get("aliases", {}).values()) != ("nodeImage" in spec):
            raise ValueError("incomplete runtime alias")
        if "postgres" in spec:
            if spec["runtime"] != "unix-user" or "http" in spec:
                raise ValueError("invalid cluster exercise")
            sspks_probe_pg.validate(spec["postgres"])
        else:
            groups = spec["http"]["groups"]
            if not all(groups.get(key) for key in ("seed", "verify", "restart", "restore")) or not spec["backup"]:
                raise ValueError("incomplete service exercise")
            sspks_probe_steps.validate(spec)
        rules[package] = spec
    return rules


CONFIGURATION = {} if Path(__file__) == Path("/exercise.py") else load_config()[1]
EXTENSIONS = {} if Path(__file__) == Path("/exercise.py") else extensions(CONFIGURATION)
# A different runner must be pinned in the trusted profile for other architectures.
RUNNER = "sha256:44cf1793efa7c7a476bb0f2cff81443f4a072c90c1cb127e2924933daa3e8c64"
HERE = Path(__file__).resolve().parent
_ACTIVE = ContextVar("acceptance_profiles", default=None)


@contextmanager
def bind(configuration):
    """A task never mutates the module defaults used by another verification."""
    token = _ACTIVE.set((configuration, extensions(configuration)))
    try:
        yield
    finally:
        _ACTIVE.reset(token)


def active_configuration():
    active = _ACTIVE.get()
    return active[0] if active is not None else CONFIGURATION


def active_extensions():
    active = _ACTIVE.get()
    return active[1] if active is not None else EXTENSIONS


def load(path):
    spec = importlib.util.spec_from_file_location("upgrade_probe", path)
    module = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(module)
    return module


def check(condition, reason):
    if not condition:
        raise ValueError(reason)


def diagnostic(exc):
    """Only built-in categories and locations in trusted, mounted modules may leave Docker."""
    if isinstance(exc, ValueError) and re.fullmatch(r"(?:probe|pg)-[a-z0-9-]{1,55}", str(exc)):
        return str(exc)
    category = next((kind.__name__.lower() for kind in
                     (FileNotFoundError, FileExistsError, PermissionError, OSError, subprocess.TimeoutExpired,
                      KeyError, IndexError, TypeError, ValueError, AttributeError, ImportError, RuntimeError)
                     if isinstance(exc, kind)), "exception")
    source = "exercise"
    line = 0
    frame = exc.__traceback__
    while frame is not None:
        location = Path(frame.tb_frame.f_code.co_filename)
        if location.name in (*MODULES, "exercise.py", "sspks_app_probe.py"):
            source = location.stem.removeprefix("sspks_probe_").removeprefix("sspks_")
            line = frame.tb_lineno
        frame = frame.tb_next
    return f"probe-{source.replace('_', '-')}-{line}-{category}"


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
            # Consume the isolated runner's input before any candidate program starts.
            package, profile = json.load(sys.stdin.buffer)
            roots = (Path("/previous"), Path("/target"), state)
            if "postgres" in profile:
                load(Path("/sspks_probe_pg.py")).run(*roots, profile["postgres"])
            else:
                sys.modules["sspks_probe_http"] = load(Path("/sspks_probe_http.py"))
                load(Path("/sspks_probe_steps.py")).Exercise(package, profile, *roots).run()
        except Exception as exc:
            os.write(result, diagnostic(exc).encode())
            return
    os.write(result, b"passed")


def mount(path, destination):
    absolute = path.resolve(strict=True)
    check(not path.is_symlink() and not any(c in str(absolute) for c in ',\n\r"'), "invalid-mount")
    return ["--mount", f"type=bind,src={absolute},dst={destination},readonly"]


def run(gate, args, work):
    uid, gid = os.getuid() or 1000, os.getgid() or 1000
    spec = active_extensions()[args.package]
    image = spec.get("runnerImage", RUNNER)
    platform = spec.get("platform", "linux/amd64")
    gate.verify_image(image, platform=platform)
    shim = work / "python3"
    shim.write_text('#!/bin/sh\nexec /usr/local/bin/python3 -IB "$@"\n')
    shim.chmod(0o555)
    mounts = []
    for path, target in [(args.previous, "/previous"), (args.target, "/target"),
                         (args.previous_scripts, "/previous-scripts"), (args.target_scripts, "/target-scripts"),
                         (Path(__file__), "/exercise.py"),
                         *((HERE / name, "/" + name) for name in MODULES),
                         (shim, "/usr/bin/python3")]:
        mounts.extend(mount(path, target))
    common = ["--network", "none", "--platform", platform, "--user", f"{uid}:{gid}"]
    if node_image := spec.get("nodeImage"):
        gate.verify_image(node_image, platform=platform)
        # This client reads only the executable of the pinned official image.
        node = work / "node"
        with gate.container(*common, "--entrypoint", "/bin/sleep", node_image, "120") as source:
            gate.docker("cp", source + ":/usr/local/bin/node", str(node), timeout=90)
        check(not node.is_symlink() and node.is_file(), "node")
        node.chmod(0o555)
        mounts.extend(mount(node, "/node"))
    if spec["runtime"] == "unix-user":
        passwd = work / "passwd"
        passwd.write_text(f"root:x:0:0:root:/root:/bin/false\nsspks:x:{uid}:{gid}:Upgrade test:/tmp:/bin/false\n")
        passwd.chmod(0o444)
        mounts.extend(mount(passwd, "/etc/passwd"))
    with gate.container(*common, *mounts, "--tmpfs", "/var/packages:rw,nosuid,nodev,noexec,mode=1777,size=16m",
                        "--env", "SSPKS_TEST=isolated", "--env", "SSPKS_TARGET_VERSION=" + args.version,
                        "--env", "SSPKS_CLEANUP=" + args.cleanup,
                        "--env", "SSPKS_PREVIOUS_VERSION=" + (getattr(args, "previous_version", None) or args.version),
                        "--entrypoint", "/bin/sleep", image, "870",
                        scratch="/tmp:rw,nosuid,nodev,exec,mode=1777,size=1536m") as container:
        result = gate.docker("exec", "-i", container, "/usr/local/bin/python3", "-IBS", "/exercise.py",
                             "--inside", data=json.dumps([args.package, spec]), timeout=810)
        if re.fullmatch(r"[a-z0-9_]{1,16}-[a-z0-9-]{1,55}", result):
            raise ValueError(result)
        check(result == "passed", "application-check")


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--package", choices=active_extensions(), required=True)
    parser.add_argument("--version", required=True)
    parser.add_argument("--previous-version")
    parser.add_argument("--cleanup", required=True, choices=("0", "1"))
    for name in ("previous", "previous-scripts", "target", "target-scripts"):
        parser.add_argument("--" + name, required=True, type=Path)
    args = parser.parse_args()
    check(re.fullmatch(r"[0-9]+(?:[._-][0-9]+)+", args.version), "invalid-version")
    location = HERE.parent / "upgrade"
    gate = load(location / "verify_schema_upgrade.py")
    try:
        with gate.cancel_on_term(), tempfile.TemporaryDirectory(prefix="exercise-") as temp:
            run(gate, args, Path(temp))
    except gate.Refused as exc:
        if "inspect" in str(exc) or "image" in str(exc):
            raise SystemExit("验收镜像未就绪，请检查受信镜像摘要与声明的目标架构。") from None
        raise SystemExit("升级演练容器运行失败，请检查本机 Docker 和资源限制。") from None
    except (ValueError, OSError, subprocess.SubprocessError) as exc:
        code = str(exc) if type(exc) is ValueError and re.fullmatch("[a-z0-9-]{1,64}", str(exc)) else "runner"
        raise SystemExit("应用升级演练未通过，检查点 " + code) from None


if __name__ == "__main__":
    if sys.argv[1:] == ["--inside"]:
        exercise()
    else:
        main()
