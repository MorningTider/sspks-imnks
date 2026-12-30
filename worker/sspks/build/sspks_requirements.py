"""Read declared tool versions for literal commands, without evaluating project code."""
from __future__ import annotations

from collections import defaultdict, deque
from functools import lru_cache
import json
from pathlib import PurePosixPath
import re
import shlex
from xml.etree.ElementTree import ParseError

from sspks.build.sspks_auto_dependencies import check, toml
from sspks.build.sspks_maven import xml, literal
from sspks.build.sspks_script_tools import VERSION
from sspks.runtime.sspks_core import DependencyArchiveError

# Only fixed names enter the probe registry. Project files supply data, never shell fragments.
EXECUTABLES = {
    "node": ("node",), "npm": ("node", "npm"), "npx": ("node", "npm", "npx"),
    "pnpm": ("node", "pnpm"), "yarn": ("node", "yarn"), "bun": ("bun",), "deno": ("deno",),
    "python3": ("python",), "python": ("python_cmd",), "pip": ("pip",), "pip3": ("pip3",),
    "uv": ("uv",), "poetry": ("poetry",), "go": ("go",), "rustc": ("rust",),
    "cargo": ("rust", "cargo"), "javac": ("jdk",), "java": ("java",),
    "mvn": ("maven", "jdk"), "gradle": ("gradle", "jdk"), "./gradlew": ("jdk",),
    "./mvnw": ("jdk",), "kotlinc": ("kotlin",), "scalac": ("scala",), "dotnet": ("dotnet",),
    "gcc": ("gcc",), "g++": ("gxx",), "clang": ("clang",), "clang++": ("clangxx",),
    "cc": ("cc",), "c++": ("cxx",), "zig": ("zig",), "cmake": ("cmake",), "make": ("make",),
    "php": ("php",), "composer": ("php", "composer"), "ruby": ("ruby",), "perl": ("perl",),
    "lua": ("lua",), "swift": ("swift",), "swiftc": ("swiftc",), "dart": ("dart",),
}
# asdf declares versions by plugin name. One SDK can provide multiple commands.
PLUGINS = {"nodejs": ("node",), "golang": ("go",), "rust": ("rust",), "java": ("jdk", "java"),
           "python": ("python", "python_cmd"), "gcc": ("gcc", "gxx"), "llvm": ("clang", "clangxx"),
           "kotlin": ("kotlin",), "scala": ("scala",), "swift": ("swift", "swiftc")}
VERSION_FILES = {"node": (".node-version", ".nvmrc"), "python": (".python-version",),
                 "python_cmd": (".python-version",), "jdk": (".java-version",), "java": (".java-version",),
                 "go": (".go-version",), "ruby": (".ruby-version",), "php": (".php-version",),
                 "swift": (".swift-version",), "swiftc": (".swift-version",),
                 "zig": (".zig-version",), "bun": (".bun-version",), "deno": (".deno-version",)}
_VERSION = r"([0-9]{1,8}(?:\.[0-9]{1,8}){0,3})"


def _commands(script):
    """Split literal shell commands. Do not inspect here-documents, comments or quoted script bodies."""
    pending = deque()
    tokens = []
    for line in script.replace("\\\n", "").splitlines():
        if pending:
            if line.lstrip("\t") == pending[0]:
                pending.popleft()
            continue
        lexer = shlex.shlex(line, posix=True, punctuation_chars=";&|()<>")
        lexer.whitespace_split = True
        try:
            row = list(lexer)
        except ValueError:
            # A multi-line shell literal cannot safely be interpreted as a list of commands.
            return
        for i, word in enumerate(row):
            if word == "<<" and i+1 < len(row):
                pending.append(row[i+1].removeprefix("-"))
            if re.fullmatch("[;&|()]+", word):
                if tokens:
                    yield tokens
                    tokens = []
                for punctuation in word:
                    if punctuation in "()":
                        yield [punctuation]
            else:
                tokens.append(word)
        if tokens:
            yield tokens
            tokens = []


def _invocations(script, directory):
    """Associate static subdirectory changes with the commands they actually precede."""
    folders = [directory]
    for words in _commands(script):
        i = 0
        while i < len(words) and (words[i] in ("exec", "command", "env", "--", "then", "do", "else", "{")
                                  or re.match(r"^[A-Za-z_]\w*=", words[i])):
            i += 1
        if i == len(words):
            continue
        name = words[i]
        if name == "(":
            folders.append(folders[-1])
        elif name == ")" and len(folders) > 1:
            folders.pop()
        elif name == "cd":
            path = words[i+1:]
            if path and path[0] == "--":
                path = path[1:]
            if len(path) == 1 and folders[-1] is not None and re.fullmatch(r"[\w.][\w./ -]{0,220}", path[0]):
                parts = list(PurePosixPath(folders[-1]).parts)
                for part in PurePosixPath(path[0]).parts:
                    if part != "..":
                        parts.append(part)
                    elif parts:
                        parts.pop()
                    else:
                        folders[-1] = None
                        break
                else:
                    folders[-1] = str(PurePosixPath(*parts))
            else:
                folders[-1] = None
        elif name in EXECUTABLES:
            yield folders[-1], EXECUTABLES[name]


def _java_versions(read):
    if text := read("pom.xml"):
        try:
            root = xml(text)
        except ParseError as error:
            raise DependencyArchiveError("Invalid Maven tool declaration.") from error
        properties = {item.tag: item.text.strip() for item in root.findall("properties/*") if item.text}
        fields = ["java.version", "maven.compiler.release", "maven.compiler.source", "maven.compiler.target"]
        declarations = [properties[k] for k in fields if k in properties]
        for plugin in root.findall("./build/plugins/plugin"):
            if plugin.findtext("artifactId") == "maven-compiler-plugin":
                declarations += [plugin.findtext("configuration/" + name, "") for name in ("release", "source", "target")]
        for declaration in declarations:
            value = literal(declaration, properties)
            if VERSION.fullmatch(value):
                yield ">=" + value.removeprefix("1.")
    for name in ("build.gradle.kts", "build.gradle"):
        if text := read(name):
            text = re.sub(r"(?s)/\*.*?\*/|//[^\n]*", "", text)
            for version in re.findall(r"\b(?:JavaLanguageVersion\.of|jvmToolchain)\s*\(\s*(\d{1,8})\s*\)", text):
                yield version
            for version in re.findall(r"""\bsourceCompatibility\s*=\s*(?:JavaVersion\.VERSION_|["']?)(?:1[._])?(\d{1,8})\b""", text):
                yield ">=" + version


def _sdk_version(sdk):
    version = sdk.get("version")
    if not version:
        return None
    check(isinstance(version, str) and re.fullmatch(r"\d{1,8}\.\d{1,8}\.\d{1,8}", version),
          "Invalid .NET SDK declaration.")
    major, minor, patch = map(int, version.split("."))
    roll = str(sdk.get("rollForward", "patch")).lower().removeprefix("latest")
    if roll == "disable":
        return version
    check(roll in ("major", "minor", "feature", "patch"), "Unsupported .NET SDK roll-forward policy.")
    upper = {"major": "", "minor": f" <{major+1}", "feature": f" <{major}.{minor+1}",
             "patch": f" <{major}.{minor}.{(patch//100 + 1)*100}"}
    return ">=" + version + upper[roll]


def _manifests(tools, read, need):
    for tool in sorted(tools):
        for name in VERSION_FILES.get(tool, ()):
            text = (read(name) or "").partition("#")[0].strip()
            text = text.removeprefix("ruby-").removeprefix("v")
            if VERSION.fullmatch(text):
                need(tool, text)
    for line in (read(".tool-versions") or "").splitlines():
        fields = line.partition("#")[0].split()
        if len(fields) == 2 and VERSION.fullmatch(fields[1]):
            for tool in PLUGINS.get(fields[0], (fields[0],)):
                if tool in tools:
                    need(tool, fields[1])

    if tools & {"node", "bun", "deno"}:
        package = json.loads(read("package.json") or "{}")
        engines = package.get("engines") or {}
        for tool in sorted(tools & {"node", "npm", "pnpm", "yarn", "bun", "deno"}):
            need(tool, engines.get(tool))
        if manager := package.get("packageManager"):
            name, _, version = manager.partition("@")
            if name in tools and name in {"npm", "pnpm", "yarn", "bun"}:
                need(name, version.partition("+")[0])
    if tools & {"python", "python_cmd"}:
        manifest = read("pyproject.toml")
        project = toml(manifest) if manifest else {}
        version = project.get("project", {}).get("requires-python")
        if not version:
            version = project.get("tool", {}).get("poetry", {}).get("dependencies", {}).get("python")
        for key in sorted(tools & {"python", "python_cmd"}):
            need(key, version)
    if "go" in tools:
        module = read("go.mod") or ""
        for value in re.findall(r"(?m)^[ \t]*(?:go[ \t]+|toolchain[ \t]+go)" + _VERSION + r"(?=\s|$)", module):
            need("go", ">=" + value)
    if "rust" in tools:
        manifest = read("Cargo.toml")
        crate = toml(manifest) if manifest else {}
        version = crate.get("package", {}).get("rust-version")
        if isinstance(version, dict) and version.get("workspace"):
            version = crate.get("workspace", {}).get("package", {}).get("rust-version")
        if version:
            check(isinstance(version, str) and VERSION.fullmatch(version), "Invalid Rust version.")
            need("rust", ">=" + version)
        channel = (read("rust-toolchain.toml") or read("rust-toolchain") or "").strip()
        if channel.startswith(("[", "#")):
            channel = toml(channel).get("toolchain", {}).get("channel", "")
        if VERSION.fullmatch(channel):
            need("rust", channel)
    if "jdk" in tools:
        for spec in _java_versions(read):
            need("jdk", spec)
    if "dotnet" in tools:
        need("dotnet", _sdk_version(json.loads(read("global.json") or "{}").get("sdk", {})))
    if "php" in tools:
        need("php", json.loads(read("composer.json") or "{}").get("require", {}).get("php"))
    if "cmake" in tools:
        pattern = r"(?im)^[ \t]*cmake_minimum_required\s*\(\s*VERSION\s+" + _VERSION
        if match := re.search(pattern, read("CMakeLists.txt") or ""):
            need("cmake", ">=" + match[1])


def script_requirements(command, directory, source, needed):
    """Intersect declarations with approved tool pins, never replace a lock from repository data."""
    def need(tool, spec=None):
        specs = needed.setdefault(tool, [])
        if spec is not None:
            check(isinstance(spec, str) and 0 < len(spec.strip()) <= 160, "Invalid source tool requirement.")
            if spec not in specs:
                specs.append(spec)

    by_folder = defaultdict(set)
    for folder, tools in _invocations(command, directory):
        for tool in tools:
            need(tool)
        if folder is not None:
            by_folder[folder].update(tools)
            check(len(by_folder) <= 12, "Too many tool manifest directories in one script.")
    for folder, tools in by_folder.items():
        def read(name):
            return source(folder, name)
        _manifests(tools, lru_cache(maxsize=32)(read), need)
