"""Measure a trusted script runner and check the nested toolchain of a pinned source tree."""
from __future__ import annotations

import json
import re
import subprocess
import sys
from pathlib import PurePosixPath

from sspks.build.sspks_auto_dependencies import check, read_lock, remaining, toml
from sspks.runtime.sspks_core import worker_target_platform
from sspks.sources.sspks_images import inspect_cached_image


PROBES = {"bash": "bash --version", "git": "git --version", "python": "python3 --version",
          "docker": "docker --version", "buildx": "docker buildx version"}
MODES = {"shell": "script", "buildkit-shell": "buildkit"}
IMAGE_ID = re.compile(r"sha256:[0-9a-f]{64}")
VERSION = re.compile(r"[0-9]{1,8}(?:\.[0-9]{1,8}){0,3}")


def required_tools(stage):
    check(stage.get("executor") in MODES, "Expected a shell or BuildKit stage.")
    tools = {"bash"}
    if stage["executor"] == "buildkit-shell":
        tools.update(("docker", "buildx"))
    for name, executable in (("git", "git"), ("python", "python3")):
        if re.search(r"(?<![\w.-])" + executable + r"(?![\w.-])", stage["command"]):
            tools.add(name)
    return tools


def measure(image, tools):
    """Probe only fixed commands in an approved local image, never run input script text."""
    platform = worker_target_platform()
    check(IMAGE_ID.fullmatch(image), "Expected an approved local image ID.")
    info = inspect_cached_image(image)
    check(info and info[1] == image and info[2] == platform, "Runner image missing or wrong architecture.")
    probes = [name for name in PROBES if name in tools]
    command = "set -e\n" + "\n".join(
        'v=$(' + PROBES[name] + '); IFS= read -r line <<< "$v"; echo "$line"' for name in probes)
    result = subprocess.run(
        ["docker", "run", "--rm", "--pull=never", "--network=none", "--read-only",
         "--cap-drop=ALL", "--security-opt=no-new-privileges", "--user=65534:65534", "--pids-limit=64",
         "--memory=256m", "--platform", platform, "--entrypoint=/bin/bash", image, "-c", command],
        capture_output=True, text=True, timeout=30)
    lines = result.stdout.splitlines()
    check(result.returncode == 0 and len(lines) == len(probes), "Missing script tool in the approved runner.")
    versions = {}
    for name, line in zip(probes, lines):
        match = re.search(r"(?<![\d.])([0-9]{1,8}(?:\.[0-9]{1,8}){1,3})(?![\d.])", line)
        check(match, f"Cannot determine {name} version.")
        versions[name] = match[1]
    return versions


def plan(stages):
    """Generate just the lock fields for approval, without returning any command text."""
    measured = {}
    result = []
    for stage in stages:
        image = stage["image"]
        tools = required_tools(stage)
        key = image, tuple(sorted(tools))
        if key not in measured:
            measured[key] = measure(image, tools)
        lock = ";".join([worker_target_platform()] + [f"{k}={v}" for k, v in measured[key].items()])
        result.append(dict(stepKey=stage["stepKey"], image=image, autoToolchain=MODES[stage["executor"]],
                           toolchainLock=lock))
    return result


def bases(text):
    """Resolve literal Dockerfile ARG defaults and FROM aliases without a shell."""
    arguments = {}
    aliases = {"scratch"}
    for line in text.splitlines():
        arg = re.fullmatch(r"\s*ARG\s+([A-Za-z_]\w*)=(\S+)\s*", line, re.I)
        if arg:
            arguments[arg[1]] = arg[2].strip("'\"")
        match = re.fullmatch(r"\s*FROM\s+(?:--platform=\S+\s+)?(\S+)(?:\s+AS\s+([\w.-]+))?\s*", line, re.I)
        if not match:
            continue
        ref = match[1]
        variable = re.fullmatch(r"\$(?:\{(\w+)\}|(\w+))", ref)
        if variable:
            ref = arguments.get(variable[1] or variable[2], "")
        if ref.lower() not in aliases:
            yield ref
        if match[2]:
            aliases.add(match[2].lower())


def recipes(command, directory, read, list_files):
    """Look beside invoked build scripts for repository-managed Dockerfiles."""
    if re.search(r"^\s*FROM\s+", command, re.I | re.M):
        yield "inline", command
    dirs = {directory}
    for path in re.findall(r"(?:^|\s)([\w./-]{1,250}\.(?:py|sh))(?=\s|$)", command):
        parts = PurePosixPath(path)
        if not parts.is_absolute() and ".." not in parts.parts and len(dirs) < 8:
            dirs.add(str(PurePosixPath(directory) / parts.parent))
    for folder in sorted(dirs):
        for name in list_files(folder):
            yield str(PurePosixPath(folder) / name), read(folder, name)


def compatible(version, requirement):
    """Reject only provably disjoint simple ranges. A tag like 3.14 covers every 3.14.x."""
    if not VERSION.fullmatch(version) or not isinstance(requirement, str):
        return None
    pieces = tuple(map(int, version.split(".")))
    pad = max(0, 3 - len(pieces))
    low, high = pieces + (0,) * pad, pieces + (10**8,) * pad
    clauses = re.split(r"[,\s]+", requirement.strip())
    comparisons = [re.fullmatch(r"(>=|<=|==|>|<|=)?(\d{1,8}(?:\.\d{1,8}){0,2})", c) for c in clauses]
    if not all(comparisons):
        return None
    for match in comparisons:
        op, value = match.groups()
        target = tuple(map(int, value.split(".")))
        bound = target + (0,) * (3 - len(target))
        if ((op == ">=" and high < bound) or (op == ">" and high <= bound)
                or (op == "<" and low >= bound) or (op == "<=" and low > bound)
                or (op in (None, "=", "==") and pieces[:len(target)] != target[:len(pieces)])):
            return False
    return True


def inspect_source(pipeline, workspace, commit, environment, deadline, log, *, task=None):
    tree = environment.get("SPK_WORKER_VERIFIED_TREE") or commit
    empty = environment.get("SPK_WORKER_EMPTY_SOURCE") == "1"

    def read(directory, name):
        if not empty:
            return read_lock(workspace, tree, directory, name, environment, deadline)

    def list_files(directory):
        if empty:
            return []
        prefix = "" if directory in ("", ".") else directory.rstrip("/") + "/"
        env = {"PATH": environment["PATH"], "GIT_CONFIG_GLOBAL": "/dev/null", "GIT_CONFIG_NOSYSTEM": "1",
               "GIT_NO_REPLACE_OBJECTS": "1", "GIT_LITERAL_PATHSPECS": "1", "HOME": str(workspace)}
        args = ["git", "-C", str(workspace), "ls-tree", "-z", "--name-only", tree, "--"]
        if prefix:
            args.append(prefix)
        result = subprocess.check_output(args, timeout=remaining(deadline), env=env, stderr=subprocess.DEVNULL)
        leaves = (path.removeprefix(prefix.encode()) for path in result.split(b"\0"))
        names = [n.decode("ascii") for n in leaves
                 if re.fullmatch(rb"(?:[\w.-]{1,100}\.)?Dockerfile(?:\.[\w.-]{1,100})?", n, re.I)]
        check(len(names) <= 16, "Too many adjacent Dockerfiles to inspect.")
        return names

    result = list(pipeline["stages"])
    for index, stage in enumerate(result):
        check("_dockerfilePlan" not in stage, "Dockerfile plans cannot be specified by a pipeline.")
        if stage.get("autoToolchain") != "buildkit":
            continue
        if task:
            from sspks.build.sspks_dockerfile import adapt
            stage = adapt(task, stage, index+1, read, environment, log, deadline)
            result[index] = stage
        overlay = stage.get("_dockerfilePlan")
        directory = stage["workDirectory"] or "."
        versions = {}
        for origin, recipe in recipes(stage["command"], directory, read, list_files):
            if overlay and origin in overlay.files:
                recipe = overlay.files[origin][1]
            for ref in dict.fromkeys(bases(recipe)):
                if overlay:
                    ref = overlay.origins.get(ref, ref)
                image = re.fullmatch(r"([\w./:-]{1,240})@sha256:([a-f0-9]{64})", ref)
                if not image:
                    log(f"{origin}: dynamic or unpinned base, no digest inferred.")
                    continue
                public = re.fullmatch(r"(?:(?:docker\.io/)?library/)?[a-z0-9-]+(?::[\w.-]+)?", image[1])
                label = ref if public else "sha256:" + image[2]
                log(f"{origin}: pinned base {label}")
                tag = re.fullmatch(r"(?:(?:docker\.io/)?library/)?(node|python|golang|rust|maven|gradle):"
                                   r"([0-9]+(?:\.[0-9]+){0,3})(?:-.*)?", image[1])
                if tag:
                    versions.setdefault(tag[1], set()).add(tag[2])
        for name, choices in versions.items():
            if len(choices) != 1:
                continue
            version = next(iter(choices))
            constraint = None
            if name == "python" and (manifest := read(directory, "pyproject.toml")):
                constraint = toml(manifest).get("project", {}).get("requires-python")
            if name == "node" and (manifest := read(directory, "package.json")):
                constraint = (json.loads(manifest).get("engines") or {}).get("node")
            if constraint:
                match = compatible(version, constraint)
                check(match is not False, f"{name} image {version} conflicts with the pinned source manifest.")
                log(f"{name} {version}: " + ("range overlaps" if match else "complex range delegated to build tools"))
    return result


if __name__ == "__main__":
    json.dump(plan(json.load(sys.stdin)), sys.stdout)
