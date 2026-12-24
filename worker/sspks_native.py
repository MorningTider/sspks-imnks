"""Export a reviewed application directory in the isolated BuildKit client."""

import argparse
import os
import runpy
import zipfile
from pathlib import Path
import re
import shutil
import stat
import struct
import subprocess
import tempfile


TARGET_PLATFORM = os.environ.get("SPK_WORKER_TARGET_PLATFORM", "linux/amd64")
if TARGET_PLATFORM not in ("linux/amd64", "linux/arm64"):
    raise ValueError("Unsupported native export platform")


def require_static_elf(path):
    """Check the ELF program headers without running a build-controlled program or ldd."""
    elf_dependencies(path, executable=True, static=True)


def relative_path(name):
    return len(name) <= 180 and re.fullmatch(r"[A-Za-z0-9_][A-Za-z0-9_.-]*(?:/[A-Za-z0-9_][A-Za-z0-9_.-]*)*", name)


def elf_dependencies(path, executable=False, static=False):
    """Read PT_INTERP and DT_NEEDED from ELF64 without executing the image."""
    metadata = path.lstat()
    if not stat.S_ISREG(metadata.st_mode) or executable and not metadata.st_mode & stat.S_IXUSR:
        raise ValueError("Expected a regular native file with the required permissions")
    with path.open("rb") as binary:
        length = metadata.st_size

        def read(offset, size):
            if offset < 0 or offset + size > length:
                raise ValueError("Invalid ELF offset")
            binary.seek(offset)
            return binary.read(size)

        header = read(0, 64)
        machine = 183 if TARGET_PLATFORM == "linux/arm64" else 62
        if (header[:7] != b"\x7fELF\x02\x01\x01" or struct.unpack_from("<HH", header, 16) not in ((2, machine), (3, machine))):
            raise ValueError(f"Expected {TARGET_PLATFORM} ELF runtime")
        entry, offset = struct.unpack_from("<QQ", header, 24)
        stride, count = struct.unpack_from("<HH", header, 54)
        if offset < 64 or stride != 56 or not 1 <= count <= 512:
            raise ValueError("Invalid ELF program table")
        loads, needed = [], []
        strings = interpreter = None
        for index in range(count):
            kind, flags, start, addr, _, size, memory, _ = struct.unpack("<IIQQQQQQ", read(offset + index * 56, 56))
            if static and kind in (2, 3):
                raise ValueError("Dynamic ELF detected. Select a recipe with runtime library support.")
            if kind == 1:
                if size > memory or start + size > length:
                    raise ValueError("Invalid ELF load segment")
                loads.append((start, addr, size, flags))
            if kind == 3:
                if not 1 <= size <= 256:
                    raise ValueError("Invalid ELF loader path")
                interpreter = read(start, size).removesuffix(b"\0").decode("ascii")
            if kind == 2:
                if size > 65536 or size % 16:
                    raise ValueError("Invalid ELF dynamic table")
                for tag, value in struct.iter_unpack("<QQ", read(start, size)):
                    if tag == 0:
                        break
                    if tag == 1:
                        needed.append(value)
                    if tag == 5:
                        strings = value
        if not loads or executable and not any(flags & 1 and entry and addr <= entry < addr + size
                                               for _, addr, size, flags in loads):
            raise ValueError("ELF entry is outside executable segments")
        names = []
        for item in needed:
            for start, addr, size, _ in loads:
                if strings is not None and addr <= strings + item < addr + size:
                    at = strings + item - addr
                    name, end, _ = read(start + at, min(256, size - at)).partition(b"\0")
                    if not end or not re.fullmatch(rb"[a-zA-Z0-9_][a-zA-Z0-9_.+-]*", name):
                        raise ValueError("Invalid ELF library name")
                    names.append(name.decode("ascii"))
                    break
            else:
                raise ValueError("Invalid ELF string table")
        return interpreter, names


def image_file(root, name):
    """Resolve each symlink relative to the image root, including absolute links."""
    current = root
    pending = list(Path(name.lstrip("/")).parts)
    hops = 0
    while pending:
        part = pending.pop(0)
        if part == "..":
            if current == root:
                raise ValueError("Runtime link escapes the image")
            current = current.parent
            continue
        child = current / part
        if child.is_symlink():
            hops += 1
            if hops > 32:
                raise ValueError("Excessive image links")
            link = child.readlink()
            if link.is_absolute():
                current = root
            pending = list(Path(str(link).lstrip("/")).parts) + pending
        else:
            current = child
    if current.is_file() and not current.stat().st_mode & 0o6000:
        return current
    return None


def runtime_files(root, entry, directory, extra=(), modules=()):
    loader, pending = elf_dependencies(entry, True)
    for module in modules:
        pending.extend(elf_dependencies(module)[1])
    if not loader:
        if pending:
            raise ValueError("Missing ELF interpreter")
        require_static_elf(entry)
        return {}, ""
    arm = TARGET_PLATFORM == "linux/arm64"
    triple = "aarch64-linux-gnu" if arm else "x86_64-linux-gnu"
    loaders = ("ld-linux-aarch64.so.1", "ld-musl-aarch64.so.1") if arm else (
        "ld-linux-x86-64.so.2", "ld-musl-x86_64.so.1")
    if not re.fullmatch(rf"/(?:usr/)?lib(?:64|/{triple})?/[^/]+", loader) or Path(loader).name not in loaders:
        raise ValueError(f"Unsupported {TARGET_PLATFORM} runtime loader")
    path = image_file(root, loader)
    if not path:
        raise ValueError("Missing image loader")
    files = {Path(loader).name: path}
    pending.extend(elf_dependencies(path, True)[1])
    paths = [*extra, directory + "/lib", "lib/" + triple, "usr/lib/" + triple,
             "lib64", "usr/lib64", "lib", "usr/lib", "usr/local/lib"]
    while pending:
        name = pending.pop()
        if name in files:
            continue
        if len(files) >= 128:
            raise ValueError("Too many linked native libraries")
        library = next((p for base in paths if (p := image_file(root, base + "/" + name))), None)
        if not library:
            raise ValueError("Missing image library " + name)
        files[name] = library
        pending.extend(elf_dependencies(library)[1])
    return files, Path(loader).name


def runtime_location(root, runtime):
    candidates = {
        "python": ["usr/local/bin/python3", "usr/bin/python3"],
        "node": ["usr/local/bin/node", "usr/bin/node"],
        "java": ["opt/java/openjdk/bin/java", "usr/bin/java", "opt/java/bin/java"],
    }
    for location in candidates[runtime]:
        binary = image_file(root, location)
        if binary:
            return binary
    raise ValueError("No matching " + runtime + " interpreter in the final image")


def copy_runtime_tree(root, source, target):
    """Copy a bounded runtime tree as regular files, dereferencing only in-image file links."""
    if not source.is_dir() or source.resolve() != source.absolute():
        raise ValueError("Invalid runtime directory")
    modules = []
    size = 0
    for count, item in enumerate(source.rglob("*")):
        if count > 60000:
            raise ValueError("Too many runtime files")
        relative = item.relative_to(source)
        # The package runs headless. Slim Python and JRE images ship GUI adapters without their X11 libraries.
        if ("__pycache__" in relative.parts or item.name in ("libawt_xawt.so", "libsplashscreen.so", "libjsound.so", "libjawt.so")
                or (item.name.startswith("_tkinter.") and relative.parent.name == "lib-dynload")):
            continue
        out = target / relative
        if not item.is_symlink() and item.is_dir():
            out.mkdir(parents=True, exist_ok=True)
            continue
        file = image_file(root, str(item.relative_to(root)))
        if not file:
            raise ValueError("Missing or unsafe file in runtime tree")
        size += file.stat().st_size
        if size > 512 * 1024 * 1024:
            raise ValueError("Runtime exceeds 512 MiB")
        out.parent.mkdir(parents=True, exist_ok=True)
        shutil.copyfile(file, out)
        out.chmod(0o755 if file.stat().st_mode & 0o111 else 0o644)
        if ".so" in item.name:
            with file.open("rb") as stream:
                if stream.read(4) == b"\x7fELF":
                    modules.append(file)
    return modules


def bundle_interpreter(root, runtime, destination):
    binary = runtime_location(root, runtime)
    home = binary.parent.parent
    prefix = destination / "sspks-runtime"
    (prefix / "bin").mkdir(parents=True)
    executable = prefix / "bin" / {"python": "python3", "node": "node", "java": "java"}[runtime]
    shutil.copyfile(binary, executable)
    executable.chmod(0o755)
    extra, modules = [], []
    exports = 'base=$(pwd -P)/sspks-runtime\nexport PATH="$base/bin:$PATH"\n'
    if runtime == "python":
        versions = [item for item in (home / "lib").glob("python3.*")
                    if re.fullmatch(r"python3[.][0-9]+", item.name) and (item / "os.py").is_file()]
        if len(versions) != 1:
            raise ValueError("Expected a single Python 3 standard library")
        modules = copy_runtime_tree(root, versions[0], prefix / "lib" / versions[0].name)
        exports += 'export PYTHONHOME="$base" PYTHONDONTWRITEBYTECODE=1 PYTHONNOUSERSITE=1\n'
    if runtime == "java":
        if not (home / "lib/server/libjvm.so").is_file():
            raise ValueError("The image needs a complete modular Java runtime")
        for folder in ("lib", "conf", "legal"):
            if (home / folder).is_dir():
                modules.extend(copy_runtime_tree(root, home / folder, prefix / folder))
        extra = [str((home / folder).relative_to(root)) for folder in ("lib", "lib/server", "lib/jli")]
        exports += 'export JAVA_HOME="$base"\n'
    files, loader = runtime_files(root, binary, str(home.relative_to(root)), extra, modules)
    return files, loader, exports, "./sspks-runtime/bin/" + executable.name


def export_application(root, directory, program, destination, runtime=None, bundle_runtime=False):
    if (directory != "." and not relative_path(directory)) or not relative_path(program):
        raise ValueError("Native paths must stay within the exported directory")
    app = root / directory
    entry = app / program
    if not app.is_dir() or not entry.is_file() or entry.resolve() != root.resolve() / directory / program:
        raise ValueError("Native entry not found at the reviewed path, or its path contains a link")
    if (app / "sspks-application.json").exists():
        raise ValueError("Reserved DSM manifest in native export. Use the explicit application bundle recipe.")
    for path in app.rglob("*"):
        mode = path.lstat().st_mode
        # npm installs relative command links. Only dereference direct files in this node_modules.
        if runtime == "node" and stat.S_ISLNK(mode) and path.parent.name == ".bin" and path.parent.parent.name == "node_modules":
            link = path.readlink()
            if len(link.parts) < 3 or link.parts[0] != ".." or ".." in link.parts[1:]:
                raise ValueError("Unexpected Node command link")
            modules = path.parent.parent
            target = modules.joinpath(*link.parts[1:])
            if not modules.is_relative_to(app) or target.resolve() != target.absolute() or not target.is_file():
                raise ValueError("Node command link leaves the application or targets a link")
            mode = target.stat().st_mode
        if not (stat.S_ISDIR(mode) or stat.S_ISREG(mode)) or mode & 0o6000:
            raise ValueError("Automatic native export only accepts regular files and directories without setuid/setgid")
    files, loader = {}, ""
    if bundle_runtime and runtime not in ("node", "python", "java"):
        raise ValueError("Invalid bundled runtime")
    if (bundle_runtime or runtime == "elf") and any((app / name).exists() for name in
            ("sspks-run", "sspks-libs", "sspks-runtime")):
        raise ValueError("Reserved native runtime output already exists")
    if runtime is None:
        require_static_elf(entry)
    elif runtime == "elf":
        files, loader = runtime_files(root, entry, directory)
    elif not (entry.stat().st_size and (
            runtime == "python" and program.endswith(".py") or
            runtime == "node" and program.endswith((".js", ".mjs", ".cjs")) or
            runtime == "java" and program.endswith(".jar") and zipfile.is_zipfile(entry))):
        raise ValueError("Invalid entry for the selected DSM runtime")
    shutil.copytree(app, destination)
    if runtime == "elf" or bundle_runtime:
        prefix, exports, binary = "", "", ""
        if bundle_runtime:
            files, loader, exports, binary = bundle_interpreter(root, runtime, destination)
            binary += " -jar " if runtime == "java" else " "
        if loader:
            libs = destination / "sspks-libs"
            libs.mkdir()
            for name, source in files.items():
                shutil.copyfile(source, libs / name)
                (libs / name).chmod(0o755 if name == loader else 0o644)
            prefix = "./sspks-libs/" + loader + " --library-path ./sspks-libs "
        launch = destination / "sspks-run"
        launch.write_text('#!/bin/sh\nset -eu\n' + exports + 'exec ' + prefix + binary + './' + program + ' "$@"\n')
        launch.chmod(0o755)
    print(f"Native export verified: {runtime or 'static ELF'}, {len(files)} runtime files.")


def build_native(file, digest, directory, program, runtime=None, compatible=None, bundle_runtime=False):
    manifest = Path(file)
    if (file not in ("Dockerfile", "Containerfile") or manifest.is_symlink() or not manifest.is_file()
            or manifest.stat().st_size > 65536):
        raise ValueError("Container file changed. Re-analyze the entry and runtime before building.")
    runpy.run_path(str(Path(__file__).with_name("sspks_recipe.py")))["verify"](manifest, digest, compatible)
    destination = Path("sspks-native")
    if destination.exists() or destination.is_symlink():
        raise ValueError("Reserved native export path already exists")
    with tempfile.TemporaryDirectory(dir="/output") as work:
        root = Path(work) / "rootfs"
        subprocess.run(["/bin/bash", "-ec", 'docker buildx build "$@"', "build", "--platform", TARGET_PLATFORM,
                        "--file", file, "--output", f"type=local,dest={root}", "."], check=True)
        export_application(root, directory, program, destination, runtime, bundle_runtime)


if __name__ == "__main__":
    parser = argparse.ArgumentParser()
    for name in ("file", "digest", "directory", "program"):
        parser.add_argument(name)
    parser.add_argument("--runtime", choices=("elf", "python", "node", "java"))
    parser.add_argument("--compatible")
    parser.add_argument("--bundle-runtime", action="store_true")
    try:
        build_native(**vars(parser.parse_args()))
    except ValueError as error:
        raise SystemExit(str(error)) from None
