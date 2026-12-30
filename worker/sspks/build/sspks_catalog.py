"""Project-scoped tool catalog. Sources and additional requirements only come from an approved revision."""
from __future__ import annotations

import os
import re
import time

from sspks.build.sspks_auto_dependencies import check
from sspks.build.sspks_toolchain import DEFINITIONS, parse_lock
from sspks.sources.sspks_images import prepare_image
from sspks.sources.sspks_resources import retry_transient
from sspks.build.sspks_versions import matches
from sspks.runtime.sspks_core import PINNED_IMAGE, require_active_attempt

# A new client lock is only allowed when a source requirement excludes the locked version.
# Infrastructure tools must retain their approved versions.
FIXED = frozenset({"bash", "git", "docker", "buildx"})
ALIASES = {"python3": "python", "nodejs": "node", "golang": "go", "rustc": "rust", "javac": "jdk",
           "g++": "gxx", "clang++": "clangxx", "c++": "cxx", "mvn": "maven", "kotlinc":"kotlin", "scalac":"scala"}
EXTRA = re.compile(r"(lib|tool):([a-z][a-z0-9_+.\-]{0,47})")


def configure(policy, step, required, commands, known):
    if not policy:
        return {}, {}
    catalog = policy.get("catalog") or {}
    check(isinstance(catalog, dict), "Invalid catalog.")
    sources = catalog.get("sources", {})
    constraints = catalog.get("requirements", {})
    check(isinstance(sources, dict) and sources.keys() <= set(policy["candidates"]) and all(
        isinstance(ref, str) and len(ref) <= 512 and PINNED_IMAGE.fullmatch(ref)
        for ref in sources.values()), "Invalid trusted catalog entry.")
    check(isinstance(constraints, dict) and len(constraints) <= 32, "Invalid catalog requirements.")
    for tool, spec in constraints.items():
        check(isinstance(tool, str) and isinstance(spec, str)
              and re.fullmatch(r"[0-9vV<>=.,|~^*xX +!-]{1,160}", spec), "Invalid catalog tool or version.")
        tool = ALIASES.get(tool, tool)
        if tool in known:
            commands[tool] = known[tool]
        else:
            extra = EXTRA.fullmatch(tool)
            check(extra, "Unsupported tool. Declare tool:name or lib:name.")
            # Only an identifier may enter this fixed command, never arguments, a path or a repository value.
            if extra[1] == "lib":
                commands[tool] = f"pkg-config --modversion '{extra[2]}'"
            else:
                commands[tool] = f"""binary=$(command -v '{extra[2]}') && case "$binary" in /*) "$binary" --version;; *) false;; esac"""
        required.setdefault(tool, []).append(spec)
    upgrades = {}
    if catalog.get("allowUpgrade") is True:
        for tool, pin in parse_lock(step).items():
            specs = required.get(tool, [])
            if tool in FIXED or len(specs) < 2 or specs[0] != pin or matches(pin, specs[1:]):
                continue
            # Preserve every manifest constraint and refuse a downgrade, even if the source asks for one.
            upgrades[tool] = pin
            specs[0] = ">" + pin
    return sources, upgrades


def selected_step(step, image, upgrades, versions, index, log):
    if not upgrades:
        return dict(step, image=image)
    fields = step["toolchainLock"].split(";")
    for position, field in enumerate(fields):
        key, _, old = field.partition("=")
        if key in upgrades:
            actual = versions[key]
            check(matches(actual, [">" + old]), "Refusing a compiler downgrade.")
            fields[position] = key + "=" + actual
            log(f"Environment upgrade: {index} {key} {old} {actual}")
    return dict(step, image=image, toolchainLock=";".join(fields))


def _official(row, registries):
    """The frozen registry digest is authorized only for a built-in tool repository."""
    reference = row.get("image", "")
    if not isinstance(reference, str) or not PINNED_IMAGE.fullmatch(reference):
        return False
    repo = reference.partition("@")[0]
    if registries and repo.partition("/")[0] not in registries:
        return False
    for definition in DEFINITIONS.values():
        name = definition["repository"]
        remote = name if "/" in name else "docker.io/library/" + name
        if repo == remote and (row.get("tool") == definition["primary"] or
                               (row.get("tool") == "jdk" and "jdk" in definition["required"])):
            return True
    return False


def expanded_candidates(allowed, task, step, required, missing, environment, workspace, deadline, log):
    """Try explicit IDs first. Download only when the original and local fallbacks failed."""
    yield from allowed
    policy = task.get("environmentPlan") or {}
    catalog = policy.get("catalog") or {}
    if (task.get("replay") or environment.get("SPK_WORKER_REPLAY") or policy.get("enabled") is not True
            or policy.get("baseImage") != step.get("image") or step.get("autoToolchain") not in ("script", "buildkit")
            or catalog.get("autoResolve") is not True or catalog.get("trialBuild") is not True
            or os.getenv("SPK_TOOLCHAIN_PUBLIC_ENABLED", "true").lower() != "true"):
        return
    registries = {item.strip() for item in os.getenv("SPK_BUILD_IMAGE_REGISTRIES", "").split(",") if item.strip()}
    aliases = {"python_cmd": "python", "java": "jdk", "gxx": "gcc", "cc": "gcc", "cxx": "gcc", "cargo": "rust"}
    seen, per_tool = set(allowed) | {step["image"]}, {}
    references = set()
    for row in catalog.get("resolved", []):
        if not isinstance(row, dict) or not _official(row, registries):
            continue
        tool = row["tool"]
        if not any(aliases.get(key, key) == tool for key in missing):
            continue
        if not all(matches(row.get("version"), specs) for key, specs in required.items()
                   if aliases.get(key, key) == tool):
            continue
        reference = row["image"]
        if reference in references or per_tool.get(tool, 0) >= 3:
            continue
        references.add(reference)
        per_tool[tool] = per_tool.get(tool, 0) + 1

        def pull():
            require_active_attempt()
            if time.monotonic() >= deadline:
                raise TimeoutError()
            result = prepare_image(reference, workspace, timeout=min(240, max(1, int(deadline-time.monotonic()))))
            if result.get("failure") in ("PULL_TIMEOUT", "REGISTRY_UNAVAILABLE"):
                raise TimeoutError()
            return result

        try:
            result = retry_transient(pull, deadline, lambda _: log("Environment download: RETRY"), TimeoutError)
        except TimeoutError:
            log("Environment download: TIMEOUT")
            continue
        image = result.get("actualImageId")
        if result.get("failure") or not image or not re.fullmatch(r"sha256:[a-f0-9]{64}", image):
            log("Environment download: REJECTED")
            continue
        if image not in seen:
            seen.add(image)
            log("Environment catalog: " + reference.partition("@")[2] + " " + image)
            yield image
    if not references:
        log("Environment download: NO_MATCH")
