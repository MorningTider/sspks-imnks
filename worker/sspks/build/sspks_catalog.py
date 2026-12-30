"""Project-scoped tool catalog. Sources and additional requirements only come from an approved revision."""
from __future__ import annotations

import re

from sspks.build.sspks_auto_dependencies import check
from sspks.build.sspks_toolchain import parse_lock
from sspks.build.sspks_versions import matches
from sspks.runtime.sspks_core import PINNED_IMAGE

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
