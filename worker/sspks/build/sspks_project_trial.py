"""Validate a changed environment using the approved application DAG in an isolated workspace."""
from __future__ import annotations

import hashlib
import json
import os
from pathlib import Path
import shutil
import stat
import subprocess
import tempfile
import time

from sspks.build.sspks_auto_dependencies import check, remaining
from sspks.build.sspks_dependencies import dependency_log
from sspks.build.sspks_environment import preflight
from sspks.build.sspks_script_tools import IMAGE_ID
from sspks.build.sspks_steps import trial_layers
from sspks.runtime.sspks_core import (
    DependencyArchiveError, MAX_STEPS, read_image_evidence, require_active_attempt, worker_target_platform,
)
from sspks.sources.sspks_cache import lease, managed, trust_scope, ttl
from sspks.sources.sspks_resources import POLICY, private_directory, resource_cache_root


def enabled(task, stages):
    policy = task.get("environmentPlan") or {}
    catalog = policy.get("catalog") or {}
    return (not task.get("replay") and policy.get("enabled") is True
            and (catalog.get("trialBuild") is True or any("_dockerfilePlan" in step for step in stages))
            and any(step.get("autoToolchain") in ("script", "buildkit")
                    and step["image"] == policy.get("baseImage") for step in stages))


def _identity(task, steps, environment):
    # The source revision may change. All approved steps and transport boundaries must agree.
    fingerprint = [{**step, "_dockerfilePlan": step["_dockerfilePlan"].fingerprint}
                   if "_dockerfilePlan" in step else step for step in steps]
    data = [1, task["projectId"], task["pipelineRevisionId"], trust_scope(environment), worker_target_platform(),
            fingerprint]
    return hashlib.sha256(json.dumps(data, sort_keys=True, separators=(",", ":")).encode()).hexdigest()


def _read(path):
    try:
        stream = os.fdopen(os.open(path, os.O_RDONLY | os.O_NOFOLLOW | os.O_NONBLOCK), "rb")
    except FileNotFoundError:
        return {}
    with stream:
        meta = os.fstat(stream.fileno())
        if (not stat.S_ISREG(meta.st_mode) or meta.st_uid != os.getuid() or meta.st_nlink != 1
                or meta.st_mode & 0o077 or meta.st_size > 65536):
            raise ValueError("Invalid environment receipt")
        if not 0 <= time.time() - meta.st_mtime <= ttl():
            return {}
        entries = json.load(stream)
    if not isinstance(entries, dict) or len(entries) > MAX_STEPS:
        raise ValueError("Invalid environment receipt")
    for index, value in entries.items():
        if (not index.isdecimal() or not 1 <= int(index) <= MAX_STEPS or not isinstance(value, list)
                or len(value) != 2 or not isinstance(value[1], dict) or len(value[1]) > 32
                or not all(isinstance(image, str) and IMAGE_ID.fullmatch(image)
                           for image in (value[0], *value[1].values()))):
            raise ValueError("Invalid previous selection")
    return entries


class _Session:
    """A successful receipt is a hint, never a grant. All old sources pass the current plan again."""
    def __init__(self, task, stages, environment, log):
        self.current = {}
        self.evidence = []
        self.previous = {}
        self.rollback = False
        self.log = log
        self.path = None
        if (not environment.get("SPK_WORKER_CACHE_SCOPE") or not task.get("projectId")
                or not task.get("pipelineRevisionId") or not POLICY.get().get("cacheEnabled", True)):
            return
        try:
            root = private_directory(resource_cache_root() / "environment-trials")
            self.path = root / _identity(task, stages, environment)
            self.previous = _read(self.path)
        except (OSError, ValueError, RecursionError):
            self.path = None
            log("Environment trial: CACHE_UNAVAILABLE")

    def composed(self, index, donors):
        old = self.previous.get(str(index))
        if old and list(old[1].items()) == list(donors.items()):
            return old[0]

    def was_source(self, index, image):
        old = self.previous.get(str(index))
        return old and (image in old[1].values() if old[1] else image == old[0])

    def selected(self, index, image, donors, log):
        entry = [image, donors]
        self.current[str(index)] = entry
        if self.previous.get(str(index)) == entry:
            log(f"Environment reuse: {index} {image}")

    def layer_scope(self):
        """Use only a currently permitted selection matching the entire live success receipt."""
        if (self.rollback or not managed() or not self.path or not self.current
                or self.current != self.previous):
            return None
        try:
            if _read(self.path) != self.current:
                return None
        except (OSError, ValueError, RecursionError):
            return None
        return hashlib.sha256(json.dumps([self.path.name, self.current], sort_keys=True).encode()).hexdigest()

    def can_retry(self, stages, failed):
        """A failure in an unrelated branch cannot be repaired by changing another branch's runner."""
        if not failed or self.previous.keys() != self.current.keys():
            return False
        affected = set()
        for index, stage in enumerate(stages[:failed], 1):
            if (self.current.get(str(index)) != self.previous.get(str(index))
                    or not affected.isdisjoint(stage["inputSteps"])):
                affected.add(stage["stepKey"])
        return stages[failed - 1]["stepKey"] in affected

    def save(self):
        if not self.path or not self.current:
            return
        try:
            handle = lease(self.path)
            if not handle:
                return
            with handle, tempfile.TemporaryDirectory(dir=self.path.parent) as tmp:
                if _read(self.path) != self.previous:
                    return  # A newer successful concurrent attempt got here first.
                pending = Path(tmp) / "receipt"
                pending.write_text(json.dumps(self.current, separators=(",", ":")))
                pending.chmod(0o600)
                pending.replace(self.path)
        except (OSError, ValueError, RecursionError):
            self.log("Environment trial: CACHE_UNAVAILABLE")


def _isolated(execute, stages, key, workspace, commit, metadata, environment, lock_fd, log_stage, deadline, scope):
    """Rebuild from immutable Git objects with fresh input and output directories on every pass."""
    with tempfile.TemporaryDirectory(dir=workspace, prefix="project-trial-") as tmp, trial_layers(scope):
        root = Path(tmp)
        # BSD tar on macOS otherwise adds host-specific AppleDouble files to the application.
        trial_env = dict(environment, TMPDIR=tmp, COPYFILE_DISABLE="1", SPK_WORKER_PROJECT_TRIAL="1",
                         SPK_WORKER_IMAGE_EVIDENCE=str(root / "image-evidence"))
        if environment.get("SPK_WORKER_EMPTY_SOURCE") != "1":
            git = workspace / ".git"
            check(git.is_dir() and not git.is_symlink(), "Missing verified source for trial.")
            (root / ".git").write_text("gitdir: ../.git\n")
        if environment.get("SPK_WORKER_RELEASE_ASSETS"):
            manifest = root / "sspks-release-assets.json"
            shutil.copy(workspace / manifest.name, manifest)
            trial_env["SPK_WORKER_RELEASE_ASSETS"] = str(manifest)
        try:
            payload, evidence = execute(stages, key, root, commit, metadata, trial_env, lock_fd, log_stage, deadline)
            require_active_attempt()
            remaining(deadline)
            for i, stage in enumerate(stages, 1):
                observed = read_image_evidence(root / f"stage-{i}-image-evidence")
                check(observed.get("actualImagePlatform") == worker_target_platform()
                      and (not IMAGE_ID.fullmatch(stage["image"]) or observed["actualImageId"] == stage["image"]),
                      "Project trial produced inconsistent image evidence.")
            check(payload.is_dir() and not payload.is_symlink() and payload.parent == root and any(payload.iterdir()),
                  "Project trial did not produce an application payload.")
            target = workspace / "trial-application"
            payload.rename(target)
            return target, workspace / evidence.name
        finally:
            # Only host-authored evidence and bounded phase logs survive a failed pass.
            for index in range(1, len(stages) + 1):
                for name in (f"custom-stage-{index}.log", f"stage-{index}-image-evidence",
                             f"stage-{index}-image-evidence.preflight", f"stage-{index}-image-evidence.termination"):
                    file = root / name
                    if file.is_file() and not file.is_symlink():
                        file.replace(workspace / name)


def run(task, stages, key, workspace, commit, metadata, environment, lock_fd, log_stage, deadline, execute):
    """Promote the actual successful trial payload exactly once. Retry at most one former selection."""
    def log(line):
        dependency_log(workspace / "prepare-toolchain.log", line)

    session = _Session(task, stages, environment, log)
    selected = preflight(task, stages, workspace, commit, environment, deadline, session)
    if not session.current and not any("_dockerfilePlan" in step for step in stages):
        result = execute(selected, key, workspace, commit, metadata, environment, lock_fd, log_stage, deadline)
        log("Environment trial: CHECKED")
        return result

    phases = []
    def report(phase):
        require_active_attempt()
        if phase not in phases:
            log_stage(phase)
            phases.append(phase)

    def attempt():
        require_active_attempt()
        remaining(deadline)
        return _isolated(execute, selected, key, workspace, commit, metadata, environment,
                         lock_fd, report, deadline, session.layer_scope())

    log("Environment trial: STARTED")
    try:
        try:
            result = attempt()
        except subprocess.CalledProcessError as failure:
            # Never retry tool preparation, a cancellation, integrity checks or an unchanged environment.
            observed = read_image_evidence(workspace / f"stage-{len(phases)}-image-evidence")
            if ((workspace / f"stage-{len(phases)}-image-evidence.termination").exists()
                    or not 0 < failure.returncode < 125 or not session.can_retry(stages, len(phases))
                    or observed.get("actualImagePlatform") != worker_target_platform()
                    or observed.get("actualImageId") != selected[len(phases) - 1]["image"]):
                raise
            require_active_attempt()
            remaining(deadline)
            session.rollback = True
            first_selection = session.current
            session.current = {}
            first_evidence = session.evidence
            try:
                selected = preflight(task, stages, workspace, commit, environment, deadline, session)
                check(session.current == session.previous, "Previous environment no longer permitted.")
            except DependencyArchiveError:
                session.current = first_selection
                session.evidence = first_evidence
                raise failure from None
            log("Environment trial: ROLLBACK")
            result = attempt()
        log("Environment trial: RECOVERED" if session.rollback else "Environment trial: PASSED")
        session.save()
    except Exception:
        log("Environment trial: FAILED")
        raise
    finally:
        # Preserve only selected sources. Extra trial probes must not inflate the receipt or imply approval.
        used = {image for image, origin in session.current.values() if not origin}
        used.update(image for _, origin in session.current.values() for image in origin.values())
        for event in dict.fromkeys(session.evidence):
            if not event.startswith("Environment catalog: ") or event.rpartition(" ")[2] in used:
                log(event)
    log("Environment trial: CHECKED")
    return result
