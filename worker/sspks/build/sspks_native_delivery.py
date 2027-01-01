"""Plan native builds from local manifests. No project code runs on the host."""
from __future__ import annotations

from pathlib import Path
import re

from sspks.build.sspks_auto_dependencies import toml
from sspks.build.sspks_requirements import _manifests
from sspks.build.sspks_versions import matches


_NAME = r"[A-Za-z0-9_][A-Za-z0-9_.-]{0,126}"


def _name(value):
    if not isinstance(value, str) or not re.fullmatch(_NAME, value):
        raise ValueError("Expected one literal native target name.")
    return value


def _read(path):
    if path.is_symlink():
        raise ValueError("Native manifests and entry files must be regular files.")
    if not path.is_file():
        return ""
    if path.stat().st_size > 2 * 1024 * 1024:
        raise ValueError("Native manifest or entry file exceeds analysis limit.")
    return path.read_text(encoding="utf-8")


def _folders(path):
    if not path.is_dir() or path.is_symlink():
        return []
    return sorted(d for d in path.iterdir() if d.is_dir() and not d.is_symlink()
                  and re.fullmatch(_NAME, d.name))


def _go_main(path):
    sources = [_read(f) for f in sorted(path.glob("*.go"))
               if not f.name.endswith("_test.go") and not f.name.startswith(("_", "."))]
    code = "\n".join(s for s in sources if re.search(r"(?m)^package\s+main\b", s))
    return code if re.search(r"(?m)^func\s+main\s*\(\s*\)", code) else ""


def _requirements(path, tool):
    requirements = []
    _manifests({tool}, lambda filename: _read(path / filename),
               lambda _, value: requirements.append(value))
    return requirements


def _go(path, manifest):
    target = "."
    code = _go_main(path)
    if not code:
        candidates = [(d, src) for d in _folders(path / "cmd")
                      if not (d / "go.mod").exists() and (src := _go_main(d))]
        if not candidates:
            return None
        if len(candidates) > 1:
            raise ValueError("Multiple Go commands require an explicit target.")
        directory, code = candidates[0]
        target = "./cmd/" + directory.name
    # In a multi-module repository prefer an independent HTTP service with a
    # root route and no apparent client calls. Only an actual offline probe
    # can confirm this heuristic.
    offline_http = bool(
        re.search(r'http\.Handle(?:Func)?\s*\(\s*"/"', code)
        and re.search(r'http\.ListenAndServe\s*\(', code)
        and not re.search(r'http\.(?:Head|Get|Post|NewRequest|DefaultClient|Client)\b', code)
        and not re.search(r'(?m)^\s*(?:require|replace)\s', manifest)
    )
    rules = _requirements(path, "go")
    result = dict(tool="go", image="golang", kind="binary", name="program", command="sspks:go-binary",
                  target=target, offline_http=offline_http, requirements=rules)
    floors = [rule[2:] for rule in rules if rule.startswith(">=")]
    if floors:
        result["minimum_go"] = max(floors, key=lambda v: tuple(map(int, v.split("."))))
    return result


def _rust(path, manifest):
    doc = toml(manifest)
    package = doc.get("package")
    if not package:
        return None
    targets = {_name(entry["name"]) for entry in doc.get("bin", [])}
    src = path / "src"
    if src.is_symlink() or (src / "bin").is_symlink():
        raise ValueError("Rust target directory cannot be a symlink.")
    if package.get("autobins", True):
        if (src / "main.rs").is_file():
            targets.add(_name(package["name"]))
        targets.update(_name(f.stem) for f in (src / "bin").glob("*.rs") if not f.is_symlink())
        targets.update(d.name for d in _folders(src / "bin") if (d / "main.rs").is_file())
    if not targets:
        return None
    name = package.get("default-run")
    if name is None and len(targets) == 1:
        name = next(iter(targets))
    if name not in targets:
        raise ValueError("Select a single Cargo binary or declare package.default-run.")
    if not (path / "Cargo.lock").is_file():
        raise ValueError("Native Cargo builds require a checked-in Cargo.lock.")
    return dict(tool="cargo", image="rust", kind="binary", name=name,
                requirements=_requirements(path, "rust"))


def _autotools(path, configure):
    programs = re.findall(r'(?m)^bin_PROGRAMS\s*=\s*([^#\n]+)', _read(path / "Makefile.am"))
    if len(programs) != 1:
        return None
    modules = []
    for declaration in re.findall(r"AC_CONFIG_SUBDIRS\s*\(\s*\[?([^\])]+)", configure):
        for target in declaration.split():
            for part in target.split("/"):
                _name(part)
            sub = path / target
            if any(d.is_symlink() for d in (sub, *sub.parents) if d == path or path in d.parents):
                raise ValueError("Submodule target cannot contain symlinks.")
            if not (sub / "configure.ac").is_file() and not (sub / "configure").is_file():
                modules.append(target)
    return dict(tool="native", image="native", kind="binary", system="autotools",
                name=_name(programs[0].strip()), modules=modules)


def _cmake(path, manifest):
    # Single-file libraries can use their public header even when CMake is
    # unavailable. Never infer a multi-source project from an arbitrary .c.
    project = re.search(r'(?im)^\s*project\s*\(\s*"?(' + _NAME + r')(?=["\s)])', manifest)
    if not project or not re.search(r"(?im)^\s*add_library\s*\(", manifest):
        return None
    name = project[1]
    header = path / (name + ".h")
    source = path / (name + ".c")
    if not header.is_file() or header.is_symlink():
        return None
    if source.is_file() and not source.is_symlink() and re.search(
            r'(?im)^\s*set\(sources\s+"?' + re.escape(source.name) + r'"?\s*\)', manifest):
        kind = "library"
    elif not source.exists() and re.search(r"(?im)^\s*add_library\([^\n]*\sINTERFACE\s*\)", manifest):
        kind = "header"
    else:
        return None
    return dict(tool="native", image="native", kind=kind, system="cmake", name=name)


def _candidate(path):
    if manifest := _read(path / "go.mod"):
        return _go(path, manifest)
    if manifest := _read(path / "Cargo.toml"):
        return _rust(path, manifest)
    if manifest := _read(path / "configure.ac"):
        return _autotools(path, manifest)
    if manifest := _read(path / "CMakeLists.txt"):
        return _cmake(path, manifest)
    if manifest := _read(path / "Makefile"):
        rule = re.search(r"(?m)^all\s*:[ \t]*(" + _NAME + r")[ \t]*$", manifest)
        if rule and re.search(r"(?m)^" + re.escape(rule[1]) + r"\s*:", manifest):
            return dict(tool="native", image="native", kind="binary", system="make", name=rule[1])
    return None


def plan(src: Path):
    """Identify one unambiguous executable or library in an isolated checkout."""
    root = _candidate(src)
    if root:
        return dict(root, dir=".")
    choices = [dict(choice, dir=d.name) for d in _folders(src)
               if (d / "go.mod").is_file() and (choice := _candidate(d))]
    if len(choices) > 1:
        independent = [c for c in choices if c.get("offline_http")]
        if len(independent) != 1:
            raise ValueError("Multiple runnable native modules require an explicit selection.")
        return independent[0]
    return choices[0] if choices else None


def prepare(ctx):
    """Use the Worker lockfile resolver and pinned public gitlink loader."""
    spec = ctx.plan
    if spec["tool"] in ("go", "cargo"):
        compiler = "rust" if spec["tool"] == "cargo" else "go"
        if spec.get("requirements") and not matches(ctx.versions[compiler], spec["requirements"]):
            raise ValueError(f"Selected {compiler} does not satisfy the project manifest.")
        folder = ctx.stage(spec["tool"])
        if folder:
            folder.replace(ctx.deps)
    for rel in spec.get("modules", []):
        ctx.submodule(str(Path(spec["dir"]) / rel))


def _cpp_probe(name, directory):
    """Use a public default-constructible class with an explicit ready predicate."""
    header = _read(directory / (name + ".h"))
    namespace = re.search(r"(?m)^namespace\s+(\w+)\s*\{", header)
    constructor = re.search(
        r"(?m)^  ([A-Z][a-zA-Z0-9_]*)\(\);\s*(?:(?:virtual )?~\1\(\);\s*)?"
        r"(?:virtual )?bool (is_valid|valid|good|ready)\(\) const;", header)
    if not namespace or not constructor or not re.fullmatch("[a-zA-Z_][a-zA-Z_0-9]*", namespace[1]):
        raise ValueError("C++ header requires a custom runtime probe.")
    return f"""g++ -std=c++17 -pthread -x c++ - -o /tmp/native-probe <<'CPP'
#include "{name}.h"
int main() {{
    {namespace[1]}::{constructor[1]} instance;
    return instance.{constructor[2]}() ? 0 : 1;
}}
CPP
/tmp/native-probe
echo 'C++ public instance check passed'
echo "$SPK_TRIAL_PROOF"
"""


def build(ctx):
    """Return a script to be executed in the offline, unprivileged build container."""
    spec = ctx.plan
    name = _name(spec["name"])
    out = "/output/verified"
    if spec["tool"] == "go":
        target = spec["target"]
        if target != "." and not re.fullmatch(r"\./cmd/" + _NAME, target):
            raise ValueError("Invalid Go command path.")
        return f"""export GOTOOLCHAIN=local GOENV=off GOWORK=off GOVCS='*:off' GOPROXY=file:///deps/go
export GOMODCACHE=/output/go-modules GOCACHE=/output/go-build GOMAXPROCS=2
go build -mod=readonly -buildvcs=false -trimpath -p 2 -o {out}/{name} {target}
"""
    if spec["tool"] == "cargo":
        return f"""export CARGO_HOME=/output/cargo CARGO_TARGET_DIR=/output/rust-target
export CARGO_PROFILE_DEV_DEBUG=0 CARGO_INCREMENTAL=0 CARGO_NET_OFFLINE=true
mkdir "$CARGO_HOME"
cat > "$CARGO_HOME/config.toml" <<'CONFIG'
[source.crates-io]
replace-with = "locked"
[source.locked]
directory = "/deps/vendor"
CONFIG
cargo build --frozen --offline --bin {name} -j 2
install -m755 "$CARGO_TARGET_DIR/debug/{name}" {out}/{name}
"""
    if spec["kind"] == "library":
        return f"""gcc -O2 -fPIC -shared {name}.c -Wl,-z,defs -lm -o {out}/lib{name}.so
install -m644 {name}.h {out}/
"""
    if spec["kind"] == "header":
        return f"""g++ -pthread -std=c++17 -x c++ -fsyntax-only {name}.h
install -m644 {name}.h {out}/
"""
    if spec["system"] == "autotools":
        script = """autoreconf -fi
./configure --disable-maintainer-mode --disable-shared
make -j2
"""
    elif spec["system"] == "make":
        script = f"make -B -j2 {name}\n"
    else:
        raise ValueError("Unsupported native build system.")
    return script + f"test -x ./{name} && test ! -L ./{name} || exit 1\ninstall -m755 ./{name} {out}/{name}\n"


_PROGRAM_PROBE = r'''def _exercise_program(binary, standalone):
    """Exercise a packaged binary with no project imports."""
    import http.client
    import json
    from pathlib import Path
    import re
    import secrets
    import subprocess
    import tempfile
    import time

    def run(*args, data="", help_text=False):
        result = subprocess.run([binary, *args], input=data, encoding="utf-8", errors="replace",
                                stdout=subprocess.PIPE, stderr=subprocess.STDOUT, timeout=12)
        if not help_text:
            result.check_returncode()
        elif result.returncode not in (0, 1, 2):
            raise RuntimeError("Program did not respond to help")
        return result.stdout

    help_page = run("--help", help_text=True)
    if not re.search(r"(usage|options|flags|commands)\b", help_page, re.I):
        raise RuntimeError("Executable has no recognizable help")
    # Select a file-serving subcommand only when both its advertised purpose
    # and the available address and root flags indicate a standalone server.
    commands = re.findall(r"(?im)^\s*([a-z][a-z0-9_-]*)[ \t]+[^\n]*?\bfile server\b", help_page)
    command = []
    if len(commands) == 1:
        detail = run(commands[0], "--help", help_text=True)
        if "--listen" in detail and "--root" in detail:
            command, help_page = commands, detail

    def flag(*names):
        for name in names:
            match = re.search(r"(?<![\w-])(-{1,2}" + re.escape(name) + r")(?![\w-])", help_page)
            if match:
                return match[1]
        return None

    nonce = secrets.token_hex(12)
    print("Trial challenge", nonce, flush=True)
    port = str(18000 + secrets.randbelow(20000))
    address = "127.0.0.1"
    public = Path(tempfile.mkdtemp())
    (public / nonce).write_text(nonce)
    listener = flag("listen", "addr", "address", "bind")
    root = flag("root", "directory", "docroot")
    bind = flag("interfaces", "interface", "addr", "bind-ip", "bind", "host")
    if standalone and listener:
        command.extend([listener, address + ":" + port])
    elif root and listener and not flag("port"):
        command.extend([root, str(public), listener, address + ":" + port])
    elif flag("port") and bind:
        command.extend(([root] if root else []) + [str(public), bind, address, flag("port"), port])
    elif standalone or command or flag("port") and root:
        raise RuntimeError("Detected service requires a specific local binding")
    else:
        # CLI probes use only advertised switches; never run commands taken
        # from README examples, and never provide an external destination.
        if not flag("version") or not run(flag("version")).strip():
            raise RuntimeError("Executable needs a functional probe")
        if flag("raw-output") and flag("null-input"):
            if run(flag("raw-output"), ".value", data='{"value":"' + nonce + '"}').strip() != nonce:
                raise RuntimeError("CLI JSON filter failed")
            print("CLI JSON filter verified")
        elif flag("plain") and flag("color"):
            if run(flag("plain"), flag("color") + "=never", str(public / nonce)).strip() != nonce:
                raise RuntimeError("CLI file output mismatch")
            print("CLI file output verified")
        elif re.search(r"(?im)^\s*report(?:\s|:)", help_page):
            description = run("report", "--help", help_text=True)
            if not (re.search(r"(?is)\bjson\b.{0,100}\bstdin\b", description) and
                    re.search(r"(?i)--?type\b[^\n]*\bjson\b", description)):
                raise RuntimeError("Report command requires a declared JSON stream and output type")
            # Only synthetic HTTP result data is supplied. Never issue requests
            # or copy an upstream example command line.
            records = [dict(seq=i, code=status, timestamp=f"2025-01-01T00:00:0{i}Z", latency=5000000)
                       for i, status in enumerate((200, 503))]
            data = "".join(json.dumps(item) + "\n" for item in records)
            result = json.loads(run("report", "--type=json", data=data))
            if (result.get("requests") != 2 or result.get("success") != 0.5
                    or result.get("status_codes") != {"200": 1, "503": 1}):
                raise RuntimeError("Offline report counters do not match synthetic input")
            print("CLI offline JSON report verified")
        else:
            raise RuntimeError("Executable needs a functional probe. Help and version alone are insufficient.")
        return

    for attempt in (1, 2):
        with subprocess.Popen([binary, *command], stdin=subprocess.DEVNULL,
                              stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL) as service:
            try:
                for _ in range(100):
                    if service.poll() is not None:
                        raise RuntimeError("HTTP service exited during startup")
                    connection = http.client.HTTPConnection(address, int(port), timeout=2)
                    try:
                        connection.request("GET", "/" + nonce)
                        response = connection.getresponse()
                        body = response.read(65536)
                        if response.status != 200 or nonce.encode() not in body:
                            raise RuntimeError("HTTP service did not serve the generated challenge")
                        print("HTTP", response.status, "challenge verified, start", attempt, flush=True)
                        break
                    except (ConnectionRefusedError, ConnectionResetError, TimeoutError):
                        time.sleep(0.1)
                    finally:
                        connection.close()
                else:
                    raise RuntimeError("HTTP service did not start")
            finally:
                if service.poll() is None:
                    service.terminate()
                    try:
                        service.wait(timeout=5)
                    except subprocess.TimeoutExpired:
                        service.kill()
                        service.wait()
                        raise RuntimeError("HTTP service did not stop")
    print("HTTP restart verified")
'''


def smoke(ctx):
    """Runtime validation consumes only the independently unpacked package."""
    spec = ctx.plan
    name = _name(spec["name"])
    if spec["kind"] == "header":
        return _cpp_probe(name, ctx.src / spec["dir"])
    if spec["kind"] == "library":
        return f"""python3 -IB - <<'PYLIB'
from ctypes import CDLL, c_char_p
from pathlib import Path
import re
lib = CDLL("./lib{name}.so")
header = Path("{name}.h").read_text()
symbols = re.findall(r"const\\s+char\\s*\\*\\s*\\)?\\s*([A-Za-z_][A-Za-z_0-9]*[Vv]ersion)\\(void\\)", header)
if len(symbols) != 1:
    raise ValueError("No unique public version function")
function = getattr(lib, symbols[0])
function.restype = c_char_p
function.argtypes = []
if not function():
    raise RuntimeError("Empty library version")
print("Public shared-library function verified")
import os
print(os.environ["SPK_TRIAL_PROOF"])
PYLIB
"""
    return ("python3 -IB - <<'PYAPP'\n" + _PROGRAM_PROBE
            + f"\n_exercise_program('./{name}', {bool(spec.get('offline_http'))})\nimport os\nprint(os.environ['SPK_TRIAL_PROOF'])\nPYAPP\n")
