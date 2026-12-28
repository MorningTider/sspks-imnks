#!/usr/bin/env python3
"""Exercise an offline Docker target and the production Worker SPK packager without publishing."""
import argparse
import hashlib
import json
import os
from pathlib import Path
import subprocess
import sys
import tempfile

sys.path.insert(0, str(Path(__file__).resolve().parents[1] / "worker"))

from sspks.runtime.sspks_core import host_architecture, worker_target_platform
from sspks.sources.sspks_images import inspect_cached_image
from sspks.packaging.sspks_package import assemble_spk, prepare_package_metadata, validate_spk


def probe(image):
    if not image or image.startswith("-") or any(c.isspace() for c in image):
        raise ValueError("Specify a trusted local image reference")
    target = worker_target_platform()
    evidence = inspect_cached_image(image, timeout=40)
    if not evidence or evidence[2] != target:
        raise ValueError("Cached image does not match " + target)
    arch = "arm64" if target == "linux/arm64" else "x86_64"
    machine = b"aarch64" if arch == "arm64" else b"x86_64"
    # No host mounts, container networking, registry pull, SPK installation or release.
    command = ["docker", "run", "--rm", "--pull=never", "--platform", target,
               "--network=none", "--read-only", "--cap-drop=ALL", "--security-opt=no-new-privileges",
               "--user=65534:65534", "--pids-limit=32", "--memory=128m", "--cpus=1",
               "--entrypoint=/bin/sh", evidence[1], "-ec", "uname -m; head -c 16777217 /bin/sh"]
    result = subprocess.run(command, capture_output=True, check=True, timeout=60)
    reported, _, binary = result.stdout.partition(b"\n")
    if reported != machine or not binary.startswith(b"\x7fELF") or len(binary) > 16 * 1024 * 1024:
        raise ValueError("Container did not produce the expected target and bounded ELF input")
    with tempfile.TemporaryDirectory() as root:
        directory = Path(root)
        payload = directory / "payload"
        payload.mkdir()
        program = payload / "probe"
        program.write_bytes(binary)
        program.chmod(0o755)
        recipe = {"template": "custom", "packageInfo":
                  f'package="ArchitectureProbe"\nversion="1.0"\narch="{arch}"\n',
                  "serviceScript": "#!/bin/sh\nexit 1\n"}
        metadata = prepare_package_metadata(directory, recipe, None)
        path = directory / "probe.spk"
        with (directory / "lock").open("xb") as lock:
            assemble_spk(payload, recipe, metadata, path, lambda _: None, dict(os.environ), lock.fileno())
        # A foreign ELF must also fail when presented to the exact same Worker.
        original = os.environ.get("SPK_WORKER_TARGET_PLATFORM")
        try:
            if host_architecture() == "arm64":
                os.environ["SPK_WORKER_TARGET_PLATFORM"] = "linux/amd64" if arch == "arm64" else "linux/arm64"
                try:
                    validate_spk(path, metadata, native=True)
                except ValueError as exc:
                    if "does not match" not in str(exc):
                        raise
                else:
                    raise ValueError("A foreign ELF was accepted")
        finally:
            if original is None:
                os.environ.pop("SPK_WORKER_TARGET_PLATFORM", None)
            else:
                os.environ["SPK_WORKER_TARGET_PLATFORM"] = original
        return {"host": host_architecture(), "target": target, "imageId": evidence[1],
                "uname": reported.decode(), "sha256": hashlib.sha256(path.read_bytes()).hexdigest(),
                "foreignTargetRejected": True if host_architecture() == "arm64" else None}


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("image", help="Trusted cached Linux image providing /bin/sh, uname and head")
    args = parser.parse_args()
    print(json.dumps(probe(args.image)))
