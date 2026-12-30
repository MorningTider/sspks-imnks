"""Adapt literal BuildKit inputs in the per-step checkout, never in the approved recipe or Git tree."""
from __future__ import annotations

from dataclasses import dataclass
from functools import lru_cache
import hashlib
import json
import os
from pathlib import Path, PurePosixPath
import re
import shlex
import stat
import sys
import tempfile

if __name__ == "__main__":
    sys.path.insert(0, str(Path(__file__).resolve().parents[2]))

from sspks.build.sspks_auto_dependencies import check
from sspks.build.sspks_catalog import _official
from sspks.build.sspks_requirements import _manifests
from sspks.build.sspks_script_tools import compatible
from sspks.build.sspks_versions import matches
from sspks.runtime.sspks_core import DependencyArchiveError, worker_target_platform
from sspks.sources.sspks_images import buildkit_reference
from sspks.sources.sspks_resources import allowed_registries


# Only the image token of a simple FROM may change. Reject expansion, redirection and path traversal.
_PATH = re.compile(r"[a-zA-Z0-9._/-]{1,256}")
_STAGING = re.compile(r"\$(?:\{([a-zA-Z_]\w*)\}|([a-zA-Z_]\w*))")
_BUILD = re.compile(r"docker\s+(?:buildx\s+)?build\s+(.+)")
_HEREDOC = re.compile(r"""<<\s*(['"]?)([a-zA-Z_]\w{0,63})\1""")
_FROM = re.compile(r"[ \t]*FROM[ \t]+(?:--platform=(\S+)[ \t]+)?(\S+)(?:[ \t]+AS[ \t]+[\w.-]+)?[ \t]*", re.I)
_BASE = re.compile(r"((?:(?:docker\.io/)?library/|docker\.io/)?[a-z0-9-]+|mcr\.microsoft\.com/dotnet/sdk)"
                   r":([0-9]{1,8}(?:\.[0-9]{1,8}){0,3})(-[a-z0-9][a-z0-9.-]{0,72})?(?:@(sha256:[0-9a-f]{64}))?")
_JAVA = re.compile(r"(-eclipse-temurin-|-jdk)([0-9]{1,3})(-[a-z0-9.-]+)?")
_FILE = re.compile(r"(?:[\w.-]{1,100}\.)?Dockerfile(?:\.[\w.-]{1,100})?", re.I)
_LIMIT = 1024 * 1024


def _path(value):
    path = PurePosixPath(value)
    check(_PATH.fullmatch(value) and not path.is_absolute()
          and all(p.casefold() not in (".git", "..") for p in path.parts),
          "Dockerfile adaptation requires a literal relative checkout path.")
    return path


def _hash(data):
    return hashlib.sha256(data).hexdigest()


@dataclass(frozen=True)
class DockerfilePlan:
    """Not deserializable from the task JSON. Both trial and build use the same verified overlay."""
    files: dict
    fingerprint: str
    origins: dict

    def stage(self, workspace):
        if not self.files:
            return {}
        data = json.dumps(self.files, sort_keys=True).encode()
        fd, path = tempfile.mkstemp(dir=workspace, prefix="dockerfiles-")
        with os.fdopen(fd, "wb") as handle:
            handle.write(data)
        return {"SPK_WORKER_DOCKERFILE_PLAN": path, "SPK_WORKER_DOCKERFILE_HASH": _hash(data)}


def apply_checkout(root, path, digest):
    """Only called before any code runs in the new private checkout."""
    raw = path.read_bytes()
    check(_hash(raw) == digest, "Dockerfile plan changed.")
    for relative, (original, replacement) in json.loads(raw).items():
        name = _path(relative)
        target = root / name
        check(_FILE.fullmatch(name.name) and target.resolve(strict=True) == target,
              "Expected a Dockerfile without symlinks.")
        fd = os.open(target, os.O_RDWR | os.O_NOFOLLOW | os.O_NONBLOCK)
        with os.fdopen(fd, "r+b") as handle:
            info = os.fstat(handle.fileno())
            check(stat.S_ISREG(info.st_mode) and info.st_nlink == 1 and info.st_size <= _LIMIT
                  and _hash(handle.read()) == original, "Dockerfile checkout differs from the approved source.")
            handle.seek(0)
            handle.write(replacement.encode())
            handle.truncate()


def _build(line):
    """Accept only a literal local build context. Do not evaluate a shell or a Dockerfile."""
    match = _BUILD.fullmatch(line)
    if not match:
        return None
    args = shlex.split(match[1], comments=True)
    flag = None
    context = []
    platform = None
    recipe = None
    for arg in args:
        if flag:
            option, value = flag, arg
            flag = None
        elif arg.startswith("-") and arg != "-":
            option, equal, value = arg.partition("=")
            if not equal:
                if option not in ("--pull", "--no-cache", "--load", "--push", "--quiet", "-q", "--rm"):
                    flag = option
                continue
        else:
            context.append(arg)
            continue
        if option in ("-f", "--file"):
            check(recipe is None, "Ambiguous Dockerfile selection.")
            recipe = value
        elif option == "--platform":
            platform = value
    if len(context) != 1 or flag:
        return None
    if variable := _STAGING.fullmatch(context[0]):
        # A generated context is never read on the host. Match only the exact corresponding heredoc.
        if recipe is None:
            return PurePosixPath("$" + (variable[1] or variable[2])) / "Dockerfile", PurePosixPath("."), platform
        return None
    if not _PATH.fullmatch(context[0]):
        return None
    root = _path(context[0]) if context[0] != "-" else PurePosixPath(".")
    if recipe is None:
        recipe = "-" if context[0] == "-" else str(root / "Dockerfile")
    return _path(recipe), root, platform


def _recipes(command):
    """Locate directly consumed files and inline cat/docker heredocs. Leave other command text untouched."""
    files, inline = {}, {}
    lines = command.splitlines(keepends=True)
    index = 0
    while index < len(lines):
        line = lines[index].strip()
        index += 1
        if line.startswith("#"):
            continue
        while line.endswith("\\") and index < len(lines):
            line = line[:-1] + lines[index].rstrip()
            index += 1
        # A changed working directory would make further relative references ambiguous.
        if re.match(r"(?:cd|pushd|popd)\s", line):
            break
        match = _HEREDOC.search(line)
        if match:
            begin = index
            while index < len(lines) and lines[index].rstrip("\r\n") != match[2]:
                index += 1
            if index == len(lines):
                break
            header = (line[:match.start()] + line[match.end():]).strip()
            index += 1
            if cat := re.fullmatch(r'cat\s*>\s*("[^"]+"|[a-zA-Z0-9._/-]+)', header):
                dest = cat[1].strip('"')
                if not _FILE.fullmatch(PurePosixPath(dest).name):
                    continue
                variable = _STAGING.fullmatch(dest.removesuffix("/Dockerfile"))
                if variable:
                    name = PurePosixPath("$" + (variable[1] or variable[2])) / "Dockerfile"
                elif _PATH.fullmatch(dest):
                    name = _path(dest)
                else:
                    continue
                check(name not in inline and name not in files, "Ambiguous generated Dockerfile.")
                inline[name] = (begin, index-1)
                continue
            build = _build(header)
            if build and build[0].name == "-":
                inline[build[0]] = (begin, index-1)
        else:
            build = _build(line)
        if build:
            name, root, platform = build
            if name.name == "-" or _FILE.fullmatch(name.name):
                check(name not in files or (name.name != "-" and files[name] == (root, platform)),
                      "Dockerfile is used with ambiguous build contexts.")
                files[name] = (root, platform)
                check(len(files) <= 16, "Too many Dockerfile inputs.")
    return lines, files, inline


def _repository(name):
    if name.startswith("mcr.microsoft.com/"):
        return name
    return "docker.io/library/" + name.rsplit("/", 1)[-1]


def _choose(catalog, tool, repository, old, prefix, variant, specs):
    check(all(catalog.get(key) is True for key in ("allowUpgrade", "autoResolve", "trialBuild")),
          f"Dockerfile {tool} upgrade is not authorized.")
    registries = allowed_registries()
    check(os.getenv("SPK_TOOLCHAIN_PUBLIC_ENABLED", "true").lower() == "true",
          "Dockerfile registry not authorized by this Worker.")
    choices = {}
    for candidate in catalog.get("resolved") or []:
        if candidate.get("tool") != tool or not _official(candidate, registries):
            continue
        image, version, tag = (candidate.get(key) for key in ("image", "version", "tag"))
        if (image.partition("@")[0] == repository and matches(version, [*specs, ">" + old])
                and tag == prefix + version + variant):
            choices.setdefault(tuple(map(int, version.split("."))), set()).add((version, image.partition("@")[2]))
    check(choices, f"Dockerfile {tool} requires a compatible approved image with the same variant.")
    selected = choices[max(choices)]
    check(len(selected) == 1, "Conflicting Dockerfile candidate digests.")
    return next(iter(selected))


def _overlaps(old, specs):
    return all(compatible(old, spec) is True or matches(old, [spec]) for spec in specs)


def _rewrite(text, platform, versions, catalog, log, origins, route):
    from sspks.build.sspks_toolchain import DEFINITIONS

    check(len(text.encode()) <= _LIMIT, "Dockerfile exceeds the adaptation limit.")
    tools = {_repository(entry["repository"]): entry["primary"] for entry in DEFINITIONS.values()}
    lines = text.splitlines(keepends=True)
    edits = []
    for offset, line in enumerate(lines):
        match = _FROM.fullmatch(line.rstrip("\r\n"))
        if not match or not (base := _BASE.fullmatch(match[2])):
            continue
        name, old, suffix, digest = base.groups()
        repository = _repository(name)
        tool = tools.get(repository)
        if not tool:
            continue
        specs, prefix, variant = versions(tool), "", suffix or ""
        if tool in ("maven", "gradle") and (java := _JAVA.fullmatch(variant)):
            java_specs = versions("jdk")
            if not _overlaps(java[2], java_specs):
                # Keep the build tool, distribution and OS fixed while changing just the JDK.
                check(_overlaps(old, specs), "The JDK and build tool must be upgraded separately.")
                prefix, variant = old + java[1], java[3] or ""
                tool, old, specs = "jdk", java[2], java_specs
        if _overlaps(old, specs):
            continue
        check(all(p in (None, worker_target_platform()) for p in (platform, match[1])),
              "Dockerfile platform differs from the trusted catalog.")
        version, pinned = _choose(catalog, tool, repository, old, prefix, variant, specs)
        check(pinned != digest, "Dockerfile upgrade must select a new digest.")
        # Match the approved canonical source first. BuildKit then fetches this exact digest
        # through the lease's mirror and its own isolated egress, never a host proxy.
        routed = route(repository + "@" + pinned).partition("@")[0]
        suffix = ":" + prefix + version + variant + "@" + pinned
        origins[routed + suffix] = repository + suffix
        edits.append((offset, match, routed + suffix))
        log(f"{tool} {old} {version} {digest or 'unpinned'} {pinned}")
    if edits:
        # FROM-looking text inside a RUN/COPY heredoc or continuation is not necessarily a stage.
        check("<<" not in text and not re.search(r"(?m)^[ \t]*#[ \t]*escape=|[\\`]\r?\n[ \t]*(?i:FROM)\s", text),
              "Cannot safely adapt a nested Dockerfile heredoc or continuation.")
        for offset, match, new in edits:
            lines[offset] = lines[offset][:match.start(2)] + new + lines[offset][match.end(2):]
    return "".join(lines)


def adapt(task, stage, index, read, environment, log, deadline):
    plan = task.get("environmentPlan") or {}
    catalog = plan.get("catalog") or {}
    if (plan.get("enabled") is not True or catalog.get("adaptDockerfile") is not True
            or stage["image"] != plan.get("baseImage") or task.get("replay") or environment.get("SPK_WORKER_REPLAY")):
        return stage
    try:
        lines, files, inline = _recipes(stage["command"])
        directory = _path(stage.get("workDirectory") or ".")
        changes, replacements, events, origins = {}, [], [], {}

        @lru_cache(maxsize=128)
        def route(image):
            return buildkit_reference(image, deadline)

        @lru_cache(maxsize=128)
        def requirements(folder, tool):
            specs = []
            _manifests({tool}, lambda name: read(str(folder), name), lambda _, value: specs.append(value) if value else None)
            check(all(isinstance(spec, str) and 0 < len(spec) <= 160 for spec in specs),
                  "Invalid Dockerfile tool constraint.")
            return specs

        for name, (context, platform) in files.items():
            relative = directory / name
            if name in inline:
                start, end = inline[name]
                source = "".join(lines[start:end])
            elif name.name != "-" and "$" not in str(name):
                source = read(str(relative.parent), relative.name)
            else:
                continue
            if not source:
                continue
            new = _rewrite(source, platform, lambda tool: requirements(directory / context, tool),
                           catalog, events.append, origins, route)
            if source == new:
                continue
            if name in inline:
                replacements.append((start, end, new))
            else:
                changes[str(relative)] = (_hash(source.encode()), new)
        if not events:
            return stage
        for start, end, value in sorted(replacements, reverse=True):
            lines[start:end] = [value]
        command = "".join(lines)
        identity = json.dumps([changes, command], sort_keys=True).encode()
        overlay = DockerfilePlan(changes, _hash(identity), origins)
        for event in events:
            log(f"Dockerfile upgrade: {index} {event}")
        log(f"Dockerfile plan: {index} {overlay.fingerprint}")
        return dict(stage, command=command, _dockerfilePlan=overlay)
    except DependencyArchiveError:
        raise
    except (AttributeError, TypeError, ValueError) as error:
        raise DependencyArchiveError("Invalid Dockerfile adaptation input.") from error


if __name__ == "__main__":
    apply_checkout(Path(sys.argv[1]), Path(sys.argv[2]), sys.argv[3])
