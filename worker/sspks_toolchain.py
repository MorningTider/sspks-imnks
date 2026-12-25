"""Validate immutable tool pins and hydrate only the trusted inputs of a schema 17 build."""
from __future__ import annotations

import os
from pathlib import Path
import re
import tempfile
import time

from sspks_auto_dependencies import Blob, DependencyFetchUnavailable, NPM, Stage, check, stage_auto_dependencies
from sspks_core import DependencyArchiveError, require_active_attempt, worker_target_platform
from sspks_dependencies import dependency_log
from sspks_images import prepare_image


# Repository, required tools, optional tools. Never accept a download location from a project.
CATALOG = {
    "npm": ("node", {"node"}, {"npm"}),
    "pnpm": ("node", {"node", "pnpm"}, set()),
    "yarn": ("node", {"node", "yarn"}, set()),
    "python": ("python", {"python"}, set()),
    "pip": ("python", {"python"}, set()),
    "maven": ("maven", {"maven", "jdk"}, set()),
    "gradle": ("gradle", {"gradle", "jdk"}, set()),
    "go": ("golang", {"go"}, set()),
    "cargo": ("rust", {"cargo", "rust"}, set()),
}
VERSION = re.compile(r"[0-9]{1,8}(?:\.[0-9]{1,8}){0,3}")


def validate_pin(step):
    template = step.get("autoToolchain")
    check(template in CATALOG, "Unsupported automatic toolchain.")
    repo, required, optional = CATALOG[template]
    executor = template if template in ("npm", "pnpm", "python", "maven") else "shell"
    check(step.get("executor") == executor and not step.get("dependencyArchiveSha256")
          and not step.get("dependencyInput"), "Automatic tools cannot override an executor or a fixed archive.")
    image = step.get("image") or ""
    check(re.fullmatch(r"docker\.io/library/" + repo + r"@sha256:[0-9a-f]{64}", image),
          "An automatic image must be pinned to its official repository.")
    lock = step.get("toolchainLock") or ""
    check(len(lock) <= 480, "Invalid tool lock.")
    platform, *fields = lock.split(";")
    check(platform == worker_target_platform(), "The toolchain is locked to another architecture.")
    versions = {}
    for field in fields:
        name, _, value = field.partition("=")
        valid = re.fullmatch("[0-9a-f]{128}", value) if name in ("sha512", "native512") else VERSION.fullmatch(value)
        check(valid and name not in versions, "Duplicate tool or invalid version lock.")
        versions[name] = value
    if "native512" in versions:
        check(template == "pnpm" and "sha512" not in versions, "Invalid native package manager lock.")
    checksum = versions.pop("sha512", None) or versions.pop("native512", None)
    check(required <= versions.keys() <= (required | optional), "Incomplete or unexpected tool lock.")
    check(bool(checksum) == (repo == "node" and template in versions), "Node package manager digest mismatch.")
    return versions, checksum


def retry(action, deadline, log):
    for attempt in range(3):
        require_active_attempt()
        check(time.monotonic() < deadline, "Automatic preparation exceeded the build deadline.")
        try:
            return action()
        except DependencyFetchUnavailable as error:
            delay = 2 ** attempt
            if attempt == 2 or time.monotonic() + delay >= deadline:
                raise
            log(f"{error} Retrying download {attempt + 1}/2 in {delay}s.")
            time.sleep(delay)


def prepare_tools(stages, workspace, log_stage, deadline, *, replay=False):
    log_stage("prepare-toolchain")

    def log(message):
        dependency_log(workspace / "prepare-toolchain.log", message)

    def hydrate():
        outcome = prepare_image(image, workspace, timeout=min(240, max(1, int(deadline - time.monotonic()))))
        failure = outcome.get("failure")
        if failure in ("PULL_TIMEOUT", "REGISTRY_UNAVAILABLE"):
            raise DependencyFetchUnavailable(f"Image download failed ({failure}).")
        check(outcome.get("actualImageId"), f"Unable to prepare the locked build image ({failure}).")
        log(f"Verified {image} as {outcome['actualImageId']}.")

    try:
        check(not replay, "Replay cannot download automatic tools or project dependencies.")
        allowed = {x.strip() for x in os.getenv("SPK_BUILD_IMAGE_REGISTRIES", "").split(",") if x.strip()}
        check(os.getenv("SPK_TOOLCHAIN_PUBLIC_ENABLED", "true").lower() == "true"
              and (not allowed or "docker.io" in allowed), "Public toolchain discovery is disabled on this Worker.")
        images = {}
        for step in stages:
            if step.get("autoToolchain") or step.get("toolchainLock"):
                validate_pin(step)
                log("Toolchain " + step["toolchainLock"].split(";sha512=")[0].split(";native512=")[0])
                images[step["image"]] = None
        for image in images:
            retry(hydrate, deadline, log)
    except DependencyArchiveError as error:
        log(str(error))
        raise


def prepare_inputs(workspace, index, step, commit, environment, deadline, log_path):
    def log(message):
        dependency_log(log_path, message)

    def prepare_manager():
        tool = step["autoToolchain"]
        package = tool
        if ";native512=" in step["toolchainLock"]:
            arch = "arm64" if worker_target_platform() == "linux/arm64" else "x64"
            package = "@pnpm/exe.linux-" + arch
        filename = f"{package.split('/')[-1]}-{versions[tool]}.tgz"
        with tempfile.TemporaryDirectory(dir=workspace) as tmp:
            scope = environment.get("SPK_PROJECT_SCOPE") or commit
            stage = Stage(Path(tmp), workspace.parent / "auto-dependencies", deadline,
                          f"{scope}:{worker_target_platform()}:manager:{tool}")
            stage.materialize(Blob(filename, NPM, f"/{package}/-/{filename}", checksum, "sha512"))
            target = workspace / f"stage-{index}-manager.tgz"
            (stage.directory / filename).replace(target)
            environment["SPK_WORKER_MANAGER"] = str(target)
            if package != tool:
                environment["SPK_WORKER_MANAGER_NATIVE"] = "1"
            log(f"Verified {filename} SHA-512 ({'cache' if stage.hits else 'registry'}).")

    try:
        versions, checksum = validate_pin(step)
        environment["SPK_WORKER_TOOLCHAIN"] = step["toolchainLock"].split(";sha512=")[0].split(";native512=")[0]
        environment.pop("SPK_WORKER_DEPENDENCY_ROOT", None)
        if checksum:
            retry(prepare_manager, deadline, log)
        directory = retry(lambda: stage_auto_dependencies(workspace, index, step, commit, environment,
                                                           deadline, log_path), deadline, log)
        if directory is not None:
            environment["SPK_WORKER_STAGE_DEPENDENCIES"] = str(directory)
    except DependencyArchiveError as error:
        log(str(error))
        raise
