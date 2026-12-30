#!/usr/bin/env python3
"""Assemble an application payload and approved DSM metadata into an SPK."""

import argparse
import gzip
import io
import shutil
import tarfile
import tempfile
from pathlib import Path

DEFAULT_PRIVILEGE = b'{"defaults":{"run-as":"package"}}\n'

DEFAULT_ICONS = {"PACKAGE_ICON.PNG": "default-package-icon-64.png",
                 "PACKAGE_ICON_256.PNG": "default-package-icon-256.png"}

LIFECYCLE_HOOKS = ("preinst", "postinst", "preuninst", "postuninst", "preupgrade", "postupgrade")
NOOP_HOOK = b"#!/bin/sh\nexit 0\n"

PACKAGE_ENTRIES = ("INFO", "scripts", "conf", "WIZARD_UIFILES", "PACKAGE_ICON.PNG", "PACKAGE_ICON_256.PNG")


def validate_payload(payload):
    """Reject device entries and links that leave the application payload."""
    for entry in payload.rglob("*"):
        if entry.is_symlink():
            target = entry.readlink()
            if target.is_absolute() or not entry.resolve().is_relative_to(payload):
                raise ValueError(f"Payload symlink leaves the package: {entry.relative_to(payload)}")
        elif not (entry.is_file() or entry.is_dir()):
            raise ValueError(f"Unsupported payload entry: {entry.relative_to(payload)}")


def normalize_entry(entry):
    """Remove build-host metadata while preserving permissions and link targets."""
    entry.mtime = 0
    entry.uid = entry.gid = 0
    entry.uname = entry.gname = "root"
    return entry


def normalize_script(entry):
    """DSM runs these root-owned hooks as the package account, outside the build workspace."""
    entry.mode = 0o755
    return normalize_entry(entry)


def validate_script(path):
    """Require an executable file with an interpreter declaration."""
    if path.is_symlink() or not path.is_file() or not (path.stat().st_mode & 0o111):
        raise ValueError(f"DSM {path.name} must be a regular executable script")
    with path.open("rb") as script:
        if not script.readline(256).startswith(b"#!/"):
            raise ValueError(f"DSM {path.name} must declare its interpreter")


def package_spk(payload, metadata, destination):
    """Create the DSM package archive without running application or lifecycle code."""
    if not payload.is_dir() or not any(payload.iterdir()):
        raise ValueError("The application payload must be a nonempty directory")
    scripts = metadata / "scripts"
    if not (metadata / "INFO").is_file() or not scripts.is_dir() or scripts.is_symlink():
        raise ValueError("The DSM configuration must provide INFO and scripts")
    validate_script(scripts / "start-stop-status")
    for script in scripts.iterdir():
        validate_script(script)
    missing_hooks = []
    for name in LIFECYCLE_HOOKS:
        hook = scripts / name
        if not hook.exists():
            missing_hooks.append(name)
    if destination.is_relative_to(payload) or destination.is_relative_to(metadata):
        raise ValueError("The destination must be outside the input directories")

    validate_payload(payload)
    with tempfile.TemporaryDirectory() as directory:
        archive = Path(directory) / "package.tgz"
        spk = Path(directory) / "package.spk"
        with archive.open("wb") as output:
            with gzip.GzipFile(filename="", mode="wb", fileobj=output, mtime=0) as compressed:
                with tarfile.open(fileobj=compressed, mode="w") as package:
                    for entry in sorted(payload.iterdir()):
                        package.add(entry, arcname=entry.name, filter=normalize_entry)

        archive.chmod(0o644)
        with tarfile.open(spk, "w") as package:
            package.add(archive, arcname="package.tgz", filter=normalize_entry)
            for name in PACKAGE_ENTRIES:
                entry = metadata / name
                if name in DEFAULT_ICONS and not entry.exists():
                    entry = Path(__file__).resolve().parent / "sspks/assets" / DEFAULT_ICONS[name]
                if entry.exists() or name in DEFAULT_ICONS:
                    package.add(entry, arcname=name, filter=normalize_script if name == "scripts" else normalize_entry)
            for name in missing_hooks:
                hook = tarfile.TarInfo(f"scripts/{name}")
                hook.size = len(NOOP_HOOK)
                package.addfile(normalize_script(hook), io.BytesIO(NOOP_HOOK))
            if not (metadata / "conf" / "privilege").exists():
                privilege = tarfile.TarInfo("conf/privilege")
                privilege.size = len(DEFAULT_PRIVILEGE)
                package.addfile(normalize_entry(privilege), io.BytesIO(DEFAULT_PRIVILEGE))

        with destination.open("xb") as output, spk.open("rb") as source:
            shutil.copyfileobj(source, output)


def main():
    """Read the payload, DSM configuration and output paths."""
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("payload", type=Path)
    parser.add_argument("metadata", type=Path)
    parser.add_argument("destination", type=Path)
    args = parser.parse_args()
    package_spk(args.payload.resolve(), args.metadata.resolve(), args.destination.absolute())


if __name__ == "__main__":
    main()
