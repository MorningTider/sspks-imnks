"""Export a reviewed application directory in the isolated BuildKit client."""

import hashlib
from pathlib import Path
import re
import shutil
import stat
import struct
import subprocess
import sys
import tempfile


def require_static_amd64(path):
    """Check the ELF program headers without running a build-controlled program or ldd."""
    metadata = path.lstat()
    if not stat.S_ISREG(metadata.st_mode) or not metadata.st_mode & stat.S_IXUSR:
        raise ValueError("Native entry must be a regular executable file")
    with path.open("rb") as binary:
        header = binary.read(64)
        if (len(header) != 64 or header[:7] != b"\x7fELF\x02\x01\x01"
                or struct.unpack_from("<HH", header, 16) not in ((2, 62), (3, 62))):
            raise ValueError("Native entry must be a linux/amd64 ELF executable. Check the runtime or use a container.")
        address, offset = struct.unpack_from("<QQ", header, 24)
        stride, count = struct.unpack_from("<HH", header, 54)
        if offset < 64 or stride != 56 or not 1 <= count <= 512 or offset + count * stride > metadata.st_size:
            raise ValueError("Invalid ELF program headers")
        binary.seek(offset)
        executable = False
        for _ in range(count):
            kind, flags, start, virtual, _, size, memory, _ = struct.unpack("<IIQQQQQQ", binary.read(stride))
            if kind in (2, 3):
                raise ValueError("Dynamic ELF runtime detected. Supply native libraries and a launch recipe or use a container.")
            if kind == 1:
                if size > memory or start + size > metadata.st_size:
                    raise ValueError("Invalid ELF load segment")
                if flags & 1 and address and virtual <= address < virtual + size:
                    executable = True
        if not executable:
            raise ValueError("ELF entry is outside executable segments")


def relative_path(name):
    return len(name) <= 180 and re.fullmatch(r"[A-Za-z0-9_][A-Za-z0-9_.-]*(?:/[A-Za-z0-9_][A-Za-z0-9_.-]*)*", name)


def export_application(root, directory, program, destination):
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
    require_static_amd64(entry)
    shutil.copytree(app, destination)
    print("Native export verified: static linux/amd64 executable, application files only.")


def build_native(file, digest, directory, program):
    manifest = Path(file)
    if (file not in ("Dockerfile", "Containerfile") or manifest.is_symlink() or not manifest.is_file()
            or manifest.stat().st_size > 65536 or hashlib.sha256(manifest.read_bytes()).hexdigest() != digest):
        raise ValueError("Container file changed. Re-analyze the entry and runtime before building.")
    destination = Path("sspks-native")
    if destination.exists() or destination.is_symlink():
        raise ValueError("Reserved native export path already exists")
    with tempfile.TemporaryDirectory(dir="/output") as work:
        root = Path(work) / "rootfs"
        subprocess.run(["/bin/bash", "-ec", 'docker buildx build "$@"', "build", "--platform", "linux/amd64",
                        "--file", file, "--output", f"type=local,dest={root}", "."], check=True)
        export_application(root, directory, program, destination)


if __name__ == "__main__":
    try:
        build_native(*sys.argv[1:])
    except ValueError as error:
        raise SystemExit(str(error)) from None
