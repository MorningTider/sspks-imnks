#!/usr/bin/env python3
"""Verify the published package and download responses for a DS920+ source."""

import argparse
from datetime import datetime
import gzip
import hashlib
import json
import re
from pathlib import Path
from urllib.parse import parse_qs, urlencode, urlsplit
from urllib.request import Request, urlopen


DS920_MODEL = "synology_geminilake_920+"
NGINX_COMBINED_DOWNLOAD = re.compile(
    r'\[([^]]+)\] "(GET|HEAD) (\S+) HTTP/[^"]+" (\d{3}) (\d+) "[^"]*" "([^"]*)"'
)


def select_package(request, package_id, version):
    """Return the unique expected package from a DSM catalog response."""
    with urlopen(request, timeout=15) as response:
        packages = json.load(response)["packages"]
    matches = [package for package in packages if package["package"] == package_id]
    if len(matches) != 1 or matches[0]["version"] != version:
        versions = ", ".join(package["version"] for package in matches) or "none"
        raise ValueError(f"{request.get_method()} catalog expected {package_id} {version}, returned {versions}")
    return matches[0]


def verify(repository, package_id, version, dsm_minor, dsm_build, expected_sha256=None, channel="stable"):
    """Check both catalog methods, full download integrity and conditional range requests."""
    query = urlencode({
        "unique": DS920_MODEL,
        "arch": "geminilake",
        "major": "7",
        "minor": dsm_minor,
        "build": dsm_build,
        "package_update_channel": channel,
    })
    separator = "&" if "?" in repository else "?"
    package = select_package(Request(repository + separator + query), package_id, version)
    post_package = select_package(Request(repository, data=query.encode("ascii")), package_id, version)
    for field in ("link", "size", "md5"):
        if package[field] != post_package[field]:
            raise ValueError(f"GET and POST catalogs disagree on {field} for {package_id} {version}")
    with urlopen(Request(package["link"], method="HEAD"), timeout=15) as response:
        if response.status != 200 or response.headers.get("Content-Length") != str(package["size"]):
            raise ValueError("HEAD response does not match the catalog size")
        etag = response.headers.get("ETag")
        if not etag or etag.startswith("W/"):
            raise ValueError("Download is missing a strong ETag")
    digest = hashlib.md5(usedforsecurity=False)
    sha256 = hashlib.sha256()
    size = 0
    with urlopen(package["link"], timeout=30) as response:
        if response.headers.get("ETag") != etag:
            raise ValueError("Full download ETag differs from HEAD")
        prefix = response.read(128)
        digest.update(prefix)
        sha256.update(prefix)
        size += len(prefix)
        while chunk := response.read(1024 * 1024):
            digest.update(chunk)
            sha256.update(chunk)
            size += len(chunk)
    if not prefix or size != package["size"] or digest.hexdigest() != package["md5"]:
        raise ValueError("Full download does not match the catalog size and MD5")

    if expected_sha256 is not None and sha256.hexdigest() != expected_sha256:
        raise ValueError("Full download SHA-256 differs from the approved artifact")

    end = len(prefix) - 1
    request = Request(package["link"], headers={"Range": f"bytes=0-{end}", "If-Range": etag})
    with urlopen(request, timeout=15) as response:
        if (response.status != 206
                or response.headers.get("ETag") != etag
                or response.headers.get("Content-Range") != f"bytes 0-{end}/{size}"
                or response.read(len(prefix) + 1) != prefix):
            raise ValueError("Range response does not match the complete download")
    request = Request(package["link"], headers={
        "Range": "bytes=1-", "If-Range": f'"stale-{sha256.hexdigest()}"',
    })
    with urlopen(request, timeout=15) as response:
        if (response.status != 200
                or response.headers.get("ETag") != etag
                or response.headers.get("Content-Length") != str(size)
                or response.headers.get("Content-Range") is not None
                or response.read(len(prefix)) != prefix):
            raise ValueError("A stale If-Range validator did not restart the download")
    checks = "MD5, SHA-256, ETag" if expected_sha256 is not None else "MD5, ETag"
    print(f"{package_id} {version}: GET and POST catalogs, {size} bytes, {checks} and conditional downloads verified")
    return package


def download_reference(args):
    """Identify the package whose bytes were checked before the DSM test."""
    return {
        "repository_sha256": hashlib.sha256(args.repository.encode("utf-8")).hexdigest(),
        "package": args.package,
        "version": args.version,
        "dsm_minor": args.dsm_minor,
        "dsm_build": args.dsm_build,
        "channel": args.channel,
        "sha256": args.expected_sha256,
    }


def download_evidence_path(link):
    path = urlsplit(link).path
    return re.sub(r"^(/api/public/acceptance)/[0-9a-f]{64}(/downloads/)", r"\1\2", path)


def verify_download_log(log_files, package, dsm_minor, dsm_build, since, from_version=None):
    """Find a complete DS920+ package-center download in Nginx combined access logs."""
    expected_path = download_evidence_path(package["link"])
    expected_bytes = str(package["size"])
    mode = "upgrade" if from_version is not None else "install"
    expected_query = {
        "unique": [DS920_MODEL],
        "major": ["7"],
        "minor": [dsm_minor],
        "build": [dsm_build],
        "mode": [mode],
    }
    observations = set()
    for path in log_files:
        opener = gzip.open if path.suffix == ".gz" else open
        with opener(path, "rt", encoding="utf-8", errors="replace") as log:
            for line in log:
                match = NGINX_COMBINED_DOWNLOAD.search(line)
                if match is None:
                    continue
                timestamp, method, request, status, size, agent = match.groups()
                if not agent.startswith(DS920_MODEL + " "):
                    continue
                uri = urlsplit(request)
                if download_evidence_path(uri.path) != expected_path:
                    continue
                query = parse_qs(uri.query, keep_blank_values=True)
                if (query.get("pkg_version", [""]) != [from_version or ""]
                        or any(query.get(key) != value for key, value in expected_query.items())):
                    continue
                served_at = datetime.strptime(timestamp, "%d/%b/%Y:%H:%M:%S %z")
                if served_at < since:
                    continue
                if method == "GET" and status == "200" and size == expected_bytes:
                    print(f"DS920+ {mode} download recorded at {served_at.isoformat()}: HTTP 200, {size} bytes")
                    return
                observations.add(f"{method} HTTP {status}, {size} bytes")
    detail = "; ".join(sorted(observations)) or "no matching DSM request"
    raise ValueError(f"No complete DS920+ {mode} download since {since.isoformat()} ({detail})")


def main():
    """Read the expected package and target DSM version from the command line."""
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("repository")
    parser.add_argument("package")
    parser.add_argument("version")
    parser.add_argument("--dsm-minor", required=True)
    parser.add_argument("--dsm-build", required=True)
    parser.add_argument("--expected-sha256", help="SHA-256 of the approved SPK artifact")
    parser.add_argument("--channel", choices=["stable", "beta"], default="stable")
    parser.add_argument("--access-log", action="append", type=Path, metavar="FILE",
                        help="Nginx combined access log, with .gz support; repeat for rotated logs")
    parser.add_argument("--since", help="Start of the DSM test in ISO 8601 with a time zone")
    parser.add_argument("--from-version", help="Installed SPK version before an online upgrade")
    reference_group = parser.add_mutually_exclusive_group()
    reference_group.add_argument("--save-reference", type=Path, metavar="FILE",
                                 help="Save the verified download path and size before removing the test source")
    reference_group.add_argument("--reference", type=Path, metavar="FILE",
                                 help="Audit logs against a previously verified download without reaching the source")
    args = parser.parse_args()
    since = None
    if args.access_log:
        try:
            start = args.since or ""
            if start.endswith("Z"):
                start = start[:-1] + "+00:00"
            since = datetime.fromisoformat(start)
            if since.utcoffset() is None:
                raise ValueError
        except ValueError:
            parser.error("--access-log requires --since with a time zone, e.g. 2026-12-06T09:00:00+08:00")
    elif args.since is not None or args.from_version is not None:
        parser.error("--since and --from-version apply only with --access-log")
    if args.expected_sha256 is not None and not re.fullmatch("[0-9a-fA-F]{64}", args.expected_sha256):
        parser.error("--expected-sha256 must contain 64 hexadecimal characters")
    if (args.save_reference or args.reference) and args.expected_sha256 is None:
        parser.error("--save-reference and --reference require --expected-sha256")
    if args.reference and not args.access_log:
        parser.error("--reference requires --access-log and --since")
    if args.expected_sha256 is not None:
        args.expected_sha256 = args.expected_sha256.lower()
    try:
        if args.reference:
            saved = json.loads(args.reference.read_text(encoding="utf-8"))
            if not isinstance(saved, dict) or saved.get("target") != download_reference(args):
                raise ValueError("The saved reference does not match the requested package and target")
            path, size = saved.get("path"), saved.get("size")
            if (not isinstance(path, str) or not path.startswith("/") or urlsplit(path).path != path
                    or type(size) is not int or size <= 0):
                raise ValueError("The saved reference has an invalid download path or size")
            package = {"link": path, "size": size}
        else:
            package = verify(args.repository, args.package, args.version, args.dsm_minor, args.dsm_build,
                             args.expected_sha256, channel=args.channel)
        if args.save_reference:
            reference = {"target": download_reference(args), "path": download_evidence_path(package["link"]),
                         "size": package["size"]}
            with args.save_reference.open("x", encoding="utf-8") as output:
                json.dump(reference, output, indent=2)
                output.write("\n")
        if args.access_log:
            verify_download_log(args.access_log, package, args.dsm_minor, args.dsm_build,
                                since, from_version=args.from_version)
    except (OSError, ValueError) as error:
        parser.exit(1, f"{error}\n")


if __name__ == "__main__":
    main()
