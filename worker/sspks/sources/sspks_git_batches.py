"""Fetch missing Git blobs in independent verified packs, resumable across leases."""

from __future__ import annotations

import os
import shutil
import subprocess
import tempfile
from collections import deque
from concurrent.futures import FIRST_COMPLETED, ThreadPoolExecutor, wait
from contextvars import copy_context
from pathlib import Path

from sspks.runtime.sspks_core import COMMIT, require_active_attempt
from sspks.sources.sspks_resources import private_directory


class BatchUnsupported(Exception):
    """The server accepts commit fetches but cannot serve independent blob requests."""


def _inventory(git, stage):
    # Reading the object graph locally also works with old clients lacking GIT_NO_LAZY_FETCH.
    entries = git.read(stage, "ls-tree", "-r", "-z", git.commit).split(b"\0")
    blobs = dict.fromkeys(entry.split(b" ", 2)[2][:40].decode("ascii")
                          for entry in entries if b" blob " in entry[:16])
    graph = git.read(stage, "rev-list", "--objects", "--missing=print", "--no-object-names", git.commit)
    missing = {item[1:].decode("ascii") for item in graph.splitlines() if item.startswith(b"?")}
    if not missing.issubset(blobs) or not all(map(COMMIT.fullmatch, blobs)):
        raise ValueError("Incomplete tree metadata for the pinned Git commit")
    return len(blobs), [sha for sha in blobs if sha in missing]


def _metadata(git, stage, cache):
    if stage.is_dir():
        git.log("Resuming the pinned Git object inventory.")
        try:
            if (stage / "HEAD").is_file():
                return _inventory(git, private_directory(stage))
        except (subprocess.CalledProcessError, ValueError):
            pass
        git.log("Discarding an incomplete Git inventory.")
        shutil.rmtree(stage)
    for attempt in range(1, git.attempts + 1):
        with tempfile.TemporaryDirectory(prefix="scratch-", dir=stage.parent) as tmp:
            repo = Path(tmp) / "partial.git"
            git.init(repo)
            try:
                git.remote_fetch(repo, ["--filter=blob:none", "--depth=1", git.remote, git.refspec])
            except subprocess.CalledProcessError as error:
                if error.output != b"source-transient" or attempt == git.attempts:
                    raise
                git.log(f"Git tree transfer interrupted. Retrying ({attempt + 1}/{git.attempts}).")
                git.backoff(attempt)
                continue
            # A server without filter support may return the entire pack. That
            # is valid too. Do not let Git fetch a missing blob implicitly.
            for marker in repo.glob("objects/pack/*.promisor"):
                marker.unlink()
            if cache is not None:
                (repo / "objects/info").mkdir(exist_ok=True)
                (repo / "objects/info/alternates").write_bytes(os.fsencode(cache / "objects") + b"\n")
            inventory = _inventory(git, repo)
            repo.rename(stage)
            return inventory


def _read_pack(git, stage, group):
    # Each batch fetches into an empty object database. This avoids Git's
    # connectivity walk treating intentionally missing objects as corruption.
    with tempfile.TemporaryDirectory(prefix="scratch-", dir=stage.parent) as tmp:
        repo = Path(tmp)
        git.init(repo)
        git.remote_fetch(repo, ["--no-write-fetch-head", git.remote, *group], blobs=True)
        got = git.read(repo, "cat-file", "--batch-all-objects", "--batch-check=%(objectname) %(objecttype)")
        if not set(group).issubset(line[:40].decode("ascii") for line in got.splitlines()
                                   if line.endswith(b" blob")):
            raise ValueError("Remote omitted requested Git blobs")
        # fetch.unpackLimit=1 keeps even a one-object batch in a self-contained pack.
        # Publish the index last so an interrupted move is never a cache hit.
        packs = list((repo / "objects/pack").glob("pack-*.pack"))
        if not packs:
            raise BatchUnsupported()
        for pack in packs:
            require_active_attempt()
            target = stage / "objects/pack" / pack.name
            os.replace(pack, target)
            os.replace(pack.with_suffix(".idx"), target.with_suffix(".idx"))
        return len(group)


def _transfer(git, stage, total, missing):
    verified = total - len(missing)
    git.log(f"Git objects: {verified}/{total} verified.")
    if not missing:
        return
    size = git.policy.get("batchSize", 180)
    workers = git.policy.get("concurrency", 4)
    adaptive = git.policy.get("adaptive", True)
    report_interval = max(1, total // 100)
    last_report = verified
    pending = deque((missing[start:start + size], 1) for start in range(0, len(missing), size))
    jobs = {}
    with ThreadPoolExecutor(max_workers=workers) as pool:
        try:
            while pending or jobs:
                git.remaining()
                while pending and len(jobs) < workers:
                    group, attempt = pending.popleft()
                    job = pool.submit(copy_context().run, _read_pack, git, stage, group)
                    jobs[job] = group, attempt
                ready, _ = wait(jobs, timeout=0.5, return_when=FIRST_COMPLETED)
                for job in ready:
                    group, attempt = jobs.pop(job)
                    try:
                        verified += job.result()
                        if verified == total or verified - last_report >= report_interval:
                            git.log(f"Git objects: {verified}/{total} verified.")
                            last_report = verified
                    except subprocess.CalledProcessError as error:
                        if error.output != b"source-transient" or attempt >= git.attempts:
                            raise
                        git.backoff(attempt)
                        if adaptive:
                            workers = max(1, workers // 2)
                        if adaptive and len(group) > 1:
                            midpoint = len(group) // 2
                            pending.appendleft((group[midpoint:], attempt + 1))
                            group = group[:midpoint]
                        pending.appendleft((group, attempt + 1))
                        git.log(f"Git batch interrupted. Retrying {len(group)} objects, concurrency {workers}.")
        except BaseException:
            for job in jobs:
                job.cancel()
            raise


def fetch_batches(git, folder, cache):
    stage = folder / ("partial-" + git.commit + ".git")
    resume = git.policy.get("resume", True)
    if not resume and stage.exists():
        shutil.rmtree(stage)
    try:
        total, missing = _metadata(git, stage, cache)
        _transfer(git, stage, total, missing)
        git.checkout(stage)
        if cache is not None:
            git.publish(cache)
    except Exception as error:
        # Keep verified packs for the next run after a transport failure or
        # cancellation. A malformed partial repository must be rebuilt.
        if stage.exists() and (not resume or isinstance(error, (ValueError, BatchUnsupported))
                               or isinstance(error, subprocess.CalledProcessError)
                               and error.output in (b"fetch-source", b"source-integrity")):
            shutil.rmtree(stage)
        raise
    else:
        shutil.rmtree(stage)
