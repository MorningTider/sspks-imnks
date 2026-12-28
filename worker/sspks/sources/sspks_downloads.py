"""Explicit, checksum-pinned script inputs. Requests never carry Git or Worker credentials."""
from __future__ import annotations

from contextlib import contextmanager
from dataclasses import dataclass
import fcntl
import hashlib
import http.client
import os
from pathlib import Path
import re
import shutil
import ssl
import stat
import time
from urllib.parse import urlsplit

from sspks.build.sspks_auto_dependencies import check, remaining, https_client, DependencyFetchUnavailable
from sspks.sources.sspks_cache import account, byte_limit
from sspks.runtime.sspks_core import GITHUB_REPOSITORY, DependencyArchiveError
from sspks.build.sspks_dependencies import dependency_log
from sspks.sources.sspks_resources import Adapters, POLICY, SOURCE, private_directory, resource_cache_root, retry_transient
from sspks.runtime.sspks_workspace import minimum_workspace_bytes

NAME = re.compile(r"[a-zA-Z0-9][a-zA-Z0-9._+-]{0,254}")
DIGEST = re.compile(r"sha256:[a-f0-9]{64}")
REDIRECTS = {"release-assets.githubusercontent.com", "objects.githubusercontent.com"}
MAX_BYTES = 2 * 1024**3


@dataclass(frozen=True)
class Download:
    name: str
    size: int
    digest: str
    host: str
    path: str
    release: bool = False


def public_asset(fields, task):
    check(len(fields) == 1, "Expected an exact GitHub Release asset name.")
    repo = GITHUB_REPOSITORY.fullmatch(task.get("repository") or "")
    tag = task.get("refName") or ""
    check(repo and not task.get("gitCredentialId") and re.fullmatch(r"[a-zA-Z0-9_.+-][a-zA-Z0-9_.+/-]{0,254}", tag)
          and all(part not in ("", ".", "..") for part in tag.split("/")), "Expected a public GitHub tag.")
    matches = [asset for asset in task.get("releaseAssets") or [] if asset["name"] == fields[0]]
    check(len(matches) == 1, "Missing or ambiguous pinned GitHub Release asset.")
    asset = matches[0]
    path = f"/{repo[1]}/{repo[2].removesuffix('.git')}/releases/download/{tag}/{fields[0]}"
    return Download(fields[0], asset["size"], asset["digest"], "github.com", path, True)


def approved_https(fields, task):
    check(len(fields) == 4 and re.fullmatch("[1-9][0-9]{0,9}", fields[1]),
          "Expected filename, bytes, sha256 digest and approved HTTPS URL.")
    name, size, digest, url = fields
    hosts = {value.strip().lower() for value in os.environ.get("SPK_WORKER_DOWNLOAD_HOSTS", "").split(",")}
    match = re.fullmatch(r"https://([a-z0-9.-]+)(/[A-Za-z0-9._+@/-]+)", url)
    check(match and match[1] in hosts and not {"", ".", ".."}.intersection(match[2].split("/")[1:]),
          "HTTPS origin or path is not approved for this Worker.")
    return Download(name, int(size), digest, match[1], match[2])


DOWNLOADS = Adapters({"release": public_asset, "https": approved_https})


def requested_files(command, task):
    requests = {}
    for line in command.splitlines():
        if not line.strip():
            continue
        if not line.startswith("#"):
            break
        directive = re.fullmatch(r"# sspks-(release|https)=(.*)", line)
        if not directive:
            continue
        check(task and not task.get("replay"), "Pinned script downloads are unavailable during replay.")
        spec = DOWNLOADS.acquire(directive[1], directive[2].split(), task)
        check(NAME.fullmatch(spec.name) and spec.name not in requests and type(spec.size) is int
              and 0 < spec.size <= MAX_BYTES and DIGEST.fullmatch(spec.digest or ""),
              "Invalid or duplicate resource pin.")
        requests[spec.name] = spec
    check(len(requests) <= 32 and sum(item.size for item in requests.values()) <= MAX_BYTES,
          "Script resource count or size exceeds the step budget.")
    return list(requests.values())


def receive(item, file, deadline, resume):
    offset = file.stat().st_size if resume and file.exists() else 0
    if offset == item.size:
        return
    if offset > item.size:
        offset = 0
    host, path = item.host, item.path
    headers = {"Accept-Encoding": "identity", "User-Agent": "SSPKS-Worker/1"}
    if offset:
        headers["Range"] = f"bytes={offset}-"
    for hop in range(2):
        client = https_client(host, deadline, kind="github" if item.release else "dependency")
        try:
            client.request("GET", path, headers=headers)
            with client.getresponse() as response:
                if not hop and item.release and response.status in (301, 302, 303, 307, 308):
                    location = urlsplit(response.getheader("Location") or "")
                    check(location.scheme == "https" and location.netloc in REDIRECTS and not location.fragment
                          and location.path.startswith("/") and not location.path.startswith("//"),
                          "Unapproved GitHub Release redirect.")
                    host = location.netloc
                    path = location.path + ("?" + location.query if location.query else "")
                    continue
                if response.status in (408, 429, 500, 502, 503, 504):
                    raise DependencyFetchUnavailable(f"Temporary resource response HTTP {response.status}.")
                if response.status == 200:
                    offset = 0
                else:
                    check(offset and response.status == 206 and response.getheader("Content-Range") ==
                          f"bytes {offset}-{item.size-1}/{item.size}", "Resource range or HTTP response rejected.")
                check(response.getheader("Content-Encoding", "identity") == "identity"
                      and response.getheader("Content-Length") in (None, str(item.size - offset)),
                      "Resource length or encoding mismatch.")
                with file.open("ab" if offset else "wb") as output:
                    while True:
                        timeout = remaining(deadline)
                        if client.sock:
                            client.sock.settimeout(timeout)
                        chunk = response.read1(min(256 * 1024, item.size - offset + 1))
                        if not chunk:
                            break
                        offset += len(chunk)
                        check(offset <= item.size, "Oversized resource.")
                        output.write(chunk)
                if offset != item.size:
                    raise DependencyFetchUnavailable("Incomplete resource response.")
                return
        except ssl.SSLCertVerificationError:
            raise DependencyArchiveError("Resource certificate verification failed.") from None
        except (http.client.HTTPException, ConnectionError, TimeoutError, OSError) as error:
            if isinstance(error, OSError) and error.filename:
                raise DependencyArchiveError("Cannot write resource.") from None
            raise DependencyFetchUnavailable("Resource transfer interrupted.") from None
        finally:
            client.close()


@contextmanager
def locked(directory, deadline):
    # Protect shared cache entries and eviction while another process uses the same directory.
    with os.fdopen(os.open(directory / ".lock", os.O_RDWR | os.O_CREAT | os.O_NOFOLLOW, 0o600), "r+b") as handle:
        while True:
            remaining(deadline)
            try:
                fcntl.flock(handle, fcntl.LOCK_EX | fcntl.LOCK_NB)
                break
            except BlockingIOError:
                time.sleep(.1)
        yield


def verified(path, item, deadline):
    if not path.exists() or path.stat().st_size != item.size:
        return False
    digest = hashlib.sha256()
    with path.open("rb") as stream:
        while chunk := stream.read(256 * 1024):
            remaining(deadline)
            digest.update(chunk)
    return "sha256:" + digest.hexdigest() == item.digest


def stage_downloads(step, workspace, index, environment, deadline, log_path):
    task = SOURCE.get()
    items = requested_files(step.get("command") or "", task)
    if not items:
        return
    policy = POLICY.get()
    reuse = policy.get("cacheEnabled", True)
    output = workspace / f"stage-{index}-resources"
    output.mkdir()
    cache = private_directory(resource_cache_root() / "downloads") if reuse else private_directory(
        workspace / f"stage-{index}-transfers")
    limit = policy.get("cacheMaxMiB", 4096) * 1024**2
    if reuse:
        limit = byte_limit(limit)
    scope = [task.get("projectId"), task.get("repository"), task.get("targetPlatform")]

    def log(message):
        dependency_log(log_path, message)

    # Use a single bounded cache per host, including partial files, with an atomic final rename.
    for item in items:
        key = hashlib.sha256(repr([scope, item.host, item.path, item.digest, item.size]).encode()).hexdigest()
        target, part = cache / key, cache / (key + ".part")
        with locked(cache, deadline):
            entries = []
            for candidate in cache.iterdir():
                if candidate.name == ".lock":
                    continue
                info = candidate.lstat()
                check(re.fullmatch("[a-f0-9]{64}([.]part)?", candidate.name)
                      and stat.S_ISREG(info.st_mode) and info.st_nlink == 1, "Unsafe download cache entry.")
                if candidate not in (target, part):
                    entries.append((info.st_mtime, candidate, info.st_size))
            size = item.size
            for _, candidate, length in sorted(entries, reverse=True):
                if size + length > limit:
                    candidate.unlink()
                    if reuse:
                        account(removed=length)
                else:
                    size += length
            check(shutil.disk_usage(output).free >= item.size + minimum_workspace_bytes(),
                  "Insufficient disk for script input.")
            if verified(target, item, deadline):
                os.utime(target)
                if reuse:
                    account(hits=1)
                log(f"Verified cached input {item.name} {item.digest}.")
            else:
                if reuse:
                    account(misses=1)
                target.unlink(missing_ok=True)
                resume = policy.get("resume", True) and item.size <= limit
                try:
                    retry_transient(lambda: receive(item, part, deadline, resume), deadline, log,
                                    DependencyFetchUnavailable)
                    check(verified(part, item, deadline), "Script input SHA-256 mismatch.")
                    part.replace(target)
                except DependencyFetchUnavailable:
                    if not resume:
                        part.unlink(missing_ok=True)
                    raise
                except Exception:
                    part.unlink(missing_ok=True)
                    raise
                log(f"Downloaded and verified {item.name} {item.digest}.")
            shutil.copyfile(target, output / item.name)
            (output / item.name).chmod(0o444)
            if not reuse or item.size > limit:
                target.unlink()
    environment["SPK_WORKER_RESOURCES"] = str(output)
