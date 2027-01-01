"""Construct a production-only lock for explicitly selected, script-free npm packaging."""
from __future__ import annotations

import base64
from collections import deque
from datetime import datetime, timezone
import hashlib
import json
import re

from sspks.build import sspks_dependency_routes as routes
from sspks.build.sspks_auto_dependencies import (
    MAX_FILES, MAX_LOCK, NPM, NPM_NAME, MirrorMetadataError, check, integrity, npm_tarball,
)
from sspks.build.sspks_versions import satisfies

STABLE = re.compile(r"(?:0|[1-9]\d{0,7})[.](?:0|[1-9]\d{0,7})[.](?:0|[1-9]\d{0,7})", re.ASCII)
RANGE = re.compile(r"[0-9xX~^|v*=<>. -]{1,160}")
UNSUPPORTED = ("workspaces", "overrides", "peerDependencies", "optionalDependencies", "bundledDependencies",
               "bundleDependencies", "os", "cpu", "libc")


def age_limit(config):
    """Keep project freshness constraints. Do not reinterpret a private or custom registry."""
    days = 0
    for line in config.splitlines():
        line = line.strip()
        if not line or line.startswith(("#", ";")) or line in ("package-lock=false", "package-lock=true",
                                                                "ignore-scripts=true", "allow-git=none"):
            continue
        match = re.fullmatch(r"min-release-age=([0-9]{1,5})", line)
        check(match, "Custom npm configuration requires a complete lock or an offline archive.")
        days = max(days, int(match[1]))
    return days


def rewritten_tarball(url, name, version, target):
    path = f"/{name}/-/{name.split('/')[-1]}-{version}.tgz"
    if url == f"https://{NPM}{path}":
        return False
    check(target.public_mirror and url in (target.base + path, path), "Unexpected npm release URL.")
    return True


def release_data(meta, name, version, *, target=None, locked=""):
    check(meta["name"] == name and meta["version"] == version, "npm metadata identity mismatch.")
    dist = meta["dist"]
    integrity(dist["integrity"])
    if locked.startswith("sha1-"):
        # SHA-1 is only a compatibility check. Installation always uses a separate strong integrity.
        raw = base64.b64decode(locked[5:], validate=True)
        check(len(raw) == 20 and raw.hex() == dist["shasum"], "npm legacy digest mismatch.")
    else:
        check(not locked or locked == dist["integrity"], "npm metadata disagrees with locked integrity.")
    if target and rewritten_tarball(dist["tarball"], name, version, target):
        raise MirrorMetadataError("rewritten-tarball")
    _, pkg, filename = npm_tarball(dist["tarball"])
    check(pkg == name and filename == f"{name.split('/')[-1]}-{version}.tgz", "npm metadata tarball mismatch.")
    return {"version": version, "resolved": dist["tarball"], "integrity": dist["integrity"]}


def exact_release(stage, name, version, locked=""):
    def inspect(doc, target):
        release_data(doc, name, version, target=target, locked=locked)

    meta = stage.metadata(NPM, "/" + name.replace("/", "%2F") + "/" + version, inspect=inspect)
    return release_data(meta, name, version, locked=locked)


def pinned_packages(stage, manifest, lock):
    """Do not resolve ranges or replace existing strong hashes for a locked tree."""
    packages = lock["packages"]
    check(isinstance(packages, dict) and lock["lockfileVersion"] in (2, 3) and packages[""].get("dependencies", {}) == manifest["dependencies"],
          "npm runtime dependency declarations differ from the lock.")
    result = {"": manifest}
    check(len(packages) <= MAX_FILES + 1, "Too many npm packages.")
    queue = deque([""])
    reachable = set()
    while queue:
        parent = queue.popleft()
        entry = manifest if not parent else packages[parent]
        check(not any(entry.get(k) for k in UNSUPPORTED) and not entry.get("hasInstallScript"),
              "Complex npm runtime needs an approved build.")
        for name in entry.get("dependencies", {}):
            check(re.fullmatch(NPM_NAME, name), "Unsupported npm package name.")
            prefix = parent
            while True:
                path = (prefix + "/" if prefix else "") + "node_modules/" + name
                if path in packages:
                    break
                check(prefix, "Missing production package in npm lock.")
                prefix = prefix.rpartition("node_modules/")[0].rstrip("/")
            if path not in reachable:
                reachable.add(path)
                queue.append(path)
    for path in sorted(reachable):
        entry = packages[path]
        check(re.fullmatch(rf"node_modules/{NPM_NAME}(?:/node_modules/{NPM_NAME})*", path)
              and not entry.get("link") and not entry.get("inBundle"), "Unsupported npm runtime package path.")
        item = result[path] = dict(entry)
        item.pop("dev", None)
        old = item.get("integrity", "")
        if item.get("resolved") and old and not old.startswith("sha1-"):
            continue
        name = item.get("name", path.rsplit("node_modules/", 1)[1])
        version = item["version"]
        check(re.fullmatch(NPM_NAME, name) and STABLE.fullmatch(version), "npm repair requires exact coordinates.")
        if item.get("resolved"):
            npm_tarball(item["resolved"])
        release = exact_release(stage, name, version, old)
        check(not item.get("resolved") or item["resolved"] == release["resolved"],
              "npm metadata disagrees with pinned URL.")
        item.update(release)
    return result


def candidates(doc, name, constraint, days, now):
    check(doc.get("name") == name, "npm registry package name mismatch.")
    versions = [v for v in doc["versions"] if STABLE.fullmatch(v)]
    for version in sorted(versions, key=lambda v: tuple(map(int, v.split("."))), reverse=True):
        data = doc["versions"][version]
        if data.get("deprecated") or not satisfies(version, constraint):
            continue
        if days:
            check(data.get("name") == name and data.get("version") == version, "npm metadata identity mismatch.")
            stamp = doc.get("time", {}).get(version)
            if stamp is None:
                raise MirrorMetadataError("missing-release-date")
            check(isinstance(stamp, str) and stamp.endswith("Z"), "Invalid npm release date.")
            if (now - datetime.fromisoformat(stamp.replace("Z", "+00:00"))).days < days:
                continue
        yield version, data


def choose_release(stage, name, constraint, days, now):
    def choose(doc):
        return next(candidates(doc, name, constraint, days, now), None)

    def inspect(doc, target):
        result = choose(doc)
        if not result:
            raise MirrorMetadataError("missing-compatible-version")
        version, record = result
        release_data(record, name, version, target=target)

    return choose(stage.metadata(NPM, "/" + name.replace("/", "%2F"), inspect=inspect))


def resolve(stage, manifest, days):
    """Bounded breadth-first hoisting. npm ci independently checks the generated graph offline."""
    packages = {"": manifest}
    queue = deque([""])
    now = datetime.now(timezone.utc)
    while queue:
        parent = queue.popleft()
        check(parent.count("node_modules/") <= 32, "npm runtime dependency tree is too deep.")
        for name, constraint in sorted(packages[parent].get("dependencies", {}).items()):
            check(re.fullmatch(NPM_NAME, name) and RANGE.fullmatch(constraint), "Unsupported npm dependency range.")
            # Reuse the nearest installed ancestor, or place a conflict next to its consumer.
            prefix = parent
            while True:
                existing = packages.get((prefix + "/" if prefix else "") + "node_modules/" + name)
                if existing or not prefix:
                    break
                prefix = prefix.rpartition("node_modules/")[0].rstrip("/")
            if existing and satisfies(existing["version"], constraint):
                continue
            path = (parent + "/" if existing else "") + "node_modules/" + name
            check(path not in packages and len(packages) <= MAX_FILES, "Conflicting or excessive npm dependencies.")
            chosen = choose_release(stage, name, constraint, days, now)
            check(chosen, "No compatible stable npm release. Provide a complete lock or offline archive.")
            version, data = chosen
            check(not any(data.get(key) for key in UNSUPPORTED) and not data.get("scripts", {}).keys() &
                  {"preinstall", "install", "postinstall"}, "Nonstandard npm runtime needs an approved lock.")
            entry = release_data(data, name, version)
            if data.get("dependencies"):
                entry["dependencies"] = data["dependencies"]
            packages[path] = entry
            queue.append(path)
    return packages


def runtime_lock(stage, project, lock, config):
    check(isinstance(project.get("files"), list) and project["files"] and not any(project.get(k) for k in UNSUPPORTED)
          and not project.get("scripts", {}).keys() & {"build", "compile", "prepare", "prepack", "preinstall",
                                                     "install", "postinstall", "sspks:package"}
          and project.get("packageManager", "npm@").startswith("npm@"),
          "Automatic npm packaging requires an explicit files list and no build or install hooks.")
    check(re.fullmatch(NPM_NAME, project["name"]) and STABLE.fullmatch(project["version"]),
          "Automatic npm packaging requires a named, versioned project.")
    check(all(isinstance(f, str) and re.fullmatch(r"[A-Za-z0-9_][A-Za-z0-9_./-]{0,159}", f)
              and ".." not in f and "//" not in f for f in project["files"]),
          "Use explicit relative file or directory names for npm runtime packaging.")
    manifest = {"name": project["name"], "version": project["version"], "dependencies": project.get("dependencies", {})}
    days = age_limit(config)
    packages = pinned_packages(stage, manifest, lock) if lock is not None else resolve(stage, manifest, days)
    result = {"lockfileVersion": 3, "requires": True, "packages": packages}
    for filename, value in (("package.json", manifest), ("package-lock.json", result)):
        body = json.dumps(value, sort_keys=True, separators=(",", ":"))
        check(len(body) <= MAX_LOCK, "Generated npm runtime lock exceeds the size limit.")
        stage.generated["npm-runtime/" + filename] = body
    digest = hashlib.sha256(body.encode()).hexdigest()
    stage.log(f"npm runtime lock {'projected' if lock else 'generated'}: {len(packages)-1} packages, SHA-256 {digest}.")
    return result


class RegistryReader:
    """Read one JSON field at a time from the two npm package index maps."""
    def __init__(self, stream):
        self.stream = stream
        self.text = ""
        self.index = 0
        self.decoder = json.JSONDecoder()

    def fill(self):
        data = self.stream.read(128 * 1024)
        check(len(self.text) - self.index < 2 * 1024 * 1024, "Individual npm metadata entry too large.")
        self.text = self.text[self.index:] + data
        self.index = 0
        return bool(data)

    def peek(self):
        while True:
            while self.index < len(self.text):
                value = self.text[self.index]
                if value not in " \t\r\n":
                    return value
                self.index += 1
            if not self.fill():
                return ""

    def read(self):
        check(self.peek(), "Incomplete npm metadata.")
        while True:
            try:
                value, end = self.decoder.raw_decode(self.text, self.index)
                # A token can span two reads, especially a number.
                if end < len(self.text):
                    self.index = end
                    return value
            except json.JSONDecodeError:
                pass
            check(self.fill(), "Malformed npm metadata.")

    def fields(self):
        check(self.peek() == "{", "Expected an npm metadata object.")
        self.index += 1
        if self.peek() != "}":
            while True:
                key = self.read()
                check(isinstance(key, str) and self.peek() == ":", "Invalid npm metadata key.")
                self.index += 1
                yield key
                if self.peek() == "}":
                    break
                check(self.peek() == ",", "Invalid npm metadata delimiter.")
                self.index += 1
        self.index += 1


def selected_releases(stream, versions, *, name=None):
    data = {}
    reader = RegistryReader(stream)
    for field in reader.fields():
        if field == "name" and name is not None:
            check(reader.read() == name, "pnpm package identity mismatch.")
            continue
        if field not in ("versions", "time"):
            reader.read()
            continue
        check(field not in data, "Duplicate registry metadata map.")
        data[field] = {}
        for version in reader.fields():
            entry = reader.read()
            if version in versions:
                check(version not in data[field], "Duplicate release.")
                if field == "versions":
                    check(isinstance(entry, dict) and isinstance(entry.get("dist"), dict),
                          "Malformed npm release record.")
                    value = entry["dist"].get("integrity")
                    check(isinstance(value, str) and len(value) <= 128, "Invalid npm integrity.")
                    dist = {"integrity": value}
                    if name is not None:
                        check(entry.get("name", name) == name and entry.get("version", version) == version,
                              "pnpm release identity mismatch.")
                        if "tarball" in entry["dist"]:
                            dist["tarball"] = entry["dist"]["tarball"]
                    entry = {"dist": dist}
                else:
                    check(isinstance(entry, str) and len(entry) <= 32, "Invalid release date.")
                data[field][version] = entry
    check(not reader.peek(), "Trailing npm metadata.")
    return data


def inspect_index(data, name, selected, target):
    """Check every present digest before treating absent records as a lagging index."""
    versions = data.get("versions", {})
    times = data.get("time", {})
    rewritten = False
    for version, entry in versions.items():
        dist = entry["dist"]
        check(dist["integrity"] == selected[version][0], "pnpm registry metadata does not match the lock.")
        if "tarball" in dist:
            rewritten |= rewritten_tarball(dist["tarball"], name, version, target)
    if versions.keys() != selected.keys():
        raise MirrorMetadataError("missing-locked-version")
    if times.keys() != selected.keys():
        raise MirrorMetadataError("missing-release-date")
    # A frozen pnpm lock supplies its own archive coordinates. A reviewed mirror's
    # same-path rewrite is never followed: keep only dates and pins for the local index.
    if rewritten:
        for version, (sri, resource) in selected.items():
            integrity(sri)
            if resource != f"/{name}/-/{name.split('/')[-1]}-{version}.tgz":
                raise MirrorMetadataError("rewritten-tarball")
