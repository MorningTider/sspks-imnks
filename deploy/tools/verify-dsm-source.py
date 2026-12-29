#!/usr/bin/env python3
"""Verify a DSM catalog and its download route, using DS920+ as the default target."""

import argparse
from datetime import datetime
import gzip
import hashlib
import json
import re
from pathlib import Path
from urllib.parse import parse_qs, urlencode, urlsplit
from urllib.request import HTTPRedirectHandler, ProxyHandler, Request, build_opener, urlopen


DS920_MODEL = "synology_geminilake_920+"
NGINX_COMBINED_DOWNLOAD = re.compile(
    r'\[([^]]+)\] "(GET|HEAD) (\S+) HTTP/[^"]+" (\d{3}) (\d+) "[^"]*" "([^"]*)"'
)


class RejectRedirects(HTTPRedirectHandler):
    """Route verification must test the announced origin, including its range responses."""

    def redirect_request(self, *args, **kwargs):
        raise ValueError("Unexpected redirect during download route verification")


def check_route(package, expected_base, fetch):
    """Require the expected local artifact paths before fetching any file from a catalog."""
    base = expected_base.rstrip("/")
    parsed = urlsplit(base)
    if (parsed.scheme not in ("https", "http") or not parsed.hostname or parsed.username is not None
            or parsed.query or parsed.fragment):
        raise ValueError("Expected an HTTP(S) download base without credentials, query or fragment")
    match = re.fullmatch(re.escape(base) + r"/downloads/([0-9a-f-]{36})[.]spk", package.get("link", ""))
    if match is None:
        raise ValueError("SPK does not use the expected local download base")
    icons = package.get("thumbnail", [])
    if not icons:
        return
    if icons != [f"{base}/downloads/{match[1]}/icon.png"]:
        raise ValueError("Icon and SPK do not use the same download base and artifact")
    with fetch(icons[0], timeout=15) as response:
        if response.status != 200 or response.read(8) != b"\x89PNG\r\n\x1a\n":
            raise ValueError("The published icon is unavailable or invalid")


def select_package(request, package_id, version, fetch=urlopen):
    """Return the unique expected package from a DSM catalog response."""
    with fetch(request, timeout=15) as response:
        packages = json.load(response)["packages"]
    matches = [package for package in packages if package["package"] == package_id]
    if len(matches) != 1 or matches[0]["version"] != version:
        versions = ", ".join(package["version"] for package in matches) or "none"
        raise ValueError(f"{request.get_method()} catalog expected {package_id} {version}, returned {versions}")
    return matches[0]


def verify(repository, package_id, version, dsm_minor, dsm_build, expected_sha256=None, channel="stable",
           expected_base=None, unique=DS920_MODEL, arch="geminilake", dsm_major="7"):
    """Check both catalog methods, full download integrity and conditional range requests."""
    if expected_base is not None and not expected_sha256:
        raise ValueError("--expected-download-base requires --expected-sha256")
    fetch = build_opener(ProxyHandler({}), RejectRedirects()).open if expected_base is not None else urlopen
    query = urlencode({
        "unique": unique,
        "arch": arch,
        "major": dsm_major,
        "minor": dsm_minor,
        "build": dsm_build,
        "package_update_channel": channel,
    })
    separator = "&" if "?" in repository else "?"
    package = select_package(Request(repository + separator + query), package_id, version, fetch)
    post_package = select_package(Request(repository, data=query.encode("ascii")), package_id, version, fetch)
    for field in ("link", "size", "md5"):
        if package[field] != post_package[field]:
            raise ValueError(f"GET and POST catalogs disagree on {field} for {package_id} {version}")
    if expected_base is not None:
        if package.get("thumbnail") != post_package.get("thumbnail"):
            raise ValueError("GET and POST catalogs disagree on thumbnail")
        check_route(package, expected_base, fetch)
    with fetch(Request(package["link"], method="HEAD"), timeout=15) as response:
        if response.status != 200 or response.headers.get("Content-Length") != str(package["size"]):
            raise ValueError("HEAD response does not match the catalog size")
        etag = response.headers.get("ETag")
        if not etag or etag.startswith("W/"):
            raise ValueError("Download is missing a strong ETag")
    digest = hashlib.md5(usedforsecurity=False)
    sha256 = hashlib.sha256()
    size = 0
    with fetch(package["link"], timeout=30) as response:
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
    if expected_base is not None and etag != f'"{sha256.hexdigest()}"':
        raise ValueError("Route ETag differs from the downloaded artifact SHA-256")
    if not prefix or size != package["size"] or digest.hexdigest() != package["md5"]:
        raise ValueError("Full download does not match the catalog size and MD5")

    if expected_sha256 is not None and sha256.hexdigest() != expected_sha256:
        raise ValueError("Full download SHA-256 differs from the approved artifact")

    end = len(prefix) - 1
    request = Request(package["link"], headers={"Range": f"bytes=0-{end}", "If-Range": etag})
    with fetch(request, timeout=15) as response:
        if (response.status != 206
                or response.headers.get("ETag") != etag
                or response.headers.get("Content-Range") != f"bytes 0-{end}/{size}"
                or response.read(len(prefix) + 1) != prefix):
            raise ValueError("Range response does not match the complete download")
    request = Request(package["link"], headers={
        "Range": "bytes=1-", "If-Range": f'"stale-{sha256.hexdigest()}"',
    })
    with fetch(request, timeout=15) as response:
        if (response.status != 200
                or response.headers.get("ETag") != etag
                or response.headers.get("Content-Length") != str(size)
                or response.headers.get("Content-Range") is not None
                or response.read(len(prefix)) != prefix):
            raise ValueError("A stale If-Range validator did not restart the download")
    checks = "MD5, SHA-256, ETag" if expected_sha256 is not None else "MD5, ETag"
    print(f"{package_id} {version}: GET and POST catalogs, {size} bytes, {checks} and conditional downloads verified")
    return package


def check_target(args):
    """Match the identifier and chip before trusting download evidence."""
    match = re.fullmatch(r"synology_(x86_64|[a-z0-9]{1,40})_([a-z0-9][a-z0-9+_.-]{0,63})", args.unique)
    if not match or match[1] != args.arch or args.arch == "noarch" or args.arch.startswith("mips"):
        raise ValueError("Use a matching DSM --unique and --arch")
    if (not re.fullmatch(r"[1-9][0-9]?", args.dsm_major) or int(args.dsm_major) < 7
            or not re.fullmatch(r"[0-9]{1,2}", args.dsm_minor) or not re.fullmatch(r"[0-9]{1,8}", args.dsm_build)):
        raise ValueError("Expected a DSM 7 or newer version and numeric build")


def download_reference(args):
    """Identify the package whose bytes were checked before the DSM test."""
    return {
        "unique": args.unique,
        "arch": args.arch,
        "dsm_major": args.dsm_major,
        "repository_sha256": hashlib.sha256(args.repository.encode("utf-8")).hexdigest(),
        "package": args.package,
        "version": args.version,
        "dsm_minor": args.dsm_minor,
        "dsm_build": args.dsm_build,
        "channel": args.channel,
        "sha256": args.expected_sha256,
    }


def matches_reference(saved, args):
    """References from the original CLI were restricted to one fixed target."""
    expected = download_reference(args)
    if saved == expected:
        return True
    if (args.unique, args.arch, args.dsm_major) != (DS920_MODEL, "geminilake", "7"):
        return False
    return saved == {k: v for k, v in expected.items() if k not in ("unique", "arch", "dsm_major")}


def download_evidence_path(link):
    path = urlsplit(link).path
    return re.sub(r"^(/api/public/acceptance)/[0-9a-f]{64}(/downloads/)", r"\1\2", path)


def verify_download_log(log_files, package, dsm_minor, dsm_build, since, from_version=None, *,
                        unique=DS920_MODEL, arch="geminilake", dsm_major="7"):
    """Find a complete package-center download for the requested DSM target."""
    expected_path = download_evidence_path(package["link"])
    expected_bytes = str(package["size"])
    mode = "upgrade" if from_version is not None else "install"
    expected_query = {
        "unique": [unique],
        "major": [dsm_major],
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
                if not agent.startswith(unique + " "):
                    continue
                uri = urlsplit(request)
                if download_evidence_path(uri.path) != expected_path:
                    continue
                query = parse_qs(uri.query, keep_blank_values=True)
                # Some DSM versions send an unescaped trailing + character.
                query["unique"] = [value.replace(" ", "+") for value in query.get("unique", [])]
                if (query.get("arch", [arch]) != [arch]
                        or query.get("pkg_version", [""]) != [from_version or ""]
                        or any(query.get(key) != value for key, value in expected_query.items())):
                    continue
                served_at = datetime.strptime(timestamp, "%d/%b/%Y:%H:%M:%S %z")
                if served_at < since:
                    continue
                if method == "GET" and status == "200" and size == expected_bytes:
                    print(f"{unique} {mode} download recorded at {served_at.isoformat()}: HTTP 200, {size} bytes")
                    return
                observations.add(f"{method} HTTP {status}, {size} bytes")
    detail = "; ".join(sorted(observations)) or "no matching DSM request"
    raise ValueError(f"No complete {unique} {mode} download since {since.isoformat()} ({detail})")


def main():
    """Read the expected package and target DSM version from the command line."""
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("repository")
    parser.add_argument("package")
    parser.add_argument("version")
    parser.add_argument("--unique", default=DS920_MODEL)
    parser.add_argument("--arch", default="geminilake")
    parser.add_argument("--dsm-major", default="7")
    parser.add_argument("--dsm-minor", required=True)
    parser.add_argument("--dsm-build", required=True)
    parser.add_argument("--expected-sha256", help="SHA-256 of the approved SPK artifact")
    parser.add_argument("--expected-download-base",
                        help="Require the announced SPK and icon under this entry, bypassing proxies and redirects")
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
    if args.access_log or args.save_reference or args.reference:
        try:
            check_target(args)
        except ValueError as error:
            parser.error(str(error))
    if args.expected_download_base is not None and args.reference:
        parser.error("Route checks require a live download, not a saved reference")
    if args.reference and not args.access_log:
        parser.error("--reference requires --access-log and --since")
    if args.expected_sha256 is not None:
        args.expected_sha256 = args.expected_sha256.lower()
    try:
        if args.reference:
            saved = json.loads(args.reference.read_text(encoding="utf-8"))
            if not isinstance(saved, dict) or not matches_reference(saved.get("target"), args):
                raise ValueError("The saved reference does not match the requested package and target")
            path, size = saved.get("path"), saved.get("size")
            if (not isinstance(path, str) or not path.startswith("/") or urlsplit(path).path != path
                    or type(size) is not int or size <= 0):
                raise ValueError("The saved reference has an invalid download path or size")
            package = {"link": path, "size": size}
        else:
            package = verify(args.repository, args.package, args.version, args.dsm_minor, args.dsm_build,
                             args.expected_sha256, channel=args.channel, expected_base=args.expected_download_base,
                             unique=args.unique, arch=args.arch, dsm_major=args.dsm_major)
        if args.save_reference:
            reference = {"target": download_reference(args), "path": download_evidence_path(package["link"]),
                         "size": package["size"]}
            with args.save_reference.open("x", encoding="utf-8") as output:
                json.dump(reference, output, indent=2)
                output.write("\n")
        if args.access_log:
            verify_download_log(args.access_log, package, args.dsm_minor, args.dsm_build,
                                since, from_version=args.from_version, unique=args.unique,
                                arch=args.arch, dsm_major=args.dsm_major)
    except (OSError, ValueError) as error:
        parser.exit(1, f"{error}\n")


if __name__ == "__main__":
    main()
