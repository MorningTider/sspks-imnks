#!/usr/bin/env python3
"""Verify the published package and download responses for a DS920+ source."""

import argparse
import hashlib
import json
from urllib.parse import urlencode
from urllib.request import Request, urlopen


def verify(repository, package_id, version, dsm_minor, dsm_build):
    """Check catalog selection, full download integrity and one byte range."""
    query = urlencode({
        "unique": "synology_geminilake_920+",
        "arch": "geminilake",
        "major": "7",
        "minor": dsm_minor,
        "build": dsm_build,
    })
    separator = "&" if "?" in repository else "?"
    with urlopen(repository + separator + query, timeout=15) as response:
        packages = json.load(response)["packages"]
    matches = [package for package in packages if package["package"] == package_id]
    if len(matches) != 1 or matches[0]["version"] != version:
        versions = ", ".join(package["version"] for package in matches) or "none"
        raise ValueError(f"Expected {package_id} {version}, catalog returned {versions}")
    package = matches[0]
    with urlopen(Request(package["link"], method="HEAD"), timeout=15) as response:
        if response.status != 200 or response.headers.get("Content-Length") != str(package["size"]):
            raise ValueError("HEAD response does not match the catalog size")
        etag = response.headers.get("ETag")
        if not etag or etag.startswith("W/"):
            raise ValueError("Download is missing a strong ETag")
    digest = hashlib.md5(usedforsecurity=False)
    size = 0
    with urlopen(package["link"], timeout=30) as response:
        if response.headers.get("ETag") != etag:
            raise ValueError("Full download ETag differs from HEAD")
        prefix = response.read(128)
        digest.update(prefix)
        size += len(prefix)
        while chunk := response.read(1024 * 1024):
            digest.update(chunk)
            size += len(chunk)
    if not prefix or size != package["size"] or digest.hexdigest() != package["md5"]:
        raise ValueError("Full download does not match the catalog size and MD5")

    end = len(prefix) - 1
    request = Request(package["link"], headers={"Range": f"bytes=0-{end}", "If-Range": etag})
    with urlopen(request, timeout=15) as response:
        if (response.status != 206
                or response.headers.get("ETag") != etag
                or response.headers.get("Content-Range") != f"bytes 0-{end}/{size}"
                or response.read(len(prefix) + 1) != prefix):
            raise ValueError("Range response does not match the complete download")
    print(f"{package_id} {version}: catalog, {size} bytes, MD5, ETag and HTTP 206 verified")


def main():
    """Read the expected package and target DSM version from the command line."""
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("repository")
    parser.add_argument("package")
    parser.add_argument("version")
    parser.add_argument("--dsm-minor", required=True)
    parser.add_argument("--dsm-build", required=True)
    args = parser.parse_args()
    verify(args.repository, args.package, args.version, args.dsm_minor, args.dsm_build)


if __name__ == "__main__":
    main()
