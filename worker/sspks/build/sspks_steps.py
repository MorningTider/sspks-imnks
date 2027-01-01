"""Template, script and isolated BuildKit step executors."""

from __future__ import annotations

import hashlib
import json
import os
import re
import shutil
import stat
import subprocess
import tarfile
import time
from contextlib import contextmanager
from contextvars import ContextVar
from dataclasses import dataclass
from pathlib import Path
from typing import BinaryIO, NamedTuple, Protocol

from sspks.sources.sspks_cache import account, byte_limit, lease, managed, prune_kind, trust_scope, ttl
from sspks.sources.sspks_resources import POLICY, SOURCE, private_directory, resource_cache_root
from sspks.runtime.sspks_core import (
    worker_target_platform,
    DependencyArchiveError,
    INSTALL_DIR,
    MAX_SCRIPT_FILE_BYTES,
    MAX_STEPS,
    NODE_SCRIPT,
    NODE_TEMPLATES,
    STEP_KEY,
    TEST_STEP_EXECUTOR,
    record_build_output,
    require_active_attempt,
    require_execution_permit,
    run_build_command,
)
from sspks.build import sspks_auto_dependencies as dependencies
from sspks.build.sspks_toolchain import prepare_inputs
from sspks.sources.sspks_downloads import stage_downloads
from sspks.sources import sspks_image_recovery as recovery
from sspks.build.sspks_dependencies import (
    dependency_log,
    stage_dependency_directory,
)
from sspks.sources.sspks_images import (
    image_reference,
    inspect_cached_image,
)


def set_build_timeout(environment, deadline):
    remaining = int(deadline - time.monotonic())
    if remaining < 1:
        raise ValueError("The pipeline exceeded its container build time budget")
    environment["SPK_WORKER_BUILD_SECONDS"] = str(remaining)


def check_pipeline_images(images, environment, workspace, log_stage, *, deadline=None):
    """Repair absent approved inputs, then verify all pins before the first step."""
    from sspks.runtime.sspks_inventory import record_image

    deadline = min(deadline or float("inf"), time.monotonic() + 240)
    preparation = workspace / "prepare-toolchain.log"

    def log(message):
        # Automatic toolchains already opened this stage. The protocol reserves check-image for failures.
        if not preparation.exists():
            log_stage("prepare-toolchain")
        dependency_log(preparation, "Environment recovery: " + message)

    for image in dict.fromkeys(images):
        require_active_attempt()
        try:
            inspected = inspect_cached_image(image, environment=environment, timeout=10)
            if not inspected and recovery.recover(image, environment, workspace, deadline, log):
                inspected = inspect_cached_image(image, environment=environment, timeout=10)
        except subprocess.TimeoutExpired:
            reason = "Docker image inspection timed out"
        else:
            if inspected and inspected[2] == worker_target_platform() and (
                    not image.startswith("sha256:") or inspected[1] == image):
                if environment.get("SPK_WORKER_TASK_ID"):
                    record_image(inspected[1], image, environment)
                    if not environment.get("SPK_WORKER_REPLAY"):
                        recovery.backup(image, environment, deadline, log)
                continue
            reason = f"the pinned {worker_target_platform()} image configuration could not be verified locally"
        log_stage("check-image")
        identity = image.rpartition("@")[-1]
        label = identity if recovery.IMAGE_ID.fullmatch(identity) else "(invalid digest)"
        dependency_log(workspace / "check-image.log", f"Environment recovery: Pinned image {label}: {reason}.")
        raise subprocess.CalledProcessError(43, ["docker", "image", "inspect", image])


class StepExecutor(Protocol):
    """Translate a step into the template and environment for its container."""

    def prepare(self, step, workspace, index):
        ...


@dataclass(frozen=True)
class TemplateStepExecutor:
    template: str

    def prepare(self, step, workspace, index):
        if self.template in NODE_TEMPLATES and (name := step.get("command")):
            if not NODE_SCRIPT.fullmatch(name):
                raise ValueError("Invalid package.json script name")
            return self.template, {"SPK_WORKER_NODE_SCRIPT": name}
        return self.template, {}


@dataclass(frozen=True)
class ScriptStepExecutor:
    interpreter: str

    def prepare(self, step, workspace, index):
        script = workspace / f"stage-{index}.script"
        script.write_text(step["command"], encoding="utf-8")
        options = {
            "SPK_WORKER_STAGE_COMMAND": str(script),
            "SPK_WORKER_STAGE_EXECUTOR": self.interpreter,
        }
        if self.interpreter == "buildkit-shell" and "_dockerfilePlan" in step:
            options.update(step["_dockerfilePlan"].stage(workspace))
        return "custom", options


STEP_EXECUTORS: dict[str, StepExecutor] = {
    "shell": ScriptStepExecutor("shell"),
    "buildkit-shell": ScriptStepExecutor("buildkit-shell"),
    TEST_STEP_EXECUTOR: ScriptStepExecutor("shell"),
    "python-script": ScriptStepExecutor("python"),
    **{template: TemplateStepExecutor(template) for template in ("maven", "npm", "pnpm", "python", "compose")},
}


def step_limits(step, environment, deadline):
    """Resolve lower per-step ceilings without granting additional host permissions."""
    limits = {
        "timeoutSeconds": (1, 3600, None),
        "cpuPercent": (10, 100, "SPK_STEP_CPU_PERCENT"),
        "memoryMiB": (64, 1024, "SPK_STEP_MEMORY_MIB"),
        "pids": (16, int(environment.get("SPK_CONTAINER_PIDS", "128")), "SPK_CONTAINER_PIDS"),
        "tmpMiB": (8, 256, "SPK_STEP_TMP_MIB"),
        "fileMiB": (1, 512, "SPK_STEP_FILE_MIB"),
    }
    for name, (minimum, maximum, key) in limits.items():
        value = step.get(name)
        if value is None:
            continue
        if type(value) is not int or not minimum <= value <= maximum:
            raise ValueError(f"Invalid step budget: {name}")
        if key is None:
            deadline = min(deadline, time.monotonic() + value)
        else:
            environment[key] = str(value)
    return deadline


def cache_size(directory):
    """Count regular files only, never follow a build-controlled link."""
    size = 0
    for entry in directory.rglob("*"):
        metadata = entry.lstat()
        if stat.S_ISREG(metadata.st_mode) and metadata.st_nlink == 1:
            size += metadata.st_size
        elif not stat.S_ISDIR(metadata.st_mode):
            raise ValueError("Nonregular cache entry")
    return size


class LayerSlot(NamedTuple):
    staged: Path
    current: Path
    limit: int
    handle: BinaryIO | None


class TrialLayers(NamedTuple):
    scope: str
    pending: list[LayerSlot]


_TRIAL_LAYERS = ContextVar("trial_layers", default=None)


@contextmanager
def trial_layers(scope):
    """Delay publication until every stage, its image evidence and the trial payload pass."""
    batch = TrialLayers(scope, []) if scope else None
    token = _TRIAL_LAYERS.set(batch)
    try:
        yield
        if batch and batch.pending:
            require_active_attempt()
            for cache in batch.pending:
                promote_layer_cache(cache)
    finally:
        _TRIAL_LAYERS.reset(token)
        if batch:
            for cache in batch.pending:
                if cache.handle:
                    cache.handle.close()


def project_cache_enabled(step, environment):
    """Never share layers with a replay or an unproven environment."""
    if (step.get("executor") != "buildkit-shell" or not environment.get("SPK_WORKER_CACHE_SCOPE")
            or (environment.get("SPK_WORKER_PROJECT_TRIAL") and _TRIAL_LAYERS.get() is None)
            or environment.get("SPK_WORKER_REPLAY")
            or not POLICY.get().get("cacheEnabled", True)):
        return False
    if (step.get("command") or "").startswith("# sspks-cache=project\n"):
        return True
    return (os.getenv("SPK_BUILDKIT_PROJECT_CACHE") == "true"
            and step.get("autoToolchain") == "buildkit" and bool(step.get("toolchainLock")))


def validated_layer_size(directory, limit):
    """Recheck the same cache layout at publication and on later read-only mounts."""
    try:
        size = cache_size(directory)
        if size > limit or not size:
            return 0
        for build in directory.iterdir():
            index = build / "index.json"
            if (not build.name.isdecimal() or not 1 <= int(build.name) <= 64
                    or not index.is_file() or index.stat().st_size > 1048576):
                return 0
            document = json.loads(index.read_bytes())
            if not isinstance(document, dict) or document.get("schemaVersion") != 2:
                return 0
            manifests = document.get("manifests")
            if not isinstance(manifests, list) or not manifests or not all(isinstance(m, dict) for m in manifests):
                return 0
        return size
    except (OSError, ValueError, RecursionError):
        return 0


def prepare_layer_cache(step, workspace, environment, index):
    """Never share a writable mount. A contending build can run without caching."""
    if not project_cache_enabled(step, environment):
        return None
    if overlay := step.get("_dockerfilePlan"):
        step = dict(step, _dockerfilePlan=overlay.fingerprint)
    identity = [trust_scope(environment), step]
    if batch := _TRIAL_LAYERS.get():
        identity.append(batch.scope)
    key = hashlib.sha256(json.dumps(identity, sort_keys=True).encode()).hexdigest()
    handle = None
    try:
        limit = byte_limit(int(os.environ.get("SPK_WORKER_LAYER_CACHE_MIB", "4096")) * 1024**2)
        if limit <= 0:
            return None
        root = private_directory((resource_cache_root() if managed() else workspace.parent) / "layers")
        current = root / key
        staged = workspace / f"cache-export-{index}"
        if current.is_symlink() or "," in str(workspace) or "," in str(root):
            raise ValueError("Invalid cache mount")
        if managed():
            handle = lease(current)
            if handle is None:
                record_build_output(b"Project layer cache busy. Building independently.\n")
                return None
            prior = current.with_suffix(".old")
            if not current.exists() and prior.is_dir() and not prior.is_symlink():
                prior.rename(current)
        staged.mkdir()
        hit = current.is_dir() and time.time() - current.stat().st_mtime <= ttl()
        if hit and not validated_layer_size(current, limit):
            record_build_output(b"Project layer cache invalid or over budget. Rebuilding without import.\n")
            hit = False
        if hit:
            os.utime(current)
            environment["SPK_LAYER_IMPORT"] = str(current)
        environment["SPK_LAYER_EXPORT"] = str(staged)
        account(hits=int(hit), misses=int(not hit))
        return LayerSlot(staged, current, limit, handle)
    except (OSError, ValueError):
        if handle:
            handle.close()
        record_build_output(b"Layer cache unavailable. Building without cache.\n")
        return None


def promote_layer_cache(cache):
    """Publish only validated exports on the cache volume, preserving the last complete entry."""
    if not cache:
        return
    staged, current, limit, handle = cache
    try:
        size = validated_layer_size(staged, limit)
        if not size:
            record_build_output(b"Layer cache skipped (empty, invalid or over budget).\n")
            return
        prior = current.with_suffix(".old")
        if prior.is_dir():
            shutil.rmtree(prior)
        if staged.stat().st_dev != current.parent.stat().st_dev:
            # The Worker temporary volume may be different from the persistent cache.
            pending = current.with_suffix(".stage")
            if pending.is_dir():
                shutil.rmtree(pending)
            shutil.copytree(staged, pending, symlinks=True)
            staged = pending
        if current.exists():
            current.rename(prior)
        try:
            staged.rename(current)
        except OSError:
            if prior.exists():
                prior.rename(current)
            raise
        if prior.exists():
            shutil.rmtree(prior)
        os.utime(current)
        record_build_output(f"Saved project layer cache ({size} bytes).\n".encode())
        if handle:
            handle.close()
            prune_kind(current.parent, limit)
        else:
            prune_layer_cache(current.parent, limit)
    except (OSError, ValueError, RecursionError):
        record_build_output(b"Layer cache export skipped.\n")
    finally:
        if handle:
            handle.close()


def prune_layer_cache(root, limit):
    if not root.is_dir() or root.is_symlink():
        return
    total = 0
    entries = [path for path in root.iterdir() if len(path.name) == 64
               and all(c in "0123456789abcdef" for c in path.name) and not path.is_symlink() and path.is_dir()]
    for path in sorted(entries, key=lambda folder: folder.stat().st_mtime, reverse=True):
        size = cache_size(path)
        if total + size > limit or time.time() - path.stat().st_mtime > 7 * 86400:
            shutil.rmtree(path)
        else:
            total += size


def buildkit_pnpm_revisions():
    """Advertise an exact, bounded opt-in list. Invalid settings never authorize a subset."""
    ids = {item.strip() for item in os.getenv("SPK_BUILDKIT_PNPM_REVISIONS", "").split(",") if item.strip()}
    if len(ids) > 32 or any(not re.fullmatch(r"[A-Za-z0-9_-]{1,64}", item) for item in ids):
        return ""
    return ",".join(sorted(ids))


def prepare_buildkit_pnpm(step, workspace, index, commit, environment, deadline, log_path, *, verified_archive=None):
    """An operator authorizes specific reviewed revisions, never arbitrary repositories."""
    task = SOURCE.get() or {}
    plan = task.get("environmentPlan") or {}
    revisions = buildkit_pnpm_revisions()
    if (not revisions or task.get("pipelineRevisionId") not in revisions.split(",") or task.get("replay")
            or not environment.get("SPK_WORKER_CACHE_SCOPE") or not environment.get("SPK_PROJECT_SCOPE")
            or plan.get("enabled") is not True
            or plan.get("baseImage") != step.get("_preflightBaseImage", step.get("image"))
            or step.get("executor") != "buildkit-shell" or step.get("autoToolchain") != "buildkit"
            or not step.get("toolchainLock") or step.get("dependencyInput")
            or step.get("dependencyArchiveSha256") != verified_archive
            or environment.get("SPK_WORKER_EMPTY_SOURCE") == "1"):
        return
    if not dependencies.routes.destinations(dependencies.NPM):
        dependency_log(log_path, "No explicit npm route in the lease. Keeping the approved BuildKit command.")
        return

    def read(name):
        return dependencies.read_lock(workspace, environment.get("SPK_WORKER_VERIFIED_TREE") or commit,
                                      step["workDirectory"], name, environment, deadline)

    body = read("pnpm-lock.yaml")
    if not body:
        return
    # Never submit private registry package names to public mirrors.
    for file in (".npmrc", "pnpm-workspace.yaml"):
        config = (read(file) or "").lower()
        if any(marker in config for marker in ("registry", "_auth", "_password", "token")):
            dependency_log(log_path, "Project-specific npm source detected. Keeping the approved BuildKit command.")
            return
    # Only the lock and toolchain describe the pnpm input. Never replace /dependency-cache.
    request = dict(executor="pnpm", autoToolchain="pnpm", workDirectory=step["workDirectory"],
                   toolchainLock=step["toolchainLock"])
    directory = dependencies.stage_auto_dependencies(
        workspace, MAX_STEPS + index, request, commit, environment, deadline, log_path)
    if directory is None:
        return
    (directory / "lock.sha256").write_text(hashlib.sha256(body.encode()).hexdigest(), encoding="ascii")
    shutil.copyfile(Path(__file__).with_name("pnpm_registry.cjs"), directory / "runner.cjs")
    environment["SPK_WORKER_PNPM_INPUT"] = str(directory)


def prepare_wheels(step, workspace, index, commit, environment, deadline, log_path):
    """Only a header in the approved BuildKit command can request this input."""
    if step.get("executor") != "buildkit-shell":
        return
    header = "# spk:python-wheels"
    lines = step["command"].removeprefix("# sspks-cache=project\n").splitlines()
    if not lines or not lines[0].startswith(header):
        return
    fields = lines[0].split()
    if (fields[:2] != ["#", "spk:python-wheels"] or not 4 <= len(fields) <= 35
            or any(line.startswith(header) for line in lines[1:])):
        raise DependencyArchiveError("Use one Python wheel declaration with a Python 3.x target and 1-32 exact versions.")
    if not environment.get("SPK_WORKER_CACHE_SCOPE") or "SPK_WORKER_STAGE_DEPENDENCIES" in environment:
        raise DependencyArchiveError("Python wheel preparation needs a non-replay project revision without a dependency archive.")
    directory = dependencies.stage_python_wheels(
        workspace, index, step, commit, environment, deadline, log_path,
        requirements=fields[3:], python_version=fields[2],
    )
    environment["SPK_WORKER_STAGE_DEPENDENCIES"] = str(directory)


def execute_step(executor, step, workspace, commit, metadata, environment,
                 lock_fd, log_stage, deadline, index, inputs):
    log_stage(f"custom-stage-{index}")
    log_path = workspace / f"custom-stage-{index}.log"
    template, options = executor.prepare(step, workspace, index)
    stage_environment = {**environment, **options}
    deadline = step_limits(step, stage_environment, deadline)
    try:
        stage_downloads(step, workspace, index, stage_environment, deadline, log_path)
    except DependencyArchiveError as error:
        dependency_log(log_path, str(error))
        raise
    if dependency := step.get("dependencyArchiveSha256"):
        try:
            directory = stage_dependency_directory(workspace, index, dependency, environment, deadline)
        except DependencyArchiveError as error:
            dependency_log(log_path, str(error))
            raise
        stage_environment["SPK_WORKER_STAGE_DEPENDENCIES"] = str(directory)
        dependency_log(log_path, f"Verified dependency archive SHA-256 {dependency}.")
    if step.get("autoToolchain"):
        prepare_inputs(workspace, index, step, commit, stage_environment, deadline, log_path)
    try:
        prepare_wheels(step, workspace, index, commit, stage_environment, deadline, log_path)
        prepare_buildkit_pnpm(step, workspace, index, commit, stage_environment, deadline, log_path,
                              verified_archive=dependency)
    except DependencyArchiveError as error:
        dependency_log(log_path, str(error))
        raise
    test_only = step.get("executor") == TEST_STEP_EXECUTOR
    stage_environment["SPK_WORKER_PAYLOAD_ONLY"] = "1"
    if test_only:
        stage_environment["SPK_WORKER_TEST_ONLY"] = "1"
    stage_environment["SPK_WORKER_IMAGE_EVIDENCE"] = str(workspace / f"stage-{index}-image-evidence")
    if len(inputs) == 1:
        stage_environment["SPK_WORKER_STAGE_INPUT"] = str(next(iter(inputs.values())))
    archive_path = workspace / f"stage-{index}.tar"
    mounts = [argument for key, path in inputs.items() for argument in (key, str(path))]
    require_execution_permit()
    cache = prepare_layer_cache(step, workspace, stage_environment, index)
    try:
        if step.get("executor") == "buildkit-shell":
            from sspks.runtime.sspks_inventory import record_builder_use
            record_builder_use(stage_environment)
        set_build_timeout(stage_environment, deadline)
        run_build_command(
            [str(INSTALL_DIR / "build-spk.sh"), str(workspace), commit, image_reference(step["image"], stage_environment), str(archive_path),
             "", template, step["workDirectory"], step["artifactPath"], str(metadata), *mounts],
            stage_environment, lock_fd, log_path,
        )
        if test_only:
            return None
        output = workspace / f"stage-{index}-output"
        output.mkdir()
        with tarfile.open(archive_path, "r:") as archive:
            archive.extractall(output, filter="data")
        archive_path.unlink()
        require_active_attempt()
        if cache and (batch := _TRIAL_LAYERS.get()):
            batch.pending.append(cache)
            cache = None  # The trial owns the lease through postflight.
        else:
            promote_layer_cache(cache)
        return output
    finally:
        if cache and cache.handle:
            cache.handle.close()


def run_pipeline_steps(stages, package_step, workspace, commit, metadata, environment,
                       lock_fd, log_stage, deadline):
    if not 1 <= len(stages) <= MAX_STEPS:
        raise ValueError("Invalid pipeline step count")
    exports = {}
    positions = {}
    for index, stage in enumerate(stages, start=1):
        key = stage["stepKey"]
        if not STEP_KEY.fullmatch(key) or key in positions:
            raise ValueError("Invalid or duplicate pipeline step key")
        positions[key] = index
        input_keys = stage["inputSteps"]
        if len(set(input_keys)) != len(input_keys) or not exports.keys() >= set(input_keys):
            raise ValueError("Pipeline step references an unavailable input")
        inputs = {source: exports[source] for source in input_keys}
        executor = STEP_EXECUTORS.get(stage["executor"])
        if executor is None:
            raise ValueError("Unsupported pipeline step executor")
        output = execute_step(
            executor, stage, workspace, commit, metadata, environment, lock_fd, log_stage, deadline, index, inputs,
        )
        if output is not None:
            exports[key] = output
    return exports[package_step], workspace / f"stage-{positions[package_step]}-image-evidence"


def run_custom_stages(stages, workspace, commit, metadata, environment, lock_fd, log_stage, deadline):
    for index, stage in enumerate(stages, start=1):
        script_type = "python-script" if stage.get("executor") == "python" else "shell"
        output = execute_step(
            STEP_EXECUTORS[script_type], stage, workspace, commit, metadata, environment, lock_fd, log_stage, deadline, index, {},
        )
        environment["SPK_WORKER_STAGE_INPUT"] = str(output)


def stage_script_inputs(workspace, names, read_input):
    inputs = {}
    if len(names) > 4:
        raise ValueError("Too many script inputs")
    for name in names:
        if not STEP_KEY.fullmatch(name) or name in inputs:
            raise ValueError("Invalid or duplicate script input name")
        require_active_attempt()
        payload = read_input(name)
        if len(payload) > MAX_SCRIPT_FILE_BYTES:
            raise ValueError("Script input exceeds 8 MiB")
        directory = workspace / "script-inputs" / name
        directory.mkdir(parents=True)
        (directory / "file").write_bytes(payload)
        inputs[name] = directory
    return inputs


def copy_script_output(source, destination, limit=MAX_SCRIPT_FILE_BYTES):
    descriptor = os.open(source, os.O_RDONLY | os.O_NOFOLLOW | os.O_NONBLOCK)
    with os.fdopen(descriptor, "rb") as output:
        info = os.fstat(output.fileno())
        if not stat.S_ISREG(info.st_mode) or info.st_nlink != 1 or info.st_size > limit:
            raise ValueError("Script output must be a regular file within the size limit")
        payload = output.read(limit + 1)
        if len(payload) > limit:
            raise ValueError("Script output exceeds its size limit")
    require_active_attempt()
    destination.write_bytes(payload)
    return destination
