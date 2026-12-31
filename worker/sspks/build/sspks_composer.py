"""Bounded selection of public Composer releases. Composer checks the result offline."""
from __future__ import annotations

import re

from sspks.runtime.sspks_core import DependencyArchiveError

_SEGMENT = r"[a-z0-9]+(?:[_.-]+[a-z0-9]+)*"
_PACKAGE = re.compile(rf"{_SEGMENT}/{_SEGMENT}")
_VERSION = re.compile(r"v?([0-9]{1,8}(?:\.[0-9]{1,8}){0,3})")
_ERROR = "Cannot resolve production Composer requirements. Provide a composer.lock with exact dependency versions."


def _require(condition):
    if not condition:
        raise DependencyArchiveError(_ERROR)


def _constraint(value):
    # An unqualified Composer number is exact, and ~1.2 allows 1.3 unlike npm.
    _require(isinstance(value, str) and 0 < len(value) <= 160 and
             re.fullmatch(r"[v0-9xX~^*.<>!=|, -]+", value))
    value = re.sub(r"\s*\|\|?\s*", " || ", value.strip())
    value = re.sub(r"(?<!\S)~(?=v?\d)", "~>", value)
    return re.sub(r"(?<!\S)(=?v?\d+(?:\.\d+){0,3})(?=\s|,|$)",
                  lambda m: "==" + m[1].lstrip("="), value)


def _releases(metadata, name):
    compressed = metadata.get("minified")
    _require(compressed in (None, "composer/2.0"))
    rows = metadata["packages"][name]
    _require(isinstance(rows, list) and len(rows) <= 4096)
    result, prior = {}, {}
    for row in rows:
        _require(isinstance(row, dict))
        record = prior.copy() if compressed else {}
        for key, value in row.items():
            if compressed and value == "__unset":
                record.pop(key, None)
            else:
                record[key] = value
        _require(record["name"] == name)
        prior = record
        version = _VERSION.fullmatch(record["version"])
        if version and record.get("type", "library") == "library":
            result[version[1]] = record
    return sorted(result.items(), key=lambda pair: tuple(map(int, pair[0].split("."))), reverse=True)


def resolve_packages(project, php, metadata):
    """Select stable, concrete dependencies only. Never query a project-defined repository."""
    from sspks.build.sspks_versions import matches
    _require(php and not project.get("repositories") and project.get("minimum-stability", "stable") == "stable")
    _require(not any(project.get(key) for key in ("replace", "provide", "conflict")))
    config = project.get("config", {})
    _require(isinstance(config, dict) and not any(k in config for k in
             ("platform", "vendor-dir", "bin-dir", "platform-check", "allow-plugins")))
    _require(isinstance(project.get("require", {}), dict))
    releases = {}
    remaining = 4096

    def solve(requirements, selected):
        nonlocal remaining
        pending = {}
        for name, value in requirements:
            rule = _constraint(value)
            if name == "php":
                if not matches(php, [rule]):
                    return None
            elif not name.startswith(("ext-", "lib-")):
                _require(len(name) <= 180 and _PACKAGE.fullmatch(name))
                pending.setdefault(name, []).append(rule)
        _require(len(pending) <= 128)
        for name, (version, _) in selected.items():
            if not matches(version, pending[name]):
                return None
        todo = sorted(pending.keys() - selected.keys())
        if not todo:
            return [selected[name][1].copy() for name in sorted(selected)]
        name = todo[0]
        if name not in releases:
            _require(len(releases) < 128)
            releases[name] = _releases(metadata(name), name)
        for version, package in releases[name]:
            remaining -= 1
            _require(remaining >= 0)
            if not matches(version, pending[name]):
                continue
            if any(package.get(key) for key in ("replace", "provide", "conflict")):
                continue
            result = solve(requirements + list(package.get("require", {}).items()),
                           {**selected, name: (version, package)})
            if result is not None:
                return result
        return None

    result = solve(list(project.get("require", {}).items()), {})
    _require(result is not None)
    return result
