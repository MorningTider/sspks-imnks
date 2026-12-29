"""Pinned Git checkout, source archive verification and restoration."""

from __future__ import annotations

import base64
import gzip
import hashlib
import http.client
import io
import json
import os
import re
import shutil
import subprocess
import tarfile
import tempfile
import time
from pathlib import Path, PurePosixPath
from urllib.parse import urlsplit

from sspks.sources.sspks_resources import approved_proxy
from sspks.runtime.sspks_core import (
    COMMIT,
    GITHUB_REPOSITORY,
    GIT_FETCH_TIMEOUT,
    GIT_LOW_SPEED_SECONDS,
    GIT_TRANSIENT_ERROR,
    LOCAL_SOURCE_TIMEOUT,
    REPOSITORY_PATH,
    SOURCE_ARCHIVE_MAX_BYTES,
    SOURCE_ARCHIVE_TIMEOUT,
    SOURCE_FETCH_ATTEMPTS,
    SOURCE_TREE_MAX_BYTES,
    record_build_output,
    require_active_attempt,
    run_build_command,
)
from sspks.build.sspks_dependencies import (
    dependency_log,
    stage_dependency_directory,
)
from sspks.sources.sspks_git_acquire import DEFAULT_STRATEGIES, acquire_git
from sspks.runtime.sspks_workspace import (
    minimum_workspace_bytes,
)
from sspks.sources.sspks_images import (
    BoundedTarReader,
)


def classify_git_error(output):
    """Never persist text returned through an authenticated connection or proxy."""
    if re.search(rb"authentication failed|permission denied|returned error: (?:401|403|407)\b|"
                 rb"could not read (?:username|password)|proxy authentication required", output, re.I):
        return b"source-auth"
    if re.search(rb"certificate (?:verify|verification|problem)|repository [^\n]*not found|"
                 rb"returned error: 404\b|not our ref", output, re.I):
        return b"fetch-source"
    if GIT_TRANSIENT_ERROR.search(output) or re.search(
            rb"could not resolve (?:host|proxy)|early EOF|unexpected disconnect|"
            rb"returned error: (?:408|429|500)\b|curl (?:6|7|92)\b", output, re.I):
        return b"source-transient"
    return b"fetch-source"


def source_failure(error):
    """Classify fetch errors before any project command can have run."""
    if isinstance(error, (subprocess.TimeoutExpired, ConnectionError, TimeoutError)):
        return "source-transient"
    if isinstance(error, subprocess.CalledProcessError):
        output = error.output or b""
        if output in (b"source-auth", b"source-transient"):
            return output.decode()
        return classify_git_error(output).decode()
    return "fetch-source"


def fetch_public_git(command, environment, lock_fd, log_path, timeout=GIT_FETCH_TIMEOUT,
                     max_attempts=SOURCE_FETCH_ATTEMPTS, *, private=False):
    """Retry interrupted HTTPS transfers within one source-stage deadline."""
    deadline = time.monotonic() + timeout
    for attempt in range(max_attempts):
        try:
            remaining = deadline - time.monotonic()
            if remaining <= 0:
                raise subprocess.TimeoutExpired(command, timeout)
            if private:
                run_build_command(command, environment, lock_fd, log_path, timeout=remaining,
                                  classify_private=classify_git_error)
            else:
                run_build_command(command, environment, lock_fd, log_path, timeout=remaining)
            return
        except subprocess.TimeoutExpired:
            dependency_log(log_path, f"Git HTTPS {attempt + 1}/{max_attempts}: timed out (budget {timeout}s).")
            raise
        except subprocess.CalledProcessError as error:
            reason = source_failure(error)
            if private:
                dependency_log(log_path, f"Git HTTPS {attempt + 1}/{max_attempts}: {reason} (exit {error.returncode}).")
            if (attempt + 1 == max_attempts or time.monotonic() >= deadline
                    or reason != "source-transient"):
                raise
            require_active_attempt()
            message = f"Git HTTPS transfer was interrupted. Retrying ({attempt + 2}/{max_attempts}).\n"
            print(message.rstrip(), flush=True)
            record_build_output(message.encode())


def source_time_remaining(deadline):
    require_active_attempt()
    remaining = deadline - time.monotonic()
    if remaining <= 0:
        raise ValueError("The fixed source archive exceeded its time budget")
    return remaining


def read_github_source(host, path, target, limit, deadline):
    """Read a fixed official HTTPS endpoint without following redirects."""
    proxy = approved_proxy("github", None)
    timeout = min(source_time_remaining(deadline), 15)
    if proxy:
        route = urlsplit(proxy)
        connection = http.client.HTTPSConnection(route.hostname, route.port, timeout=timeout)
        connection.set_tunnel(host, 443)
    else:
        connection = http.client.HTTPSConnection(host, timeout=timeout)
    try:
        connection.request("GET", path, headers={"User-Agent": "SSPKS-Worker", "Accept-Encoding": "identity"})
        with connection.getresponse() as response:
            if response.status != 200 or response.getheader("Content-Encoding", "identity") != "identity":
                raise ValueError(f"GitHub source endpoint returned HTTP {response.status} or unsupported content")
            while block := response.read1(64 * 1024):
                source_time_remaining(deadline)
                limit -= len(block)
                if limit < 0:
                    raise ValueError("The fixed source response exceeds its size limit")
                target.write(block)
    except http.client.HTTPException as error:
        raise ValueError("The fixed source response could not be read") from error
    finally:
        connection.close()


def extract_source_tree(snapshot, source, deadline):
    """Extract one GitHub archive root, rejecting entries outside the checkout."""
    seen = set()
    root = None
    storage_remaining = shutil.disk_usage(source).free - minimum_workspace_bytes()
    block_size = os.statvfs(source).f_frsize

    def source_member(entry):
        nonlocal root, storage_remaining
        source_time_remaining(deadline)
        parts = PurePosixPath(entry.name).parts
        if (not parts or len(parts) > 129 or parts[0] in ("", "/", ".", "..")
                or any(part.casefold() in (".git", "..") or "\0" in part for part in parts)
                or not (entry.isdir() or entry.isfile() or entry.issym()) or entry.issparse()):
            raise ValueError("The source archive contains an unsupported path or file type")
        if root is None:
            root = parts[0]
        if parts[0] != root or (len(parts) == 1 and not entry.isdir()):
            raise ValueError("The source archive must contain one checkout directory")
        if len(parts) == 1:
            return None
        relative = "/".join(parts[1:])
        if relative in seen:
            raise ValueError("The source archive contains a duplicate path")
        seen.add(relative)
        storage_remaining -= max(1, (entry.size + block_size - 1) // block_size) * block_size
        if storage_remaining < 0 or len(seen) > 100_000:
            raise ValueError("The source archive exceeds the Worker extraction limit")
        return entry.replace(name=relative)

    remaining = min(SOURCE_TREE_MAX_BYTES, storage_remaining)
    with gzip.GzipFile(fileobj=snapshot) as compressed, tempfile.TemporaryFile(dir=source.parent) as expanded:
        while block := compressed.read(64 * 1024):
            source_time_remaining(deadline)
            remaining -= len(block)
            if remaining < 0:
                raise ValueError("The expanded source archive exceeds its size limit")
            expanded.write(block)
        expanded.seek(0)
        storage_remaining = shutil.disk_usage(source).free - minimum_workspace_bytes()
        with tarfile.open(fileobj=BoundedTarReader(expanded), mode="r:") as archive:
            for entry in archive:
                member = source_member(entry)
                if member is not None:
                    archive.extract(member, path=source, filter="data")


def prepare_github_source(owner, repo, commit, workspace, environment, lock_fd, timeout=SOURCE_ARCHIVE_TIMEOUT):
    """Build a local Git tree from the official archive and verify its pinned identity."""
    deadline = time.monotonic() + timeout
    metadata = io.BytesIO()
    read_github_source("api.github.com", f"/repos/{owner}/{repo}/git/commits/{commit}",
                       metadata, 1024 * 1024, deadline)
    document = json.loads(metadata.getvalue())
    if not isinstance(document, dict) or document.get("sha") != commit:
        raise ValueError("GitHub did not resolve the requested fixed commit")
    tree = document.get("tree")
    committer = document.get("committer")
    expected = tree.get("sha") if isinstance(tree, dict) else None
    mtime = committer.get("date") if isinstance(committer, dict) else None
    with tempfile.TemporaryFile(dir=workspace) as snapshot:
        limit = min(SOURCE_ARCHIVE_MAX_BYTES, shutil.disk_usage(workspace).free - minimum_workspace_bytes())
        read_github_source("codeload.github.com", f"/{owner}/{repo}/tar.gz/{commit}", snapshot, limit, deadline)
        snapshot.seek(0)
        verify_source_tree(snapshot, commit, expected, mtime, workspace, environment, lock_fd, deadline)


def verify_source_tree(snapshot, commit, expected, mtime, workspace, environment, lock_fd, deadline):
    if (not isinstance(expected, str) or not COMMIT.fullmatch(expected) or not isinstance(mtime, str)
            or not re.fullmatch(r"[0-9]{4}-[0-9]{2}-[0-9]{2}T[0-9]{2}:[0-9]{2}:[0-9]{2}Z", mtime)):
        raise ValueError("The source archive has invalid fixed commit metadata")
    with tempfile.TemporaryDirectory(dir=workspace) as directory:
        source = Path(directory)
        extract_source_tree(snapshot, source, deadline)
        git = ["git", "-C", str(source), "--git-dir", str(workspace / ".git"),
               "-c", "core.filemode=true", "-c", "core.autocrlf=false", "-c", "core.attributesFile=/dev/null"]
        index_environment = {**environment, "GIT_INDEX_FILE": str(workspace / "verified-source.index"),
                             "GIT_ATTR_NOSYSTEM": "1"}
        log_path = workspace / "fetch-source.log"
        run_build_command([*git, "add", "--all", "--force", "--", "."],
                          index_environment, lock_fd, log_path, timeout=source_time_remaining(deadline))
        observed = subprocess.check_output([*git, "write-tree"], env=index_environment, text=True,
                                           timeout=min(source_time_remaining(deadline), 15)).strip()
        if observed != expected:
            raise ValueError("The GitHub source archive does not match the fixed Git tree")
    environment["SPK_WORKER_VERIFIED_TREE"] = expected
    environment["SPK_WORKER_VERIFIED_MTIME"] = mtime
    dependency_log(workspace / "fetch-source.log", f"Verified GitHub source tree {expected} for commit {commit}.")


def restore_source_archive(task, digest, workspace, environment, lock_fd):
    """Mount a prepared archive for the claimed commit without network access."""
    deadline = time.monotonic() + LOCAL_SOURCE_TIMEOUT
    prepared = stage_dependency_directory(workspace, "source", digest, environment, deadline)
    match = GITHUB_REPOSITORY.fullmatch(task["repository"])
    with (prepared / "source.json").open("rb") as content:
        document = content.read(4097)
    if len(document) > 4096:
        raise ValueError("The prepared source archive metadata is too large")
    metadata = json.loads(document)
    if (not match or not isinstance(metadata, dict) or
            metadata.get("commit") != task["commitSha"] or
            not isinstance(metadata.get("owner"), str) or metadata["owner"].casefold() != match[1].casefold() or
            not isinstance(metadata.get("repository"), str) or
            metadata["repository"].casefold() != match[2].removesuffix(".git").casefold()):
        raise ValueError("The prepared source archive belongs to a different repository or commit")
    subprocess.run(["git", "init", "--quiet", "--template=", str(workspace)], env=environment,
                   check=True, timeout=source_time_remaining(deadline))
    with (prepared / "source.tar.gz").open("rb") as snapshot:
        verify_source_tree(snapshot, task["commitSha"], metadata.get("tree"), metadata.get("mtime"),
                           workspace, environment, lock_fd, deadline)


def fetch_pinned_source(task, workspace, environment, lock_fd, access, *, require_git_checkout=False):
    """Populate the private checkout at the commit pinned by the platform."""
    repository = task["repository"]
    commit = task["commitSha"]
    url = urlsplit(repository)
    if (url.scheme != "https" or not url.hostname or url.username is not None
            or url.query or url.fragment or not REPOSITORY_PATH.fullmatch(url.path)
            or any(part in (".", "..") for part in url.path.split("/"))
            or url.path.rstrip("/").endswith("/.git")
            or (url.hostname == "github.com" and "/" not in url.path.strip("/"))
            or not COMMIT.fullmatch(commit)):
        raise ValueError("Invalid source snapshot")
    remote = repository
    protocol = "https"
    mirror_directory = os.environ.get("SPK_WORKER_MIRROR_DIRECTORY")
    if mirror_directory and access is None:
        key = hashlib.sha256(repository.encode()).hexdigest()
        mirror = Path(mirror_directory) / f"{key}.git"
        if mirror.is_dir():
            probe = subprocess.run(
                ["git", "--git-dir", str(mirror), "cat-file", "-e", f"{commit}^{{commit}}"],
                env=environment, capture_output=True, timeout=10,
            )
            if probe.returncode == 0:
                remote = str(mirror.resolve())
                protocol = "file"
                git_config = workspace / "mirror.gitconfig"
                subprocess.run(
                    ["git", "config", "--file", str(git_config), "safe.directory", remote],
                    env=environment, check=True,
                )
                environment["GIT_CONFIG_GLOBAL"] = str(git_config)

    subprocess.run(["git", "init", "--quiet", "--template=", str(workspace)], env=environment, check=True)
    fetch_environment = environment.copy()
    proxy = approved_proxy("git", "SPK_GIT_HTTPS_PROXY") if protocol == "https" else None
    if proxy:
        fetch_environment["https_proxy"] = proxy
    ca_file = os.environ.get("SPK_GIT_CA_FILE")
    if ca_file and protocol == "https":
        fetch_environment["GIT_SSL_CAINFO"] = ca_file
    if access is not None:
        basic = base64.b64encode(f"{access['username']}:{access['secret']}".encode()).decode()
        fetch_environment.update({
            "GIT_CONFIG_COUNT": "1",
            "GIT_CONFIG_KEY_0": "http.extraHeader",
            "GIT_CONFIG_VALUE_0": f"Authorization: Basic {basic}",
        })
    require_active_attempt()
    fetch_command = [
        "git", "-C", str(workspace),
        "-c", "http.version=HTTP/1.1",
        "-c", "http.followRedirects=false",
        "-c", "protocol.allow=never",
        "-c", f"protocol.{protocol}.allow=always",
        "fetch", "--no-tags", "--depth=1", remote, commit,
    ]
    # Older servers do not include the policy in the task lease.
    policy = task.get("gitFetchSettings") or {}
    timeout = policy.get("timeoutSeconds", GIT_FETCH_TIMEOUT)
    low_speed = policy.get("lowSpeedSeconds", GIT_LOW_SPEED_SECONDS)
    attempts = policy.get("maxAttempts", SOURCE_FETCH_ATTEMPTS)
    archive_timeout = policy.get("archiveTimeoutSeconds", SOURCE_ARCHIVE_TIMEOUT)
    log_path = workspace / "fetch-source.log"
    if protocol == "file":
        run_build_command(fetch_command, fetch_environment, lock_fd, log_path, timeout=LOCAL_SOURCE_TIMEOUT)
        return

    github = GITHUB_REPOSITORY.fullmatch(repository)
    private = access is not None or bool(proxy)
    fallback = bool(policy.get("archiveFallback", True) and not require_git_checkout
                    and github and not private and not ca_file and hasattr(tarfile, "data_filter")
                    and "source-archive" in policy.get("strategies", DEFAULT_STRATEGIES))
    fetch_environment["LC_ALL"] = "C"
    fetch_command[1:1] = ["-c", "http.lowSpeedLimit=1", "-c", f"http.lowSpeedTime={low_speed}"]
    try:
        if any(key in policy for key in ("strategies", "cacheEnabled", "batchEnabled")):
            dependency_log(log_path, f"Git HTTPS: timeout {timeout}s, low-speed window {low_speed}s, "
                           f"official archive fallback {fallback}.")
            acquire_git(task, workspace, environment, fetch_environment, lock_fd, access, classify_git_error)
        elif private:
            dependency_log(log_path, f"Git HTTPS: private transport, timeout {timeout}s, up to {attempts} attempts.")
            fetch_public_git(fetch_command, fetch_environment, lock_fd, log_path, timeout, attempts, private=True)
        else:
            dependency_log(log_path, f"Git HTTPS: timeout {timeout}s, low-speed window {low_speed}s, "
                           f"up to {attempts} attempts, official archive fallback {fallback}.")
            fetch_public_git(fetch_command, fetch_environment, lock_fd, log_path, timeout, attempts)
    except (subprocess.TimeoutExpired, subprocess.CalledProcessError) as error:
        if not fallback or source_failure(error) != "source-transient":
            raise
        owner, repo = github.groups()
        dependency_log(log_path, "Trying the official GitHub source archive.")
        prepare_github_source(owner, repo.removesuffix(".git"), commit, workspace, environment, lock_fd, archive_timeout)
