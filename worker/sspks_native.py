"""Export a reviewed application directory in the isolated BuildKit client."""

import argparse
import runpy
import zipfile
from pathlib import Path
import re
import shutil
import stat
import struct
import subprocess
import tempfile


def require_static_amd64(path):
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
        if (header[:7] != b"\x7fELF\x02\x01\x01" or struct.unpack_from("<HH", header, 16) not in ((2, 62), (3, 62))):
            raise ValueError("Expected linux/amd64 ELF runtime")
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


def runtime_files(root, entry, directory):
    loader, pending = elf_dependencies(entry, True)
    if not loader:
        if pending:
            raise ValueError("Missing ELF interpreter")
        require_static_amd64(entry)
        return {}, ""
    if not re.fullmatch(r"/(?:usr/)?lib(?:64|/x86_64-linux-gnu)?/(?:ld-linux-x86-64\.so\.2|ld-musl-x86_64\.so\.1)", loader):
        raise ValueError("Unsupported linux/amd64 runtime loader")
    path = image_file(root, loader)
    if not path:
        raise ValueError("Missing image loader")
    files = {Path(loader).name: path}
    pending.extend(elf_dependencies(path, True)[1])
    paths = [directory + "/lib", "lib/x86_64-linux-gnu", "usr/lib/x86_64-linux-gnu",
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


def export_application(root, directory, program, destination, runtime=None):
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
        if not (stat.S_ISDIR(mode) or stat.S_ISREG(mode)) or mode & 0o6000:
            raise ValueError("Automatic native export only accepts regular files and directories without setuid/setgid")
    files, loader = {}, ""
    if runtime is None:
        require_static_amd64(entry)
    elif runtime == "elf":
        if (app / "sspks-run").exists() or (app / "sspks-libs").exists():
            raise ValueError("Reserved native runtime output already exists")
        files, loader = runtime_files(root, entry, directory)
    elif not (entry.stat().st_size and (
            runtime == "python" and program.endswith(".py") or
            runtime == "node" and program.endswith((".js", ".mjs", ".cjs")) or
            runtime == "java" and program.endswith(".jar") and zipfile.is_zipfile(entry))):
        raise ValueError("Invalid entry for the selected DSM runtime")
    shutil.copytree(app, destination)
    if runtime == "elf":
        prefix = ""
        if loader:
            libs = destination / "sspks-libs"
            libs.mkdir()
            for name, source in files.items():
                shutil.copyfile(source, libs / name)
                (libs / name).chmod(0o755 if name == loader else 0o644)
            prefix = "./sspks-libs/" + loader + " --library-path ./sspks-libs "
        launch = destination / "sspks-run"
        launch.write_text('#!/bin/sh\nexec ' + prefix + './' + program + ' "$@"\n')
        launch.chmod(0o755)
    print(f"Native export verified: {runtime or 'static ELF'}, {len(files)} runtime files.")


def build_native(file, digest, directory, program, runtime=None, compatible=None):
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
        subprocess.run(["/bin/bash", "-ec", 'docker buildx build "$@"', "build", "--platform", "linux/amd64",
                        "--file", file, "--output", f"type=local,dest={root}", "."], check=True)
        export_application(root, directory, program, destination, runtime)


if __name__ == "__main__":
    parser = argparse.ArgumentParser()
    for name in ("file", "digest", "directory", "program"):
        parser.add_argument(name)
    parser.add_argument("--runtime", choices=("elf", "python", "node", "java"))
    parser.add_argument("--compatible")
    try:
        build_native(**vars(parser.parse_args()))
    except ValueError as error:
        raise SystemExit(str(error)) from None
