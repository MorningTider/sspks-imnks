"""Adapt a local buildx client invocation inside the step container, without editing its source."""
from __future__ import annotations

import base64
import os
from pathlib import Path
import re
import shlex
import stat
import subprocess
import sys
import tempfile


_CONTEXT = "sspks-pnpm"
_MOUNT = "--mount=type=bind,from=sspks-pnpm,target=/sspks-pnpm,readonly"
_BOOL = {"--check", "--help", "-h", "--load", "--no-cache", "--pull", "--push", "--quiet", "-q",
         "--rm", "--force-rm"}
_RUN = re.compile(r"([ \t]*RUN[ \t]+)((?:--[a-z-]+=\S+[ \t]+)*)(.*)", re.I)
_INSTALL = re.compile(r"((?:if\s+.+;\s*fi\s*&&\s*)?)(pnpm[ \t]+.+)")
_REGISTRY = re.compile(r"\b(?:p?npm_(?:config_)?registry|npm_config_userconfig)\b|"
                       r"(?:--(?:config\.)?|:|\s)registry(?:=|\s)|\bconfig\s+set\s+registry\b", re.I)
_CONFIG = re.compile(r"(?im)^\s*(?:@[^:\s]+:)?registr(?:y|ies)\s*[:=]")
_LIMIT = 1024 * 1024


def local_input(args):
    """Return the client-local Dockerfile, context and arguments without the file selector."""
    if args[:2] != ["buildx", "build"]:
        return None
    context = recipe = None
    extra = []
    conflict = False
    index = 2
    while index < len(args):
        start = index
        option, equals, value = args[index].partition("=")
        index += 1
        if option == "--":
            return None
        if not option.startswith("-"):
            if context is not None:
                return None
            context = args[start]
        elif option not in _BOOL and not equals:
            if option.startswith("-f") and option != "-f":
                option, value = "-f", option[2:]
            elif index < len(args):
                value = args[index]
                index += 1
            else:
                return None
        if option in ("--file", "-f"):
            if recipe is not None or not value or value == "-":
                return None
            recipe = value
            continue
        if option == "--network" and value not in ("none", "default"):
            return None
        if option == "--build-arg" and _REGISTRY.search(value):
            return None
        if option == "--build-context" and value.partition("=")[0].strip().lower().removesuffix(":latest") == _CONTEXT:
            conflict = True
        extra.extend(args[start:index])
    if not context or "://" in context:
        return None
    root = Path(context).resolve()
    if not root.is_dir():
        return None
    # Explicit -f paths are relative to the client working directory, not the context.
    return root, Path(recipe) if recipe else root / "Dockerfile", extra, conflict


def _frozen(command):
    # Adapt one literal command only. Never forward a surrounding shell program to the runner.
    if re.search(r"[;&|<>()\x60#]", command):
        return False
    try:
        words = shlex.split(command)
    except ValueError:
        return False
    index = 1
    while index < len(words):
        if words[index] in ("--filter", "-F"):
            index += 2
        elif words[index].startswith("--filter="):
            index += 1
        else:
            break
    flags = words[index+1:]
    return (words[index:index+1] == ["install"]
            and [v for v in flags if "frozen-lockfile" in v] in (["--frozen-lockfile"], ["--frozen-lockfile=true"])
            and "--" not in flags)


def rewrite(text):
    """Change only the frozen install RUN. Keep all other instructions byte-for-byte."""
    if ("<<" in text or re.search(r"(?im)^\s*#\s*escape\s*=", text)
            or any(_REGISTRY.search(line) for line in text.splitlines() if not line.lstrip().startswith("#"))):
        return None
    result = []
    changed = False
    lines = iter(text.splitlines(keepends=True))
    for line in lines:
        if line.lstrip().startswith("#"):
            result.append(line)
            continue
        group = [line]
        while group[-1].rstrip("\r\n").endswith("\\"):
            following = next(lines, None)
            if following is None or following.lstrip().startswith("#"):
                return None
            group.append(following)
        original = "".join(group)
        logical = re.sub(r"\\\r?\n", "", original).rstrip("\r\n")
        instruction = _RUN.fullmatch(logical)
        install = instruction and _INSTALL.fullmatch(instruction[3])
        if not install or not _frozen(install[2]):
            result.append(original)
            continue
        options = instruction[2]
        networks = [item for item in options.split() if item.lower().startswith("--network=")]
        if networks and networks != ["--network=none"]:
            return None
        if not networks:
            options += "--network=none "
        encoded = base64.b64encode(install[2].encode()).decode("ascii")
        ending = original[len(original.rstrip("\r\n")):]
        result.append(f"{instruction[1]}{options}{_MOUNT} {install[1]}node /sspks-pnpm/runner.cjs {encoded}{ending}")
        changed = True
    if not changed:
        return None
    if _CONTEXT in text.lower():
        raise ValueError("The Dockerfile already references the reserved pnpm build context or mount.")
    return "".join(result)


def _read(path):
    fd = os.open(path, os.O_RDONLY | os.O_NOFOLLOW | os.O_NONBLOCK)
    with os.fdopen(fd, "rb") as stream:
        meta = os.fstat(fd)
        if not stat.S_ISREG(meta.st_mode) or meta.st_size > _LIMIT:
            raise ValueError("Expected a regular local build input no larger than 1 MiB.")
        data = stream.read(_LIMIT + 1)
        if len(data) != meta.st_size:
            raise ValueError("Local build input changed during preparation.")
        return data


def _custom_registry(root):
    for name in (".npmrc", "pnpm-workspace.yaml"):
        try:
            if _CONFIG.search(_read(root / name).decode()):
                return True
        except FileNotFoundError:
            continue
        except (OSError, ValueError):
            return True
    return False


def run(cli, args):
    def original():
        return subprocess.run([cli, *args]).returncode

    selected = local_input(args)
    if not selected:
        return original()
    root, recipe, extra, conflict = selected
    if not recipe.is_file() or recipe.is_symlink():
        return original()
    try:
        text = _read(recipe).decode()
    except (UnicodeError, ValueError):
        return original()
    replacement = rewrite(text)
    if not replacement or _custom_registry(root):
        return original()
    if conflict:
        raise ValueError("A build context named sspks-pnpm already exists.")
    if Path("/tmp").resolve().is_relative_to(root):
        raise ValueError("Cannot stage a private Dockerfile outside this build context.")
    with tempfile.TemporaryDirectory(dir="/tmp", prefix="sspks-buildx-") as directory:
        staged = Path(directory) / "Dockerfile"
        staged.write_bytes(replacement.encode())
        # A Dockerfile-specific ignore file takes precedence over the context's .dockerignore.
        ignore = Path(str(recipe) + ".dockerignore")
        if ignore.exists() or ignore.is_symlink():
            Path(str(staged) + ".dockerignore").write_bytes(_read(ignore))
        print("Using verified pnpm inputs for a frozen BuildKit install.", file=sys.stderr)
        return subprocess.run([cli, "buildx", "build", "--file", str(staged),
                               "--build-context", "sspks-pnpm=/sspks-pnpm", *extra]).returncode


if __name__ == "__main__":
    try:
        sys.exit(run(sys.argv[1], sys.argv[2:]))
    except (OSError, ValueError) as error:
        print(f"BuildKit pnpm adapter: {error}", file=sys.stderr)
        sys.exit(2)
