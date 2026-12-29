"""Validate immutable tool pins and keep client scripts separate from public tool downloads."""
from __future__ import annotations

import json
import os
from pathlib import Path
import re
import tempfile
import time

from sspks.build.sspks_auto_dependencies import Blob, DependencyFetchUnavailable, NPM, Stage, check, stage_auto_dependencies
from sspks.runtime.sspks_core import DependencyArchiveError, require_active_attempt, worker_target_platform
from sspks.build.sspks_dependencies import dependency_log
from sspks.sources.sspks_images import prepare_image
from sspks.sources.sspks_resources import retry_transient
from sspks.build.sspks_script_tools import IMAGE_ID, MODES, PROBES, VERSION, inspect_source, required_tools


# Repository, required tools, optional tools. Never accept a download location from a project.
DEFINITIONS = json.loads((Path(__file__).resolve().parents[1] / "config" / "toolchains.json").read_text())
CATALOG = {key: (row["repository"], set(row["required"]), set(row["optional"]))
           for key, row in DEFINITIONS.items()}
MANAGED = re.compile(r"preset:custom:([a-z][a-z0-9_-]{0,24}):(long|short|version)")


def parse_lock(step):
    lock = step.get("toolchainLock") or ""
    check(len(lock) <= 480, "Invalid tool lock.")
    platform, *fields = lock.split(";")
    check(platform == worker_target_platform(), "The toolchain is locked to another architecture.")
    versions = {}
    for field in fields:
        name, _, value = field.partition("=")
        if name == "sha256":
            valid = re.fullmatch("[0-9a-f]{64}", value)
        elif name in ("sha512", "native512"):
            valid = re.fullmatch("[0-9a-f]{128}", value)
        else:
            valid = VERSION.fullmatch(value)
        check(valid and name not in versions, "Duplicate tool or invalid version lock.")
        versions[name] = value
    return versions


def validate_script_pin(step):
    mode = step.get("autoToolchain")
    check(mode and mode == MODES.get(step.get("executor"))
          and (step.get("command") or "").strip(), "Expected a locked custom script with the matching executor.")
    check(IMAGE_ID.fullmatch(step.get("image") or ""),
          "A script toolchain requires a pinned local client image ID.")
    check(not step.get("dependencyInput") or step.get("dependencyArchiveSha256"),
          "The script dependency input must be bound to a verified archive.")
    versions = parse_lock(step)
    check(required_tools(step) <= versions.keys() <= PROBES.keys(), "Incomplete or unexpected client tool lock.")


def prepare_script_tools(pipeline, workspace, commit, environment, deadline, log_stage):
    """Verify client pins and inspect the pinned source without hydrating a registry image."""
    log_stage("prepare-toolchain")

    def log(message):
        dependency_log(workspace / "prepare-toolchain.log", message)

    try:
        for step in pipeline["stages"]:
            if step.get("autoToolchain") or step.get("toolchainLock"):
                validate_script_pin(step)
                log("Client toolchain " + step["toolchainLock"])
        inspect_source(pipeline, workspace, commit, environment, deadline, log)
    except DependencyArchiveError as error:
        log(str(error))
        raise


def managed_probe(step):
    match = MANAGED.fullmatch(step.get("autoToolchain") or "")
    if not match:
        return None
    tool, action = match.groups()
    check(tool not in ("sha256", "sha512", "native512") and step.get("executor") == "shell"
          and not step.get("dependencyInput") and not step.get("dependencyArchiveSha256")
          and re.fullmatch(r"(?:[a-z0-9][a-z0-9./:_-]{0,240}@)?sha256:[0-9a-f]{64}", step.get("image") or ""),
          "Managed compiler requires an immutable, independent shell image.")
    check(set(parse_lock(step)) == {tool}, "Managed tool mismatch.")
    return action


def validate_pin(step):
    template = step.get("autoToolchain")
    check(template in CATALOG, "Unsupported automatic toolchain.")
    tool_image, required, optional = CATALOG[template]
    executor = DEFINITIONS[template]["executor"]
    check(step.get("executor") == executor and not step.get("dependencyArchiveSha256")
          and not step.get("dependencyInput"), "Automatic tools cannot override an executor or a fixed archive.")
    image = step.get("image") or ""
    repository = tool_image if "/" in tool_image else "docker.io/library/" + tool_image
    check(re.fullmatch(re.escape(repository) + r"@sha256:[0-9a-f]{64}", image),
          "An automatic image must be pinned to its official repository.")
    versions = parse_lock(step)
    supplemental = versions.pop("sha256", None)
    check(bool(supplemental) == (template in ("composer", "cmake")),
          "Additional tool digest missing or not supported for this template.")
    if "native512" in versions:
        check(template == "pnpm" and "sha512" not in versions, "Invalid native package manager lock.")
    checksum = versions.pop("sha512", None) or versions.pop("native512", None)
    check(required <= versions.keys() <= (required | optional), "Incomplete or unexpected tool lock.")
    if template in ("composer", "cmake", "dotnet"):
        check(all(re.fullmatch(r"[0-9]{1,8}(?:[.][0-9]{1,8}){2}", version) for version in versions.values()),
              "Lock the full compiler and tool release numbers.")
    check(bool(checksum) == ("node" in required and template in versions), "Node package manager digest mismatch.")
    return versions, checksum


def retry(action, deadline, log):
    return retry_transient(action, deadline, log, DependencyFetchUnavailable)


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
        allowed = {x.strip() for x in os.getenv("SPK_BUILD_IMAGE_REGISTRIES", "").split(",") if x.strip()}
        images = {}
        for step in stages:
            if step.get("autoToolchain") or step.get("toolchainLock"):
                if managed_probe(step):
                    log("Local compiler " + step["toolchainLock"])
                    continue
                check(not replay, "Replay cannot download automatic tools or project dependencies.")
                check(os.getenv("SPK_TOOLCHAIN_PUBLIC_ENABLED", "true").lower() == "true",
                      "Public toolchain discovery is disabled on this Worker.")
                validate_pin(step)
                check(not allowed or step["image"].split("/")[0] in allowed,
                      "The locked registry is disabled on this Worker.")
                log("Toolchain " + step["toolchainLock"].split(";sha512=")[0].split(";native512=")[0].split(";sha256=")[0])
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
        if action := managed_probe(step):
            environment["SPK_WORKER_TOOLCHAIN"] = step["toolchainLock"]
            environment["SPK_WORKER_SCRIPT_TOOLS"] = "1"
            environment["SPK_WORKER_PROBE"] = action
            return
        if step.get("autoToolchain") in MODES.values():
            validate_script_pin(step)
            environment["SPK_WORKER_TOOLCHAIN"] = step["toolchainLock"]
            environment["SPK_WORKER_SCRIPT_TOOLS"] = "1"
            return
        versions, checksum = validate_pin(step)
        environment["SPK_WORKER_TOOLCHAIN"] = ";".join([worker_target_platform(), *(k + "=" + v for k, v in versions.items())])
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
