"""Policy-driven Git acquisition with isolated cache and transfer deadlines."""

from __future__ import annotations

import shutil
import subprocess
import tempfile
import time

from sspks.runtime.sspks_core import (
    GIT_FETCH_TIMEOUT, GIT_LOW_SPEED_SECONDS, SOURCE_FETCH_ATTEMPTS,
    require_active_attempt, run_build_command, stop_build_process, wait_for_build_process,
)
from sspks.build.sspks_dependencies import dependency_log
from sspks.sources.sspks_git_batches import BatchUnsupported, fetch_batches
from sspks.sources.sspks_cache import account
from sspks.sources.sspks_git_cache import git_store
from sspks.runtime.sspks_workspace import minimum_workspace_bytes


DEFAULT_STRATEGIES = ("local-cache", "git-fetch", "git-batch-fetch", "source-archive")


class SourceIntegrityError(ValueError):
    """The response cannot be verified against the pinned source identity."""


def git_retry_delay(attempt, backoff):
    return 2 ** (attempt - 1) if backoff == "exponential" else 1


def wait_git_retry(attempt, backoff, remaining):
    until = time.monotonic() + git_retry_delay(attempt, backoff)
    while (pause := until - time.monotonic()) > 0:
        time.sleep(min(remaining(), pause, 0.25))


def strategies(policy):
    order = policy.get("strategies", DEFAULT_STRATEGIES)
    if (not isinstance(order, (tuple, list)) or not all(s in DEFAULT_STRATEGIES for s in order)
            or "git-fetch" not in order or len(order) != len(set(order))
            or "local-cache" in order[1:] or "source-archive" in order[:-1]):
        raise ValueError("Invalid Git acquisition order")
    for name, low, high in (("concurrency", 1, 16), ("batchSize", 1, 1000), ("maxAttempts", 1, 5),
                            ("timeoutSeconds", 1, 900), ("lowSpeedSeconds", 1, 900),
                            ("archiveTimeoutSeconds", 1, 900), ("cacheMaxMiB", 128, 1048576)):
        if name in policy and (type(policy[name]) is not int or not low <= policy[name] <= high):
            raise ValueError(f"Invalid Git resource limit: {name}")
    if policy.get("backoff", "exponential") not in ("exponential", "fixed"):
        raise ValueError("Invalid Git retry policy")
    for key in ("cacheEnabled", "incremental", "batchEnabled", "adaptive", "resume", "archiveFallback"):
        if key in policy and type(policy[key]) is not bool:
            raise ValueError("Invalid Git policy flag")
    return order


class Git:
    """A single lease with explicit local and transport-only environments."""

    def __init__(self, task, workspace, environment, transport, lock_fd, classify):
        self.remote = task["repository"]
        self.commit = task["commitSha"]
        self.refspec = f"+{self.commit}:refs/heads/pinned/{self.commit}"
        self.workspace = workspace
        self.local = {**environment, "GIT_NO_LAZY_FETCH": "1", "GIT_NO_REPLACE_OBJECTS": "1",
                      "GIT_ALLOW_PROTOCOL": "file", "LC_ALL": "C"}
        self.transport = {**transport, "GIT_ALLOW_PROTOCOL": "https", "GIT_NO_REPLACE_OBJECTS": "1",
                          "GIT_NO_LAZY_FETCH": "1", "LC_ALL": "C"}
        self.lock_fd = lock_fd
        self.classify = classify
        self.log_path = workspace / "fetch-source.log"
        self.policy = task["gitFetchSettings"]
        self.attempts = self.policy.get("maxAttempts", SOURCE_FETCH_ATTEMPTS)
        self.deadline = time.monotonic() + self.policy.get("timeoutSeconds", GIT_FETCH_TIMEOUT)

    def remaining(self):
        require_active_attempt()
        value = self.deadline - time.monotonic()
        if value <= 0:
            raise subprocess.TimeoutExpired(["git", "fetch"], self.policy.get("timeoutSeconds", GIT_FETCH_TIMEOUT))
        return value

    def log(self, message):
        dependency_log(self.log_path, message)

    def backoff(self, attempt):
        wait_git_retry(attempt, self.policy.get("backoff", "exponential"), self.remaining)

    @staticmethod
    def _base(repo):
        return ["git", "-C", str(repo), "-c", "core.hooksPath=/dev/null", "-c", "gc.auto=0",
                "-c", "fetch.writeCommitGraph=false", "-c", "credential.helper="]

    def read(self, repo, *args):
        """Run a local-only command. Keep binary plumbing output out of the build log."""
        cmd = [*self._base(repo), *args]
        with tempfile.TemporaryFile(dir=self.workspace) as result:
            with subprocess.Popen(cmd, env=self.local, pass_fds=(self.lock_fd,), start_new_session=True,
                                  stdin=subprocess.DEVNULL, stdout=result, stderr=subprocess.DEVNULL) as child:
                try:
                    rc = wait_for_build_process(child, self.remaining())
                except BaseException:
                    stop_build_process(child)
                    raise
            if rc:
                raise subprocess.CalledProcessError(rc, cmd, output=b"fetch-source")
            if result.tell() > 64 * 1024 * 1024:
                raise ValueError("Git object inventory exceeded the Worker limit")
            result.seek(0)
            return result.read()

    def init(self, repo):
        repo.mkdir(mode=0o700, exist_ok=True)
        self.read(repo, "init", "--quiet", "--bare", "--template=")

    def remote_fetch(self, repo, arguments, *, blobs=False):
        if shutil.disk_usage(repo).free < minimum_workspace_bytes():
            raise ValueError("Insufficient space for Git objects")
        command = [
            *self._base(repo), "-c", "http.version=HTTP/1.1", "-c", "http.sslVerify=true",
            "-c", "http.followRedirects=false", "-c", "http.lowSpeedLimit=1",
            "-c", f"http.lowSpeedTime={self.policy.get('lowSpeedSeconds', GIT_LOW_SPEED_SECONDS)}",
            "-c", "fetch.unpackLimit=1", "-c", "fetch.fsckObjects=true", "fetch", "--quiet",
            "--no-tags", "--no-recurse-submodules", "--no-auto-maintenance", *arguments,
        ]

        def classify(raw):
            category = self.classify(raw)
            unsupported = (blobs and (b"not our ref" in raw or b"unadvertised object" in raw)
                           or "--filter=blob:none" in arguments and
                           (b"filtering not recognized" in raw or b"filtering is not supported" in raw))
            if category == b"fetch-source" and unsupported:
                return b"batch-unsupported"
            return category

        # Keep raw stderr out of the transcript, including in concurrent jobs.
        try:
            run_build_command(command, self.transport, self.lock_fd, self.log_path,
                              timeout=self.remaining(), classify_private=classify)
        except subprocess.CalledProcessError as error:
            if error.output == b"batch-unsupported":
                raise BatchUnsupported() from error
            raise

    def checkout(self, repo):
        """Fetch just the pin into the private workspace and verify without network or alternates."""
        self.read(self.workspace, "fetch", "--no-tags", "--depth=1", "--no-auto-maintenance",
                  "--no-recurse-submodules", repo.resolve().as_uri(), self.commit)
        self.verify_checkout()

    def verify_checkout(self):
        if self.read(self.workspace, "rev-parse", "FETCH_HEAD^{commit}").strip() != self.commit.encode():
            raise SourceIntegrityError("The Git commit does not match the pin")
        try:
            self.read(self.workspace, "fsck", "--full", "--no-reflogs", "--no-dangling", self.commit)
        except subprocess.CalledProcessError as error:
            raise SourceIntegrityError("Git object verification failed") from error

    def publish(self, cache):
        self.read(cache, "fetch", "--no-tags", "--depth=1", "--no-auto-maintenance", "--no-recurse-submodules",
                  self.workspace.resolve().as_uri(), self.refspec)

    def fetch_direct(self, cache):
        if not cache:
            self.remote_fetch(self.workspace, ["--depth=1", self.remote, self.commit])
            self.verify_checkout()
            return
        self.remote_fetch(cache, ["--depth=1", self.remote, self.refspec])
        self.checkout(cache)


def _cached(git, cache):
    ref = cache / "refs/heads/pinned" / git.commit
    if not ref.is_file():
        return False
    try:
        git.checkout(cache)
    except (subprocess.CalledProcessError, ValueError):
        git.log("Git cache verification failed. Discarding invalid repository.")
        shutil.rmtree(cache)
        git.init(cache)
        return False
    git.log(f"Git cache hit: verified pinned commit {git.commit} offline.")
    return True


def _run_strategies(git, folder, cache, order):
    failures = []
    deadline = git.deadline
    # A slow direct transfer must not consume the entire budget for recovering
    # individual batches. Prefer a prior verified partial inventory on retries.
    partial = folder / ("partial-" + git.commit + ".git")
    if "git-batch-fetch" in order and git.policy.get("resume", True) and partial.is_dir():
        order.remove("git-batch-fetch")
        order.insert(0, "git-batch-fetch")
    direct_attempts = 0
    while order:
        strategy = order.pop(0)
        direct = strategy == "git-fetch"
        git.deadline = deadline
        if order:
            git.deadline -= git.remaining() * (0.5 if direct else 0.25)
        attempts = (1 if order else git.attempts - direct_attempts) if direct else 1
        for attempt in range(1, attempts + 1):
            git.log(f"Git strategy {strategy} ({attempt}/{attempts}), {git.remaining():.1f}s available.")
            try:
                if direct:
                    direct_attempts += 1
                    git.fetch_direct(cache)
                    if partial.is_dir() and not partial.is_symlink():
                        shutil.rmtree(partial)
                else:
                    fetch_batches(git, folder, cache)
                git.log(f"Git verified pinned commit {git.commit} offline.")
                return
            except BatchUnsupported:
                git.log("Git server does not support independent blob requests.")
                # Some hosts allow a filtered tree but reject direct blob wants.
                # Recover with any unused regular fetch attempts under the same deadline.
                if not order and direct_attempts < git.attempts:
                    order.append("git-fetch")
                break
            except (subprocess.CalledProcessError, subprocess.TimeoutExpired) as error:
                if isinstance(error, subprocess.CalledProcessError):
                    if error.output != b"source-transient":
                        stage = error.output if error.output in (b"source-auth", b"source-integrity") else b"fetch-source"
                        git.log(f"Git fetch rejected: {stage.decode()}.")
                        raise
                failures.append(error)
                git.log("Git source-transient: transfer interrupted or timed out.")
                if not direct and not order and direct_attempts < git.attempts and time.monotonic() + 1 < deadline:
                    git.log("Git batch interrupted. Using remaining direct fetch attempts.")
                    order.append("git-fetch")
                if attempt == attempts or time.monotonic() + 1 >= git.deadline:
                    break
                git.backoff(attempt)
    if failures:
        raise failures[-1]
    raise ValueError("No available Git acquisition strategy")


def acquire_git(task, workspace, environment, transport, lock_fd, access, classify, order):
    policy = task["gitFetchSettings"]
    enabled = [route for route in order if route == "git-fetch"
               or route == "git-batch-fetch" and policy.get("batchEnabled", True)]
    git = Git(task, workspace, environment, transport, lock_fd, classify)
    with git_store(task, access, {**policy, "strategies": order}, workspace, git.deadline) as (folder, persistent):
        cache = folder / "verified.git" if persistent else None
        if cache is not None:
            if not (cache / "HEAD").is_file():
                git.init(cache)
            if _cached(git, cache):
                account(hits=1)
                return
            account(misses=1)
        _run_strategies(git, folder, cache, enabled)
