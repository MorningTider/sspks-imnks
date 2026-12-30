"""SPK assembly, INFO and icon validation."""

from __future__ import annotations

import base64
import gzip
import hashlib
import io
import json
import lzma
import os
import posixpath
import re
import shutil
import stat
import struct
import subprocess
import sys
import tarfile
import zlib
from pathlib import Path

from sspks.upgrade.sspks_upgrade import install_hooks
from sspks.upgrade.sspks_upgrade_contract import UpgradeError, effective_policy, prepare_finished_upgrade, prepare_upgrade
from sspks.upgrade.sspks_upgrade_rehearsal import run_rehearsal
from sspks.packaging.sspks_compose import check_files, verify_bundle
from sspks.runtime.sspks_core import (
    INSTALL_DIR,
    MAX_ICON_BYTES,
    MAX_ICON_EDGE,
    PACKAGE_ICONS,
    record_build_output,
    require_active_attempt,
    worker_target_platform,
    run_build_command,
)


def read_source_icon(workspace, commit, path, environment):
    git = ["git", "-C", str(workspace), "--literal-pathspecs"]
    source = environment.get("SPK_WORKER_VERIFIED_TREE", commit)
    entry = subprocess.check_output(
        [*git, "ls-tree", "-z", source, "--", path], env=environment, timeout=10,
    )
    header, separator, _ = entry.partition(b"\t")
    if not separator or not re.fullmatch(rb"100(?:644|755) blob [a-f0-9]{40}", header):
        raise ValueError("The selected icon must be a regular file in the source commit")
    blob = header.rsplit(b" ", 1)[1].decode("ascii")
    size = int(subprocess.check_output(
        [*git, "cat-file", "-s", blob], env=environment, timeout=10,
    ))
    if not 0 < size <= MAX_ICON_BYTES:
        raise ValueError("The source icon exceeds 256 KiB or is empty")
    return subprocess.check_output(
        [*git, "cat-file", "blob", blob], env=environment, timeout=10,
    )


def write_package_icons(icon, workspace, commit, environment, metadata):
    """Produce both DSM icon sizes from an approved upload or a fixed Git blob."""
    if icon.startswith("base64:"):
        encoded = icon.removeprefix("base64:")
        if len(encoded) > (MAX_ICON_BYTES + 2) // 3 * 4:
            raise ValueError("The uploaded icon exceeds 256 KiB")
        image_bytes = base64.b64decode(encoded, validate=True)
    else:
        image_bytes = read_source_icon(workspace, commit, icon, environment)
    write_package_icon_variants(image_bytes, metadata)


def write_payload_icons(payload, icon_path, metadata):
    """Render a completed build output into both DSM icon sizes."""
    relative = Path(icon_path)
    if relative.is_absolute() or ".." in relative.parts:
        raise ValueError("The package icon path leaves the build output")
    root = payload.resolve()
    source = (root / relative).resolve(strict=True)
    if not source.is_relative_to(root) or not source.is_file():
        raise ValueError("The package icon must be a file inside the build output")
    with source.open("rb") as stream:
        write_package_icon_variants(stream.read(MAX_ICON_BYTES + 1), metadata)


def write_package_icon_variants(image_bytes, metadata):
    """Render validated PNG or JPEG bytes at the sizes required by DSM."""
    from PIL import Image, ImageOps

    if not 0 < len(image_bytes) <= MAX_ICON_BYTES:
        raise ValueError("The icon exceeds 256 KiB or is empty")
    try:
        source_image = Image.open(io.BytesIO(image_bytes), formats=["PNG", "JPEG"])
    except Image.DecompressionBombError as error:
        raise ValueError("The icon exceeds 2048 pixels") from error
    with source_image as source:
        if max(source.size) > MAX_ICON_EDGE:
            raise ValueError("The icon exceeds 2048 pixels")
        rgba = ImageOps.exif_transpose(source).convert("RGBA")
        for filename, side in PACKAGE_ICONS:
            resized = ImageOps.contain(rgba, (side, side), Image.Resampling.LANCZOS)
            canvas = Image.new("RGBA", (side, side))
            canvas.paste(resized, ((side - resized.width) // 2, (side - resized.height) // 2))
            destination = metadata / filename
            canvas.save(destination, "PNG", optimize=True)
            if destination.stat().st_size > MAX_ICON_BYTES:
                canvas.quantize(method=Image.Quantize.FASTOCTREE).save(destination, "PNG", optimize=True)


# Linux ELF class and e_machine. Aliases identify the same architecture, not
# interchangeable copies when both spellings are present in a directory.
TOOL_ARCH = {
    "32bit": (1, 3), "arm": (1, 40),
    "64bit": (2, 62), "x64": (2, 62), "amd64": (2, 62), "x86_64": (2, 62),
    "arm64": (2, 183), "aarch64": (2, 183),
}
TOOL_NAME = re.compile(r"([A-Za-z0-9_][A-Za-z0-9_.-]*)-linux-(" + "|".join(TOOL_ARCH) + ")")
NATIVE_TARGET = {"linux/amd64": TOOL_ARCH["amd64"], "linux/arm64": TOOL_ARCH["arm64"]}


def is_linux_tool(path, architecture, linked):
    """Recognize executable ELF files without running them or trusting their names."""
    elf_class, machine = architecture
    header = struct.Struct("<16sHHIQQQIHHHHHH" if elf_class == 2 else "<16sHHIIIIIHHHHHH")
    segment = struct.Struct("<IIQQQQQQ" if elf_class == 2 else "<IIIIIIII")
    status = path.lstat()
    if (not stat.S_ISREG(status.st_mode) or status.st_nlink != 1 or status.st_ino in linked
            or not status.st_mode & stat.S_IXUSR or status.st_size < header.size):
        return False
    with path.open("rb") as binary:
        ident, kind, cpu, version, entry, start, _, _, size, stride, count, *_ = header.unpack(binary.read(header.size))
        if (ident[:7] != b"\x7fELF" + bytes((elf_class, 1, 1)) or ident[7] not in (0, 3)
                or cpu != machine or version != 1 or kind not in (2, 3) or not entry
                or size != header.size or start < size or stride != segment.size
                or not 1 <= count <= 512 or start + stride * count > status.st_size):
            return False
        binary.seek(start)
        executable = False
        pie = False
        for fields in segment.iter_unpack(binary.read(stride * count)):
            if elf_class == 2:
                tag, flags, offset, address, _, length, memory, _ = fields
            else:
                tag, offset, address, _, length, memory, flags, _ = fields
            if offset + length > status.st_size:
                return False
            if tag == 1 and flags & 1 and length <= memory and address <= entry < address + length:
                executable = True
            # ET_DYN alone also describes shared libraries. Only a declared
            # DF_1_PIE executable is unambiguous enough to remove.
            if kind == 3 and tag == 2:
                dynamic = struct.Struct("<QQ" if elf_class == 2 else "<II")
                if length > 65536 or length % dynamic.size:
                    return False
                binary.seek(offset)
                for key, value in dynamic.iter_unpack(binary.read(length)):
                    if key == 0:
                        break
                    if key == 0x6ffffffb and value & 0x08000000:
                        pie = True
        return executable and (kind == 2 or pie)


def select_linux_tools(payload, platform):
    """Only prune unambiguous sibling executables in the disposable native staging tree."""
    if payload.is_symlink() or platform not in NATIVE_TARGET:
        return
    target = NATIVE_TARGET[platform]
    groups = {}
    linked = set()
    root = payload.resolve()
    directories = [root]
    while directories:
        require_active_attempt()
        folder = directories.pop()
        with os.scandir(folder) as entries:
            for item in entries:
                if item.is_symlink():
                    try:
                        destination = Path(item.path).resolve()
                        if not destination.is_relative_to(root):
                            return
                        # Different spellings can name the same file on the build host.
                        linked.add(destination.stat().st_ino)
                    except FileNotFoundError:
                        pass  # A dangling symlink cannot name an existing tool.
                    except (OSError, RuntimeError):
                        return  # Unknown link destination: leave the payload untouched.
                elif item.is_dir(follow_symlinks=False):
                    directories.append(Path(item.path))
                match = TOOL_NAME.fullmatch(item.name)
                if match and not re.search(r"\.(?:so|dll|dylib)[.-]", item.name, re.IGNORECASE):
                    groups.setdefault((folder, match[1]), []).append((TOOL_ARCH[match[2]], Path(item.path)))

    for (folder, _), tools in groups.items():
        require_active_attempt()
        variants = dict(tools)
        if len(variants) < 2 or target not in variants or len(variants) != len(tools):
            continue
        if linked and any(parent.stat().st_ino in linked for parent in (folder, *folder.parents)
                          if parent.is_relative_to(root)):
            continue
        if not all(is_linux_tool(path, arch, linked) for arch, path in tools):
            continue
        for arch, path in tools:
            if arch != target:
                path.unlink()


class SpkValidationError(ValueError):
    """Static diagnostics contain only platform-defined labels, never archive data or arbitrary paths."""


class RuntimeElfMismatch(ValueError):
    """Only fixed diagnostics and bounded, non-sensitive relative paths may reach build logs."""

    def __init__(self, platform, name):
        path = name.removeprefix("./")
        if (len(path) > 180 or not all(re.fullmatch(r"[A-Za-z0-9_][A-Za-z0-9_.+-]*", part)
                                      for part in path.split("/"))
                or re.search(r"password|passwd|secret|token|credential|authorization|bearer|private|session|"
                             r"(?:api|access)[-_]?key|id_rsa|gh[porsu]_|github_pat|glpat-|(?:^|[/._-])sk-|"
                             r"(?:AKIA|ASIA)[A-Z0-9]{16}|[A-Za-z0-9]{32,}", path, re.IGNORECASE)):
            path = "[path omitted]"
        target = platform if platform in NATIVE_TARGET else "Worker target"
        super().__init__(f"ELF architecture mismatch (expected {target}) in {path}")


def verify_runtime_elf(payload, entry, platform):
    """Check native executable and library headers as the outer package is streamed."""
    if not entry.isfile() or not (entry.mode & 0o111 or re.search(r"\.so(?:\.|$)", entry.name)):
        return
    with payload.extractfile(entry) as binary:
        header = binary.read(20)
    if not header.startswith(b"\x7fELF"):
        return
    _, machine = NATIVE_TARGET[platform]
    if len(header) != 20 or header[4:7] != b"\x02\x01\x01" or int.from_bytes(header[18:20], "little") != machine:
        raise RuntimeElfMismatch(platform, entry.name)


def spk_validation_diagnostic(error):
    """Expose only known validation failures. Other exception messages may contain untrusted data."""
    if type(error) in (RuntimeElfMismatch, SpkValidationError):
        return str(error)
    if isinstance(error, (tarfile.TarError, EOFError, gzip.BadGzipFile, lzma.LZMAError, zlib.error)):
        return "SPK 或 package.tgz 归档损坏、截断或压缩格式不受支持"
    if isinstance(error, json.JSONDecodeError):
        return "conf/resource 的 JSON 格式无效"
    if isinstance(error, UnicodeDecodeError):
        return "套件元数据不是有效的 UTF-8 文本"
    return None


def validate_spk(artifact, metadata=None, native=False):
    """Check the assembled archive and its payload without extracting or executing files."""
    with tarfile.open(artifact, "r:") as package:
        required = ["INFO", "package.tgz"]
        if metadata is not None:
            required.append("scripts/start-stop-status")
            required.extend(
                path.relative_to(metadata).as_posix()
                for path in sorted((metadata / "scripts").iterdir())
                if path.name != "start-stop-status"
            )
        entries_by_name = {}
        for name in required:
            entries = [entry for entry in package.getmembers()
                       if posixpath.normpath(entry.name) == name]
            if len(entries) != 1 or not entries[0].isfile() or entries[0].size == 0:
                label = name if name in ("INFO", "package.tgz", "scripts/start-stop-status") else "scripts/ 升级脚本"
                raise SpkValidationError(f"{label} 缺失、重复、为空或不是常规文件")
            entries_by_name[name] = entries[0]
        if metadata is not None:
            validate_managed_metadata(package, entries_by_name, metadata)
        if native:
            info = entries_by_name["INFO"]
            if info.size > 65536:
                raise SpkValidationError("INFO 超过 64 KiB 限制")
            require_native_dependencies(package.extractfile(info).read().decode("utf-8"))
            validate_native_configuration(package)
        with package.extractfile(entries_by_name["package.tgz"]) as compressed:
            if compressed.peek(6).startswith(b"\xfd7zXZ\x00"):
                decoded = lzma.LZMAFile(compressed)
            else:
                decoded = gzip.GzipFile(fileobj=compressed)
            with decoded, tarfile.open(fileobj=decoded, mode="r|") as payload:
                contains_file = False
                target = worker_target_platform() if native and metadata is not None else None
                for entry in payload:
                    contains_file |= entry.isfile()
                    if target:
                        verify_runtime_elf(payload, entry, target)
                if not contains_file:
                    raise SpkValidationError("package.tgz 内没有常规应用文件")
                while decoded.read(65536):
                    pass  # Check compression integrity after reaching the tar end marker.


def require_native_dependencies(info):
    if re.search(r"(?im)^[ \t]*install_dep_packages[ \t]*=[^\r\n]*\b(?:Docker|ContainerManager)\b", info):
        raise SpkValidationError("原生套件的 INFO 声明了 Docker 或 Container Manager 依赖")


def validate_native_configuration(package):
    configurations = {}
    for entry in package.getmembers():
        name = posixpath.normpath(entry.name)
        if name not in ("conf/resource", "conf/PKG_DEPS"):
            continue
        if name in configurations or not entry.isfile() or entry.size > 65536:
            raise SpkValidationError(f"{name} 重复、不是常规文件或超过 64 KiB")
        configurations[name] = entry
    resource = configurations.get("conf/resource")
    if resource is not None:
        declaration = json.load(package.extractfile(resource))
        if not isinstance(declaration, dict):
            raise SpkValidationError("conf/resource 顶层必须是 JSON 对象")
        if "docker-project" in declaration:
            raise SpkValidationError("原生套件的 conf/resource 声明了 Docker 项目")
    dependencies = configurations.get("conf/PKG_DEPS")
    if dependencies is not None:
        content = package.extractfile(dependencies).read().decode("utf-8-sig")
        if re.search(r"(?im)^[ \t]*\[[ \t]*(?:Docker|ContainerManager)[ \t]*\]", content):
            raise SpkValidationError("原生套件的 conf/PKG_DEPS 声明了 Docker 或 Container Manager 依赖")


def validate_managed_metadata(package, entries, metadata):
    """Verify that platform-managed entries match the approved revision."""
    # Check the final archive, including generated hooks, before a rehearsal can reset modes.
    scripts = set()
    for entry in package.getmembers():
        name = posixpath.normpath(entry.name)
        if name != "scripts" and not name.startswith("scripts/"):
            continue
        valid_type = entry.isdir() if name == "scripts" else entry.isfile() and posixpath.dirname(name) == "scripts"
        if not valid_type or name in scripts:
            raise SpkValidationError("scripts/ 目录或脚本类型错误，或存在重复条目")
        if entry.mode != 0o755:
            raise SpkValidationError(f"scripts/ 权限错误，{name} 需要 0755，实际为 {entry.mode:04o}")
        scripts.add(name)
    if package.extractfile(entries["INFO"]).read() != (metadata / "INFO").read_bytes():
        raise SpkValidationError("SPK 中的 INFO 与批准的组包配置不一致")
    for directory in ("conf", "WIZARD_UIFILES"):
        for path in sorted((metadata / directory).glob("*")):
            try:
                entry = package.getmember(path.relative_to(metadata).as_posix())
            except KeyError as missing:
                raise SpkValidationError(f"SPK 的 {directory} 缺少组包配置文件") from missing
            if not entry.isfile() or package.extractfile(entry).read() != path.read_bytes():
                raise SpkValidationError(f"SPK 的 {directory} 与组包输入不一致")
    for name, _ in PACKAGE_ICONS:
        icon = metadata / name
        if not icon.is_file():
            continue
        try:
            entry = package.getmember(name)
        except KeyError as missing:
            raise SpkValidationError("SPK 缺少已批准的套件图标") from missing
        if not entry.isfile() or package.extractfile(entry).read() != icon.read_bytes():
            raise SpkValidationError("SPK 图标与已批准的图标不一致")
    for name, entry in entries.items():
        if not name.startswith("scripts/"):
            continue
        approved = (metadata / name).read_bytes()
        if entry.size != len(approved) or package.extractfile(entry).read() != approved:
            raise SpkValidationError("scripts/ 中的脚本内容与批准版本不一致")


def migration_sources(approved):
    sources = {}
    for item in approved:
        name, sep, old = item.partition("=")
        if name in sources:
            raise ValueError("Duplicate persistent mount")
        for path in [name, old if sep else name]:
            if (not re.fullmatch(r"\./[A-Za-z0-9_][A-Za-z0-9_.-]*(?:/[A-Za-z0-9_][A-Za-z0-9_.-]*)*", path)
                    or path.split("/")[1] == "sspks-data"):
                raise ValueError("Unsafe migration path")
        sources[name] = old if sep else name
    return sources


def persist_hook(metadata, mappings, sources):
    """Initialize package-owned data on installation. Never update a populated target."""
    hook = metadata / "scripts" / "postinst"
    if hook.exists() or hook.is_symlink():
        raise ValueError("Cannot combine managed data migration and an existing installation hook")
    script = """#!/bin/sh
set -eu
umask 077
: "${SYNOPKG_PKGVAR:?}" "${SYNOPKG_PKGDEST:?}"
cd -P "$SYNOPKG_PKGVAR"
base=$(pwd -P)
[ "$base" != / ] && [ ! -L sspks-data ] || exit 1
mkdir -p sspks-data
initialize() {
    key=$1
    legacy=$2
    previous="sspks-data/$3"
    target="sspks-data/$key"
    [ ! -L "$target" ] || exit 1
    if [ -d "$target" ]; then return; fi
    [ ! -e "$target" ] && [ ! -L "$legacy" ] || exit 1
    source="$SYNOPKG_PKGDEST/compose/inputs/$key"
    if [ "$previous" != "$target" ] && { [ -e "$previous" ] || [ -L "$previous" ]; }; then
        [ ! -L "$previous" ] && [ -d "$previous" ] || exit 1
        source="$previous"
    elif [ -e "$legacy" ]; then
        [ -d "$legacy" ] && [ "$(cd -P "$legacy" && pwd -P)" = "$base/$legacy" ] || exit 1
        source="$legacy"
    fi
    [ -d "$source" ] && [ ! -L "$source" ] || exit 1
    invalid=$(find "$source" ! -type d ! -type f -print) || exit 1
    [ -z "$invalid" ] || exit 1
    temp=$(mktemp -d "sspks-data/.init.XXXXXXXX")
    trap 'rm -rf "$temp"' EXIT
    cp -Rp "$source/." "$temp/"
    [ ! -e "$target" ] && [ ! -L "$target" ] || exit 1
    mv "$temp" "$target"
    trap - EXIT
}
"""
    for name, key in sorted(mappings.items()):
        old = sources["./" + name]
        prior_key = hashlib.sha256(old.encode()).hexdigest()[:16]
        script += f"initialize {key} {old[2:]} {prior_key}\n"
    hook.write_text(script)
    hook.chmod(0o755)


def configure_compose_project(payload, metadata, artifact_path, environment, approved_data=()):
    """Let DSM's Container Manager resource worker own the Compose lifecycle."""
    info = (metadata / "INFO").read_text(encoding="utf-8")
    names = re.findall(r"""(?m)^[ \t]*package[ \t]*=[ \t]*(["'])([A-Za-z0-9_.-]{1,128})\1[ \t]*$""", info)
    if len(names) != 1:
        raise ValueError("Compose requires a single valid package identifier")
    project_id = hashlib.sha256(names[0][1].lower().encode()).hexdigest()[:24]
    compose = payload / Path(artifact_path).name
    if compose.is_symlink() or not compose.is_file():
        raise ValueError("The Compose payload must contain its regular application file")
    archive = payload / "image.tar.gz"
    bundled = re.fullmatch(r"input:[a-z][a-z0-9-]{0,31}/sspks-bundle/compose\.yaml", artifact_path)
    if compose.stat().st_size > 1024 * 1024:
        raise ValueError("Compose manifest exceeds 1 MiB")
    if bundled:
        spec = json.loads(compose.read_bytes())
        services = spec["services"]
        if not services or any("build" in item or not item.get("image") for item in services.values()):
            raise ValueError("Incomplete Compose bundle")
        if any(item.get("pull_policy") == "never" for item in services.values()) or archive.exists():
            verify_bundle(compose, archive, environment["SPK_PROJECT_SCOPE"], environment["SPK_SOURCE_COMMIT"])
    elif archive.exists() or re.search(r"""(?m)(?:^|[{,])\s*["']?build["']?\s*:""", compose.read_text(encoding="utf-8")):
        raise ValueError("Compose build needs a prepared image bundle. Generate steps from the pinned commit.")
    project = payload / "compose"
    project.mkdir()
    if bundled:
        inputs = payload / "inputs"
        expected = set()
        persistent = {}
        approved_data = migration_sources(approved_data)
        for service in services.values():
            for mount in service.get("volumes", []):
                if mount.get("type") == "volume":
                    continue
                name = mount.get("source", "")
                if name.startswith("./persist/"):
                    path = name.removeprefix("./persist/")
                    if (not re.fullmatch(r"[a-zA-Z0-9_][a-zA-Z0-9_.-]*(?:/[a-zA-Z0-9_][a-zA-Z0-9_.-]*)*", path)
                            or path.split("/")[0] == "sspks-data" or "./" + path not in approved_data
                            or mount.get("type") != "bind" or mount.get("read_only")
                            or set(mount) - {"type", "source", "target", "read_only"}):
                        raise ValueError("Unapproved persistent data directory")
                    key = hashlib.sha256(("./" + path).encode()).hexdigest()[:16]
                    if not (inputs / key).is_dir():
                        raise ValueError("Missing initial data directory")
                    expected.add(key)
                    persistent[path] = key
                    mount["source"] = "/var/packages/" + names[0][1] + "/var/sspks-data/" + key
                    continue
                if (mount.get("type") != "bind" or not mount.get("read_only")
                        or not re.fullmatch(r"\./inputs/[a-f0-9]{16}", name)):
                    raise ValueError("Invalid packaged Compose mount")
                expected.add(Path(name).name)
        if set(approved_data) != {"./" + name for name in persistent}:
            raise ValueError("Persistent data settings do not match the application archive")
        if persistent:
            persist_hook(metadata, persistent, approved_data)
            compose.write_text(json.dumps(spec) + "\n")
        if inputs.is_symlink() or expected != ({p.name for p in inputs.iterdir()} if inputs.exists() else set()):
            raise ValueError("Compose files do not match the approved mounts")
        if expected:
            check_files(inputs)
            inputs.rename(project / "inputs")
    compose.rename(project / "compose.yaml")
    config = metadata / "conf"
    config.mkdir()
    resource = {
        "docker-project": {
            "projects": [{
                "name": f"sspks-{project_id}",
                "path": "compose",
                "build_params": {"build": False},
            }],
        },
    }
    if bundled and archive.is_file():
        resource["docker-project"]["preload-image"] = "image.tar.gz"
    (config / "resource").write_text(json.dumps(resource) + "\n", encoding="utf-8")


def prepare_package_metadata(workspace, pipeline, package_version):
    metadata = workspace / "dsm-metadata"
    scripts = metadata / "scripts"
    scripts.mkdir(parents=True)
    info = pipeline["packageInfo"]
    if pipeline["template"] != "compose":
        require_native_dependencies(info)
    if package_version is not None:
        if not re.fullmatch(r"[0-9]+(?:[._-][0-9]+)+", package_version):
            raise ValueError("Invalid SPK version in build task")
        info, count = re.subn(r"(?m)^[ \t]*version[ \t]*=.*$", f'version="{package_version}"', info)
        if count != 1:
            raise ValueError("The approved INFO must define exactly one version")
    (metadata / "INFO").write_text(info, encoding="utf-8")
    for field, filename in (("serviceScript", "start-stop-status"), ("preUpgrade", "preupgrade"),
                            ("postUpgrade", "postupgrade")):
        if pipeline.get(field):
            hook = scripts / filename
            hook.write_text(pipeline[field], encoding="utf-8")
            hook.chmod(0o755)
    return metadata


def local_application_payload(archive, metadata, *, built=False):
    """Read the optional DSM layout supplied with an application archive."""
    layout = archive
    if built:
        # A build exports its selected directory under its original basename.
        with os.scandir(archive) as entries:
            first = next(entries, None)
            if first is None or next(entries, None) is not None or not first.is_dir(follow_symlinks=False):
                return archive
            layout = Path(first.path)
    manifest = layout / "sspks-application.json"
    if not manifest.exists() and not manifest.is_symlink():
        return archive
    if manifest.is_symlink() or not manifest.is_file() or manifest.stat().st_size > 4096:
        raise ValueError("Invalid local application manifest")
    declared = json.loads(manifest.read_text(encoding="utf-8"))
    info = (metadata / "INFO").read_text(encoding="utf-8")
    fields = {
        field: value for field, _, value in re.findall(
            r"""(?m)^[ \t]*(package|version)[ \t]*=[ \t]*(["'])([^"'\r\n]+)\2[ \t]*$""", info,
        )
    }
    if fields.keys() != {"package", "version"}:
        raise ValueError("The approved package must define a package ID and version")
    expected = {
        "schemaVersion": 1,
        "packageId": fields["package"],
        "version": fields["version"],
    }
    if declared != expected:
        raise ValueError("Local application manifest must match the approved package ID and run version")
    payload = layout / "payload"
    if payload.is_symlink() or not payload.is_dir():
        raise ValueError("The local application must contain a payload directory")
    dsm = layout / "dsm"
    if not dsm.exists() and not dsm.is_symlink():
        return payload
    if dsm.is_symlink() or not dsm.is_dir():
        raise ValueError("Invalid DSM metadata directory")
    file_limit = 1024 * 1024
    for item in dsm.iterdir():
        if item.name in ("scripts", "conf", "WIZARD_UIFILES"):
            if item.is_symlink() or not item.is_dir():
                raise ValueError(f"Invalid DSM metadata directory: {item.name}")
            target_directory = metadata / item.name
            target_directory.mkdir(exist_ok=True)
            for entry in item.iterdir():
                if (entry.is_symlink() or not entry.is_file()
                        or entry.stat().st_size > file_limit):
                    raise ValueError(f"Invalid DSM metadata file: {entry.name}")
                shutil.copy2(entry, target_directory / entry.name)
        elif item.name in dict(PACKAGE_ICONS):
            if item.is_symlink() or not item.is_file() or item.stat().st_size > MAX_ICON_BYTES:
                raise ValueError(f"Invalid DSM icon: {item.name}")
            shutil.copy2(item, metadata / item.name)
        else:
            raise ValueError(f"Unsupported DSM metadata entry: {item.name}")
    return payload


def configure_menu(payload, metadata):
    """Publish only the declared DSM menu resources, preserving the app's visibility."""
    info = dict((key, value) for key, _, value in re.findall(
        r"""(?m)^[ \t]*(\w+)[ \t]*=[ \t]*(["'])(.*?)\2[ \t]*$""", (metadata / "INFO").read_text()))
    name, app = info.get("dsmuidir"), info.get("dsmappname")
    if not name or not app:
        return
    folder = payload
    for part in name.split("/"):
        if not re.fullmatch(r"[A-Za-z0-9_][A-Za-z0-9_.-]*", part):
            raise ValueError("Invalid DSM UI directory")
        folder = folder / part
        if folder.is_symlink():
            raise ValueError("DSM UI directory cannot be a link")
    config = folder / "config"
    path = "/" + info.get("adminurl", "").lstrip("/")
    if name == "sspks-ui" and app == "com.sspks." + info["package"]:
        from PIL import Image
        folder.mkdir()
        images = folder / "images"
        images.mkdir()
        icon = metadata / "PACKAGE_ICON_256.PNG"
        with Image.open(icon if icon.exists() else INSTALL_DIR / "sspks/assets/default-package-icon-256.png") as image:
            for side in (16, 24, 32, 48, 64, 72, 128, 256):
                image.convert("RGBA").resize((side, side), Image.Resampling.LANCZOS).save(images / f"{side}.png")
        entry = {"type": "url", "title": info.get("displayname") or info["package"],
                 "icon": "images/{0}.png", "protocol": (info.get("adminprotocol") or "http").split()[0],
                 "port": info["adminport"], "url": path, "allUsers": False}
        config.write_text(json.dumps({".url": {app: entry}}, ensure_ascii=False))
    if config.is_symlink() or not config.is_file() or config.stat().st_nlink != 1 or config.stat().st_size > 1048576:
        raise ValueError("Missing or unsafe DSM menu config")
    settings = json.loads(config.read_text(encoding="utf-8-sig"))
    entry = settings.get(".url", {}).get(app)
    if not entry or entry.get("type") != "url":
        return
    if not entry.get("url") and info.get("adminport"):
        entry["url"] = path
        config.write_text(json.dumps(settings, ensure_ascii=False))
    # Extracted build directories can be 0700. Only make public menu assets readable.
    folder.chmod(0o755)
    config.chmod(0o644)
    icon = entry.get("icon", "")
    if re.fullmatch(r"(?:[A-Za-z0-9_-]+/)*[A-Za-z0-9_.{}-]+\.png", icon):
        for side in (16, 24, 32, 48, 64, 72, 128, 256):
            item = folder / icon.replace("{0}", str(side))
            for parent in item.parents:
                if parent == folder:
                    break
                if parent.is_symlink():
                    raise ValueError("DSM menu assets cannot use linked directories")
            if item.is_symlink() or (item.exists() and item.stat().st_nlink != 1):
                raise ValueError("DSM menu icons cannot be links")
            if item.is_file():
                item.chmod(0o644)
                for parent in item.parents:
                    if parent == folder:
                        break
                    parent.chmod(0o755)


def rehearse_upgrade(metadata, policy, cleanup, delivery=None):
    policy = effective_policy(policy, delivery)
    install_hooks(metadata, cleanup, policy, delivery)
    if policy is None:
        return
    scripts = metadata / "scripts"
    # Materialize the same empty DSM entry points as package-spk.py before hashing the final set.
    for name in ("preinst", "postinst", "preuninst", "postuninst"):
        path = scripts / name
        if not path.exists():
            with path.open("xb") as hook:
                hook.write(b"#!/bin/sh\nexit 0\n")
            path.chmod(0o755)
    try:
        run_rehearsal(metadata, policy, cleanup, delivery)
    except ValueError as exc:
        raise UpgradeError("升级保护演练失败，请核对备份清单、清理条件及服务脚本") from exc
    fingerprint = hashlib.sha256()
    for path in sorted(scripts.iterdir()):
        if path.is_symlink() or not path.is_file() or not path.stat().st_mode & 0o111:
            raise UpgradeError("升级脚本必须是可执行的普通文件")
        digest = hashlib.sha256(path.read_bytes()).hexdigest()
        fingerprint.update(f"scripts/{path.name} {digest}\n".encode())
    with (scripts / "sspks-upgrade").open("ab") as script:
        script.write(f"# SSPKS-REHEARSAL-V1 {fingerprint.hexdigest()}\n".encode())
    spec = (policy.get("rules") or {}).get("scriptBackup")
    scope = "升级入口与文件备份演练" if policy["paths"] or spec else "升级脚本入口检查"
    record_build_output(f"{scope}通过，脚本摘要 {fingerprint.hexdigest()}\n".encode())
    if delivery and spec and cleanup is not False:
        return scripts


def assemble_spk(payload, pipeline, metadata, artifact, log_stage, environment, lock_fd):
    if pipeline["template"] == "compose":
        paths = [name for stage in pipeline.get("stages", [])
                 for name in re.findall(r" --persist-data ([^\s]+)(?=\s|$)", stage.get("command") or "")]
        configure_compose_project(payload, metadata, pipeline["artifactPath"], environment, paths)
    elif artifact.parent.resolve() in payload.resolve().parents:
        select_linux_tools(payload, worker_target_platform())
    configure_menu(payload, metadata)

    def prepare_scripts(delivery):
        return rehearse_upgrade(metadata, pipeline.get("upgradePolicy"), pipeline.get("cleanupAfterUpgrade"), delivery)

    prepare_upgrade(payload, metadata, artifact.parent, environment, lock_fd, prepare_scripts=prepare_scripts)
    run_build_command(
        [sys.executable, str(INSTALL_DIR / "package-spk.py"), str(payload), str(metadata), str(artifact)],
        environment, lock_fd, artifact.parent / "assemble-spk.log",
    )
    log_stage("validate-spk")
    validate_spk(artifact, metadata, pipeline["template"] != "compose")
    prepare_finished_upgrade(artifact, environment, lock_fd)
