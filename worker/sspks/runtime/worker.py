#!/usr/bin/env python3
"""Claim and execute one SPK build on a dedicated worker account."""

from __future__ import annotations

import argparse
import errno
import gzip
import hashlib
import importlib.util
import json
import lzma
import os
import re
import shutil
import signal
import subprocess
import sys
import tarfile
import tempfile
import threading
import time
import zlib
from contextlib import suppress
from pathlib import Path

from sspks.runtime.sspks_core import (
    host_architecture,
    worker_target_platform,
    ATTEMPT_DEADLINE,
    execution_budget,
    ARCHIVE_LOG_NAME,
    BUILDKIT_SCHEMA_VERSION,
    BUILD_CANCELLED,
    EXECUTION_PERMIT,
    BUILD_TRANSCRIPT,
    BuildLeaseRevoked,
    BuildTranscript,
    DEPENDENCY_ARCHIVE_SCHEMA_VERSION,
    IDENTIFIER,
    INSTALL_DIR,
    LIVE_PROGRESS,
    MAX_SCRIPT_VALUES_BYTES,
    NODE_SCRIPT_SCHEMA_VERSION,
    NODE_TEMPLATES,
    PAYLOAD_ICON_SCHEMA_VERSION,
    PIPELINE_SCHEMA_VERSION,
    STEP_PIPELINE_SCHEMA_VERSION,
    TEST_PIPELINE_SCHEMA_VERSION,
    TEST_STEP_EXECUTOR,
    read_image_evidence,
    record_build_output,
    require_active_attempt,
    require_execution_permit,
    run_build_command,
    stage_log_report,
)
from sspks.config.registry import installed_hashes
from sspks.build import sspks_auto_dependencies as dependencies
from sspks.build import sspks_auto_verify as auto_verify
from sspks.build import sspks_dependency_routes as dependency_routes
from sspks.build import sspks_dependency_probe as dependency_probe
from sspks.build import sspks_project_trial as project_trial
from sspks.upgrade.sspks_upgrade_contract import UpgradeError, managed_attempt, prepare_finished_upgrade
from sspks.acceptance.sspks_accept_discovery import remember
from sspks.packaging.sspks_package import (
    spk_validation_diagnostic,
    assemble_spk,
    local_application_payload,
    prepare_package_metadata,
    validate_spk,
    write_package_icons,
    write_payload_icons,
)
from sspks.build.sspks_dependencies import (
    stage_dependency_directory,
)
from sspks.build.sspks_toolchain import prepare_script_tools, prepare_tools
from sspks.build.sspks_environment import preflight as environment_preflight
from sspks.build.sspks_steps import (
    STEP_EXECUTORS,
    buildkit_pnpm_revisions,
    check_pipeline_images,
    copy_script_output,
    execute_step,
    run_custom_stages,
    run_pipeline_steps,
    set_build_timeout,
    stage_script_inputs,
)
from sspks.runtime.sspks_transport import (
    WorkerApiError,
    fetch_script_input,
    request,
    send_heartbeats,
)
from sspks.runtime.sspks_pool import init_manager, init_pool, managed_member, run_pool
from sspks.runtime.sspks_monitor import PROCESS, LiveResources, host_id, preflight, publish_process, system_name
from sspks.sources.sspks_resources import Adapters, POLICY, SOURCE, claimed_inputs, retry_transient
from sspks.sources.sspks_network import NetworkCatalogError, catalog_available
from sspks.sources.sspks_git_acquire import SourceIntegrityError
from sspks.sources.sspks_sources import (
    fetch_pinned_source,
    source_failure,
    restore_source_archive,
)
from sspks.runtime.sspks_workspace import (
    PreflightFailure,
    check_build_environment,
    check_memory_capacity,
    check_workspace_capacity,
    in_worker_workspace,
    minimum_workspace_bytes,
    remove_scoped_containers,
)
from sspks.sources.sspks_images import (
    image_reference,
    offline_image_root,
    prepare_image,
)
from sspks.sources.sspks_image_recovery import maintain_builder, remember_origin


SOURCES = Adapters({
    "git": lambda *args, **kwargs: fetch_pinned_source(*args, **kwargs),
    "source-archive": lambda *args: restore_source_archive(*args),
})

SCRIPT_TOOLS_SCHEMA = 19
BUILDKIT_TOOLS_SCHEMA = 20
BUILDKIT_CAPABILITIES = (BUILDKIT_TOOLS_SCHEMA, auto_verify.BUILDKIT_CAPABILITY)
BUILDKIT_SCHEMAS = (BUILDKIT_SCHEMA_VERSION, 16, BUILDKIT_TOOLS_SCHEMA)


def prepare_application_inputs(task, workspace, environment, package_version):
    """Expose immutable release metadata and the reserved version, never credentials."""
    if package_version:
        if not re.fullmatch(r"[0-9]+(?:[._-][0-9]+)+", package_version) or len(package_version) > 64:
            raise ValueError("Invalid application package version")
        environment["SPK_WORKER_PACKAGE_VERSION"] = package_version
    assets = task.get("releaseAssets")
    if not assets:
        return
    for item in assets:
        if (set(item) != {"name", "size", "digest"}
                or not re.fullmatch(r"[a-zA-Z0-9][a-zA-Z0-9._+-]{0,254}", item["name"])
                or not re.fullmatch(r"sha256:[a-f0-9]{64}", item["digest"])
                or type(item["size"]) is not int or item["size"] <= 0):
            raise ValueError("Invalid GitHub release metadata")
    manifest = workspace / "sspks-release-assets.json"
    with manifest.open("x", encoding="utf-8") as output:
        json.dump(assets, output, separators=(",", ":"))
    manifest.chmod(0o444)
    environment["SPK_WORKER_RELEASE_ASSETS"] = str(manifest)


def build(task, workspace, log_stage, lock_fd, pipeline=None, package_version=None, access=None,
          package_icon=None, *, native_package_required=False, script=None, source_archive=None,
          application_only=False, application_archive=None):
    """Run the fixed build recipe or script within the Worker container."""
    target = worker_target_platform()
    if task.get("targetPlatform", "linux/amd64") != target:
        raise ValueError("Claimed task architecture does not match the Worker target")
    budget = execution_budget(task)
    build_timeout = budget["buildSeconds"]
    revision = (task.get("executionBudget") or {}).get("revision", 0)
    record_build_output(f"\n[policy={revision}] {json.dumps(budget, sort_keys=True)}\n".encode())
    environment = {
        "PATH": os.environ["PATH"],
        "HOME": os.environ["HOME"],
        "TMPDIR": str(workspace),
        "SPK_WORKER_TARGET_PLATFORM": target,
        "SPK_HOST_PYTHON": sys.executable,
        "GIT_CONFIG_NOSYSTEM": "1",
        "GIT_CONFIG_GLOBAL": "/dev/null",
        "GIT_TERMINAL_PROMPT": "0",
    }
    attempt_deadline = time.monotonic() + build_timeout + 180
    commit = task["commitSha"]
    if task.get("projectId"):
        environment["SPK_PROJECT_SCOPE"] = hashlib.sha256(task["projectId"].encode()).hexdigest()[:16]
        environment["SPK_SOURCE_COMMIT"] = commit
    environment["SPK_WORKER_SOURCE_REF"] = task.get("refName") or ""
    if not task.get("replay") and task.get("projectId") and task.get("pipelineRevisionId") and task.get("repository"):
        environment["SPK_WORKER_CACHE_SCOPE"] = json.dumps([
            task["projectId"], task["repository"], task["pipelineRevisionId"], target,
        ])
    environment.update(
        (name, os.environ[name])
        for name in ("DOCKER_HOST", "XDG_RUNTIME_DIR", "SPK_WORKER_DEPENDENCY_ROOT",
                     "SPK_BUILD_DEPENDENCY_ARCHIVES", "SPK_BUILDKIT_IMAGE", "SPK_BUILDKIT_NETWORK",
                     "SPK_BUILDKIT_PROXY", "SPK_BUILDKIT_MEMORY_GIB", "SPK_BUILDKIT_CONFIG",
                     "SPK_BUILDKIT_SNAPSHOTTER", "SPK_BUILDKIT_CLIENT_MEMORY_GIB")
        if name in os.environ
    )
    if task.get("replay"):
        # A reviewed script may be replayed, but the trial must not share layer caches or egress.
        environment["SPK_WORKER_REPLAY"] = "1"
        environment["SPK_BUILDKIT_NETWORK"] = "none"
        environment.pop("SPK_BUILDKIT_PROXY", None)
    environment.update({
        "SPK_BUILDKIT_CLIENT_MEMORY_GIB": str(budget["clientGiB"]),
        "SPK_BUILDKIT_MEMORY_GIB": str(budget["builderGiB"]),
        "SPK_BUILDKIT_CPUS": str(budget["builderCpus"]),
        "SPK_BUILDKIT_PIDS": str(budget["builderPids"]),
        "SPK_CONTAINER_PIDS": str(budget["containerPids"]),
    })

    def completed(path, recipe=None):
        # A restored Git archive has a verified tree object, but may have no commit object.
        tree = environment.get("SPK_WORKER_VERIFIED_TREE") or commit
        remember(workspace, tree, path, application_archive)
        return path, recipe

    if pipeline and pipeline.get("template") == "auto-verify":
        if (application_only or any(field is not None for field in
                                    (application_archive, script, source_archive, package_icon, access))):
            raise ValueError("Automatic verification requires an anonymous, fresh source checkout")
        return auto_verify.execute(task, pipeline, package_version, workspace, log_stage, budget, lock_fd), None

    if application_archive is not None:
        if pipeline is None or pipeline["id"] != task["pipelineRevisionId"]:
            raise ValueError("Packaging revision does not match the claimed task")
        deadline = attempt_deadline
        log_stage("prepare-archive")
        require_execution_permit()
        payload = stage_dependency_directory(workspace, "application", application_archive, environment, deadline)
        metadata = prepare_package_metadata(workspace, pipeline, package_version)
        if pipeline["template"] == "package":
            payload = local_application_payload(payload, metadata, built=task.get("source") != "WORKSPACE")
        if package_icon:
            if package_icon.startswith("payload:"):
                log_stage("render-icon")
                write_payload_icons(payload, package_icon.removeprefix("payload:"), metadata)
            else:
                log_stage("prepare-icon")
                if not package_icon.startswith("base64:"):
                    SOURCES.acquire("git", task, workspace, environment, lock_fd, access)
                write_package_icons(package_icon, workspace, commit, environment, metadata)
        log_stage("assemble-spk")
        artifact = workspace / "package.spk"
        assemble_spk(payload, pipeline, metadata, artifact, log_stage, environment, lock_fd)
        return completed(artifact)
    if task.get("source") == "WORKSPACE":
        if (task["repository"] or commit != "0" * 40 or source_archive is not None
                or (script is None and (pipeline is None or pipeline.get("schemaVersion", 1) < STEP_PIPELINE_SCHEMA_VERSION))
                or (script is not None and pipeline is not None)):
            raise ValueError("Invalid independent workspace task")
        environment["SPK_WORKER_EMPTY_SOURCE"] = "1"
        if pipeline is not None:
            environment["SPK_WORKER_WORKSPACE_PIPELINE"] = "1"
    elif source_archive is not None:
        if pipeline is not None and pipeline.get("schemaVersion") in BUILDKIT_SCHEMAS:
            raise ValueError("BuildKit requires the exact Git checkout, not a source archive")
        if access is not None:
            raise ValueError("A prepared public archive cannot replace an authenticated checkout")
        SOURCES.acquire("source-archive", task, source_archive, workspace, environment, lock_fd)
    else:
        require_git_checkout = pipeline is not None and pipeline.get("schemaVersion") in BUILDKIT_SCHEMAS
        SOURCES.acquire("git", task, workspace, environment, lock_fd, access, require_git_checkout=require_git_checkout)
    environment["SPK_WORKER_CONTAINER_SCOPE"] = workspace.parent.name.removeprefix("sspks-worker-")
    for field, key in (("projectId", "SPK_WORKER_PROJECT_ID"), ("id", "SPK_WORKER_TASK_ID")):
        if IDENTIFIER.fullmatch(task.get(field) or ""):
            environment[key] = task[field]
    environment["SPK_WORKER_IMAGE_EVIDENCE"] = str(workspace / "image-evidence")
    deadline = min(time.monotonic() + build_timeout, attempt_deadline)
    if script is not None:
        check_pipeline_images([script["image"]], environment, workspace, log_stage, deadline=deadline)
        metadata = workspace / "script-metadata"
        metadata.mkdir()
        step = {
            **script, "executor": TEST_STEP_EXECUTOR, "artifactPath": "",
        }
        output_directory = None
        values = script.get("structuredValues")
        if values is not None:
            inputs_path = workspace / "script-values-input.json"
            inputs_path.write_text(json.dumps(values["inputs"], ensure_ascii=False), encoding="utf-8")
            environment["SPK_WORKER_VALUES_INPUT"] = str(inputs_path)
        if script.get("producesFile") or (values is not None and values["outputs"]):
            output_directory = workspace / "script-output"
            output_directory.mkdir()
            environment["SPK_WORKER_SCRIPT_OUTPUT_DIRECTORY"] = str(output_directory)
        execute_step(STEP_EXECUTORS[TEST_STEP_EXECUTOR], step, workspace, commit, metadata,
                     environment, lock_fd, log_stage, deadline, 1, script.get("fileInputs", {}))
        if values is not None and values["outputs"]:
            copy_script_output(output_directory / "values.json", workspace / "script-values-output.json",
                               MAX_SCRIPT_VALUES_BYTES)
        output = copy_script_output(output_directory / "file", workspace / "script-output.bin") if script.get("producesFile") else None
        return output, None
    artifact = workspace / "package.spk"
    log_path = workspace / "build-spk.log"
    recipe_digest = workspace / "recipe.sha256"
    build_output = workspace / "application-payload.tar" if pipeline is not None else artifact
    command = [
        str(INSTALL_DIR / "build-spk.sh"), str(workspace), commit, image_reference(task["image"], environment), str(build_output),
    ]
    if pipeline is not None:
        schema_version = pipeline.get("schemaVersion", 1)
        stages = pipeline.get("stages") or []
        executors = {stage.get("executor", "shell") for stage in stages}
        step_pipeline = schema_version in (
            STEP_PIPELINE_SCHEMA_VERSION, PIPELINE_SCHEMA_VERSION, TEST_PIPELINE_SCHEMA_VERSION,
            DEPENDENCY_ARCHIVE_SCHEMA_VERSION, NODE_SCRIPT_SCHEMA_VERSION, PAYLOAD_ICON_SCHEMA_VERSION, 15, 17,
            SCRIPT_TOOLS_SCHEMA, *BUILDKIT_SCHEMAS,
        )
        payload_icon = package_icon is not None and package_icon.startswith("payload:")
        if ("buildkit-shell" in executors) != (schema_version in BUILDKIT_SCHEMAS):
            raise ValueError("BuildKit steps require pipeline schema version 14, 16 or 20")
        if (payload_icon and schema_version < PAYLOAD_ICON_SCHEMA_VERSION
                or schema_version == PAYLOAD_ICON_SCHEMA_VERSION and not payload_icon):
            raise ValueError("Icons from build outputs require pipeline schema version 10")
        has_dependencies = any(step.get("dependencyArchiveSha256") for step in stages)
        if (has_dependencies and schema_version < DEPENDENCY_ARCHIVE_SCHEMA_VERSION
                or schema_version == DEPENDENCY_ARCHIVE_SCHEMA_VERSION and not has_dependencies):
            raise ValueError("Fixed dependency archives require pipeline schema version 8 or later")
        has_node_script = any(step.get("executor") in NODE_TEMPLATES and step.get("command") for step in stages)
        if (has_node_script and schema_version < NODE_SCRIPT_SCHEMA_VERSION
                or schema_version == NODE_SCRIPT_SCHEMA_VERSION and not has_node_script):
            raise ValueError("Custom package.json script names require pipeline schema version 9 or later")
        has_tests = TEST_STEP_EXECUTOR in executors
        if (has_tests and schema_version < TEST_PIPELINE_SCHEMA_VERSION
                or schema_version == TEST_PIPELINE_SCHEMA_VERSION and not has_tests):
            raise ValueError("Test steps require pipeline schema version 7 or later")
        if not step_pipeline and (
                schema_version not in (1, 2, 3)
                or bool(stages) != (schema_version >= 2) or len(stages) > 4
                or not executors.issubset({"shell", "python"})
                or ("python" in executors) != (schema_version == 3)):
            raise ValueError("Unsupported pipeline schema version")
        if pipeline["id"] != task["pipelineRevisionId"] or pipeline["image"] != task["image"]:
            raise ValueError("Pipeline revision does not match the claimed task")
        if application_only:
            if not step_pipeline:
                raise ValueError("Application builds require pipeline steps")
            prepare_application_inputs(task, workspace, environment, package_version)
            metadata = workspace / "dsm-metadata"
            metadata.mkdir()
        else:
            metadata = prepare_package_metadata(workspace, pipeline, package_version)
            if package_icon and not payload_icon:
                log_stage("prepare-icon")
                write_package_icons(package_icon, workspace, commit, environment, metadata)
        automatic = any(stage.get("autoToolchain") or stage.get("toolchainLock") for stage in stages)
        script_tools = schema_version in (SCRIPT_TOOLS_SCHEMA, BUILDKIT_TOOLS_SCHEMA)
        if automatic != (schema_version == 17 or script_tools):
            raise ValueError("Automatic toolchains require pipeline schema 17, 19 or 20")
        if script_tools:
            stages = prepare_script_tools(pipeline, workspace, commit, environment, deadline, log_stage, task=task)
        elif automatic:
            prepare_tools(stages, workspace, log_stage, deadline, replay=task.get("replay"))
        check_pipeline_images([stage["image"] for stage in stages] + [task["image"]],
                              environment, workspace, log_stage, deadline=deadline)
        if step_pipeline:
            selected = next((stage for stage in stages if stage["stepKey"] == pipeline["packageStep"]), None)
            if (selected is None or selected["image"] != pipeline["image"]
                    or selected["executor"] != pipeline["template"] or selected["executor"] == TEST_STEP_EXECUTOR):
                raise ValueError("Packaging step does not match the claimed task")
            if script_tools and project_trial.enabled(task, stages):
                payload, evidence = project_trial.run(
                    task, stages, pipeline["packageStep"], workspace, commit, metadata, environment,
                    lock_fd, log_stage, deadline, run_pipeline_steps,
                )
            else:
                if automatic:
                    stages = environment_preflight(task, stages, workspace, commit, environment, deadline)
                payload, evidence = run_pipeline_steps(
                    stages, pipeline["packageStep"], workspace, commit, metadata, environment,
                    lock_fd, log_stage, deadline,
                )
            shutil.copyfile(evidence, workspace / "image-evidence")
            if application_only:
                log_stage("archive-application")
                archive_path = workspace / "application.tar.gz"
                with tarfile.open(archive_path, "w:gz", compresslevel=3) as archive:
                    for entry in sorted(payload.iterdir()):
                        require_active_attempt()
                        archive.add(entry, arcname=entry.name)
                return completed(archive_path)
            if payload_icon:
                log_stage("render-icon")
                write_payload_icons(payload, package_icon.removeprefix("payload:"), metadata)
            log_stage("assemble-spk")
            assemble_spk(payload, pipeline, metadata, artifact, log_stage, environment, lock_fd)
            return completed(artifact)
        command.extend(("", pipeline["template"], pipeline["workDirectory"],
                        pipeline["artifactPath"], str(metadata)))
        environment["SPK_WORKER_PAYLOAD_ONLY"] = "1"
        run_custom_stages(stages, workspace, commit, metadata, environment, lock_fd, log_stage, deadline)
    else:
        if task.get("pipelineRevisionId"):
            raise ValueError("Missing pipeline revision for the claimed task")
        check_pipeline_images([task["image"]], environment, workspace, log_stage, deadline=deadline)
        command.append(str(recipe_digest))
    log_stage("build-spk")
    require_execution_permit()
    set_build_timeout(environment, deadline)
    try:
        run_build_command(command, environment, lock_fd, log_path)
    except subprocess.CalledProcessError as error:
        if error.returncode == 43:
            log_stage("check-image")
        elif pipeline is not None and error.returncode == 42:
            log_stage("assemble-spk")
        raise
    if pipeline is not None:
        log_stage("assemble-spk")
        payload = workspace / "application-payload"
        payload.mkdir()
        with tarfile.open(build_output, "r:") as archive:
            archive.extractall(payload, filter="data")
        assemble_spk(payload, pipeline, metadata, artifact, log_stage, environment, lock_fd)
        return completed(artifact)
    log_stage("validate-spk")
    validate_spk(artifact, native=native_package_required)
    prepare_finished_upgrade(artifact, environment, lock_fd)
    log_stage("read-recipe-digest")
    return completed(artifact, recipe_digest.read_text().strip())


def report_http_preflight(password, check, process=None):
    fields = [f"{key}={value}" for key, value in check.items() if key not in ("docker", "resources") and value is not None]
    if check.get("resources"):
        fields.append("resources=" + json.dumps(check["resources"], separators=(",", ":")))
    if process is not None:
        fields.append("processSample=" + json.dumps(process, separators=(",", ":")))
    for key, value in check.get("docker", {}).items():
        if value is not None:
            fields.append(f"docker{key[0].upper() + key[1:]}={value}")
    try:
        request(password, "/preflight", fields, timeout=3)
    except WorkerApiError as error:
        if (check.get("resources") or process is not None) and error.status in (400, 415, 422):
            return report_http_preflight(password, {key: value for key, value in check.items() if key != "resources"})
        if error.status not in (403, 404):
            print(f"Build preflight report rejected (HTTP {error.status})", flush=True)
    except (OSError, ValueError, subprocess.SubprocessError):
        print("Build preflight report could not reach the platform", flush=True)


def report_local_preflight(exchange, check):
    publish_process(exchange, PROCESS.sample())
    with suppress(OSError):
        temporary = exchange / ".preflight"
        temporary.write_text(json.dumps(check), encoding="utf-8")
        temporary.replace(exchange / "preflight.json")


def supports_pipeline():
    return hasattr(tarfile, "data_filter") and all(
        (INSTALL_DIR / name).is_file() for name in ("build-application.sh", "package-spk.py")
    )


def worker_schema_version():
    if not supports_pipeline():
        return 0
    if importlib.util.find_spec("PIL") is None:
        return PIPELINE_SCHEMA_VERSION
    verification = auto_verify.available()
    if os.environ.get("SPK_BUILDKIT_IMAGE"):
        # Capability is opt-in. Validate local deployment settings before taking a lease.
        try:
            probe = subprocess.run([str(INSTALL_DIR / "build-spk.sh"), "--check-buildkit"], timeout=8)
        except (OSError, subprocess.TimeoutExpired):
            print("BuildKit capability check unavailable; claiming ordinary jobs only", flush=True)
        else:
            if probe.returncode == 0:
                return auto_verify.BUILDKIT_CAPABILITY if verification else BUILDKIT_TOOLS_SCHEMA
    return auto_verify.SCHEMA if verification else SCRIPT_TOOLS_SCHEMA  # ordinary steps only; the queue excludes BuildKit schemas


def main(active=None):
    """Run one task and report its SPK or failure."""
    credential = Path(os.environ["CREDENTIALS_DIRECTORY"]) / "worker-password"
    password = credential.read_text().strip()
    if not re.fullmatch(r"[a-f0-9]{64}", password):
        raise ValueError("Invalid worker credential")
    in_worker_workspace(lambda workspace, lock: run_task(password, workspace, lock, active),
                        lambda check: report_http_preflight(password, preflight(check), PROCESS.sample()))


def prewarm_image(image, workspace, policy):
    """An independent image lease shares one time budget across registry attempts."""
    deadline = time.monotonic() + 240
    outcome = {"failure": "PULL_TIMEOUT"}

    def pull():
        nonlocal outcome
        outcome = prepare_image(image, workspace, timeout=max(1, int(deadline - time.monotonic())))
        if outcome.get("failure") in ("PULL_TIMEOUT", "REGISTRY_UNAVAILABLE"):
            raise TimeoutError(outcome["failure"])
        return outcome

    try:
        with POLICY.bind(policy):
            result = retry_transient(pull, deadline, lambda text: print(text, flush=True), TimeoutError)
            if result.get("actualImageId"):
                remember_origin(image, result["actualImageId"])
            return result
    except NetworkCatalogError:
        return {"failure": "MIRROR_UNAVAILABLE"}
    except TimeoutError:
        return outcome


def run_image_preparation(password, workspace):
    route = "/image-preparations"
    try:
        fields = ["offlineImages=true"] if offline_image_root() else []
        fields.extend([f"targetPlatform={worker_target_platform()}", f"hostArchitecture={host_architecture()}"])
        image = request(password, route + "/claim", fields)
    except WorkerApiError as error:
        if error.status in (403, 404):
            return False
        raise
    if image is None:
        return False
    task, lease = image["id"], image["leaseId"]
    if not IDENTIFIER.fullmatch(task) or not IDENTIFIER.fullmatch(lease):
        raise ValueError("Invalid image preparation identifier")
    outcome = prewarm_image(image["image"], workspace, image.get("resourceFetchSettings"))
    fields = [f"leaseId={lease}", *(f"{key}={value}" for key, value in outcome.items())]
    request(password, f"{route}/{task}/finish", fields)
    print(f"Image preparation {task}: {outcome.get('failure', 'SUCCEEDED')}", flush=True)
    return True


def worker_capacity(schema):
    """Advertise the same limits over HTTP and the local file exchange."""
    limits = execution_budget({})
    capacity = {"hostArchitecture": host_architecture(), "targetPlatform": worker_target_platform(),
                "executionVersion": 1, "buildLimit": limits["buildSeconds"],
                "clientLimit": limits["clientGiB"], "builderLimit": limits["builderGiB"]}
    if schema in (16, 18, *BUILDKIT_CAPABILITIES):
        capacity["snapshotter"] = os.environ.get("SPK_BUILDKIT_SNAPSHOTTER") or "native"
        capacity["controlledNetwork"] = (os.environ.get("SPK_BUILDKIT_NETWORK") or "none") != "none"
    return capacity


def pool_capacity():
    """The supervisor can advertise a host even while no member processes exist."""
    disk = {"minimumFreeBytes": minimum_workspace_bytes()}
    try:
        disk["freeBytes"] = shutil.disk_usage(tempfile.gettempdir()).free
    except OSError:
        # Keep reporting processes and receiving drain plans without inventing a disk sample.
        state = "WORKSPACE_UNAVAILABLE"
    else:
        try:
            check_build_environment()
            check_memory_capacity()
            state = "DISK_LOW" if disk["freeBytes"] < disk["minimumFreeBytes"] else "READY"
        except PreflightFailure as error:
            state = error.check["state"]
    schema = worker_schema_version() if state == "READY" else 0
    capacity = worker_capacity(schema)
    report = preflight({"state": state})
    # A failed sampler must still allow the host to drain and revoke retired identities.
    # The scheduler will not cold-start a member from a partial resource sample.
    resources = report.get("resources") or {"hostId": host_id(), "os": system_name()}
    return {"state": state, "resources": resources, **disk, "targetPlatform": capacity["targetPlatform"],
            "hostArchitecture": capacity["hostArchitecture"], "pipelineSchemaVersion": schema,
            "buildSeconds": capacity["buildLimit"], "clientGiB": capacity["clientLimit"],
            "builderGiB": capacity["builderLimit"], "executionVersion": capacity["executionVersion"],
            "pythonWheels": str(schema in BUILDKIT_CAPABILITIES).lower(),
            "offlineImages": str(bool(offline_image_root())).lower()}


class ExecutionPermitUnavailable(RuntimeError):
    """Never start a command when the server may have reassigned this attempt."""


def obtain_execution_permit(password, identifier, lease, workspace, reserve_mib):
    # Input preparation may have filled the disk or exhausted memory after the initial preflight.
    if type(reserve_mib) is not int or not 0 <= reserve_mib <= 65536:
        raise ValueError("Invalid execution memory reserve")
    try:
        check_workspace_capacity(workspace)
        check_memory_capacity(reserve_mib * 1024**2)
    except PreflightFailure as error:
        state = error.check["state"]
        if state == "DISK_LOW":
            raise OSError(errno.ENOSPC, "Workspace reserve reached before execution") from None
        if state == "MEMORY_LOW":
            raise OSError(errno.ENOMEM, "Memory reserve reached before execution") from None
        raise ValueError("Cannot recheck execution resources") from None
    try:
        allowed = request(password, f"/{identifier}/execution-permit", [f"leaseId={lease}"], timeout=8)
    except (WorkerApiError, subprocess.SubprocessError, OSError, ValueError):
        raise ExecutionPermitUnavailable() from None
    if allowed is not True:
        raise ExecutionPermitUnavailable()


def run_task(password, workspace, lock_fd, active=None):
    """Claim a task only after the filesystem workspace is available."""
    if active and not active():
        return
    if run_image_preparation(password, workspace):
        return
    if not os.getenv("SPK_CACHE_POOL"):
        # Fixed HTTP workers have no pool maintenance process. No lease is active here.
        with suppress(OSError, ValueError, subprocess.SubprocessError):
            maintain_builder()
    schema = worker_schema_version()
    extensions, contracts = installed_hashes()
    capabilities = [f"dependencySourcesSha256={dependency_routes.catalog_hash()}", "httpsGit=true", "heartbeat=true",
                    "executionPermit=true", "managedAcceptance=true",
                    f"acceptanceExtensionsSha256={extensions}", f"acceptanceContractsSha256={contracts}"]
    if catalog_available():
        capabilities.extend(("dependencyCatalog=true", "dependencyCatalogV2=true"))
    capabilities.extend(f"{key}={value}" for key, value in worker_capacity(schema).items())
    if schema in BUILDKIT_CAPABILITIES:
        capabilities.append("pythonWheels=true")
        if revisions := buildkit_pnpm_revisions():
            capabilities.append(f"buildkitPnpmRevisions={revisions}")
    if schema:
        capabilities.extend(("platformPipeline=true", "spkVersionOverride=true", "upgradeHooks=true",
                             f"pipelineSchemaVersion={schema}", "composePipeline=true", "scriptTasks=true", "scriptFileTransfers=true", "scriptValueTransfers=true"))
    if active and not active():
        return
    claim = request(password, "/claim", capabilities)
    if claim is None:
        if not active or active():
            dependency_probe.poll(request, password)
        return

    task = claim["task"]
    lease = claim["leaseId"]
    if not IDENTIFIER.fullmatch(task["id"]) or not IDENTIFIER.fullmatch(lease):
        raise ValueError("Invalid build task or lease identifier")
    cancelled = threading.Event()
    token = BUILD_CANCELLED.set(cancelled)
    shutdown = threading.Event()
    heartbeat = None
    progress = ["claimed", b""]
    live_token = LIVE_PROGRESS.set(progress)
    try:
        if claim.get("heartbeat"):
            request(password, f"/{task['id']}/heartbeat", [f"leaseId={lease}", "phase=claimed"], timeout=8)
            monitor = LiveResources(workspace)
            heartbeat = threading.Thread(
                target=send_heartbeats, args=(password, task["id"], lease, shutdown, cancelled, progress, monitor),
                daemon=True,
            )
            heartbeat.start()
            threading.Thread(target=monitor.collect, args=(shutdown,), daemon=True).start()

        def report_phase(phase):
            progress[0] = phase

        grant = None
        if claim.get("executionPermit") is True:
            grant = lambda: obtain_execution_permit(password, task["id"], lease, workspace,
                                                     claim.get("executionReserveMiB", 0))
        permission = EXECUTION_PERMIT.set(grant)
        try:
            run_claimed_task(password, workspace, claim, task, lease, lock_fd, report_phase)
        finally:
            EXECUTION_PERMIT.reset(permission)
    except ExecutionPermitUnavailable:
        # No finish on an ambiguous response. Only the server knows whether it committed a grant.
        print("Execution permit unavailable. No project command started.", flush=True)
    except BuildLeaseRevoked:
        finish_cancelled_attempt(password, workspace, task, lease)
    except WorkerApiError as error:
        if (error.status, error.error_code) != (409, "0040003"):
            raise
        finish_cancelled_attempt(password, workspace, task, lease)
    finally:
        BUILD_CANCELLED.reset(token)
        LIVE_PROGRESS.reset(live_token)
        if heartbeat is not None:
            shutdown.set()
            heartbeat.join(timeout=9)


def finish_cancelled_attempt(password, workspace, task, lease):
    remove_scoped_containers(workspace.parent.name.removeprefix("sspks-worker-"))
    try:
        fields = [f"leaseId={lease}"]
        archive = workspace / ARCHIVE_LOG_NAME
        if archive.is_file():
            fields.append(f"archiveLog=@{archive}")
        result = request(password, f"/{task['id']}/finish", fields)
        print(f"Build {task['id']} finished as {result['state']}", flush=True)
    except WorkerApiError as error:
        if (error.status, error.error_code) != (409, "0040003"):
            raise


def execute_attempt(workspace, task, pipeline, package_version, fetch_access, lock_fd, package_icon=None,
                    report_phase=None, *, native_package_required=False, script=None,
                    script_files=None, read_script_input=None, script_values=None, source_archive=None,
                    application_only=False, application_archive=None, managed_acceptance=None, dependency_sources=None):
    """Archive this execution for either the local executor or HTTP worker."""
    with gzip.open(workspace / ARCHIVE_LOG_NAME, "wb", compresslevel=3) as stream:
        token = BUILD_TRANSCRIPT.set(BuildTranscript(stream))
        source_token = SOURCE.set(task)
        try:
            return build_attempt(workspace, task, pipeline, package_version, fetch_access, lock_fd, package_icon,
                                 report_phase, native_package_required, script, script_files, read_script_input,
                                 script_values, source_archive, application_only, application_archive, managed_acceptance,
                                 dependency_sources)
        except BuildLeaseRevoked:
            record_build_output(b"\n[Build execution stopped after its lease was revoked.]\n")
            raise
        finally:
            SOURCE.reset(source_token)
            BUILD_TRANSCRIPT.reset(token)


def container_termination(error, workspace, stage):
    """Only accept the host wrapper's bounded, private record alongside the image evidence."""
    if not isinstance(error, subprocess.CalledProcessError) or error.returncode != 1:
        return None
    step = re.fullmatch(r"custom-stage-([1-9]|1[0-2])", stage)
    if not step and stage != "build-spk":
        return None
    name = f"stage-{step[1]}-image-evidence" if step else "image-evidence"
    evidence = workspace / name
    marker = workspace / (name + ".termination")
    with suppress(OSError):
        info = marker.lstat()
        if (marker.is_file() and not marker.is_symlink() and info.st_nlink == 1 and info.st_uid == os.getuid()
                and info.st_size <= 32 and evidence.is_file() and not evidence.is_symlink()):
            return {b"container-oom\n": "container-oom", b"builder-oom\n": "builder-oom",
                    b"process-timeout\n": "process-timeout"}.get(marker.read_bytes())
    return None


def resource_cause(error):
    if isinstance(error, dependencies.DependencySpaceError):
        return "disk-full"
    # A failed destination write is wrapped to prevent a fallback to another registry.
    if isinstance(error, dependencies.DependencyArchiveError):
        error = error.__cause__
    if isinstance(error, OSError):
        if error.errno in (errno.ENOSPC, errno.EDQUOT):
            return "disk-full"
        if error.errno == errno.ENOMEM:
            return "memory-full"
    return None


def preparation_failure(error, workspace, phases, stage):
    """Trust host-side transfer types and creation evidence, never project output."""
    first = not any(phase.startswith(("custom-stage-", "build-spk:")) for phase in phases[:-1])
    if resource_cause(error):
        return "resource-exhausted"
    if isinstance(error, dependencies.DependencyAccessError):
        return "dependency-auth"
    if isinstance(error, dependencies.DependencyNotFound):
        return "dependency-missing"
    if isinstance(error, dependencies.DependencyIntegrityError):
        return "dependency-integrity"
    if first and isinstance(error, dependencies.DependencyFetchUnavailable):
        return "docker-transient" if stage == "prepare-toolchain" else "dependency-transient"
    if not isinstance(error, subprocess.CalledProcessError):
        return stage
    step = re.fullmatch(r"custom-stage-([1-9]|1[0-2])", stage)
    if not step and stage != "build-spk":
        return stage
    code = {44: "source-archive", 45: "docker-mount", 46: "docker-transient", 47: "resource-exhausted"}.get(error.returncode)
    if not code or (not first and code in ("source-archive", "docker-transient")):
        return stage
    name = f"stage-{step[1]}-image-evidence" if step else "image-evidence"
    evidence = workspace / name
    marker = workspace / (name + ".preflight")
    with suppress(OSError):
        if (not evidence.exists() and not marker.is_symlink() and marker.is_file()
                and marker.read_bytes() == f"{error.returncode}\n".encode()):
            return code
    return stage


def build_attempt(workspace, task, pipeline, package_version, fetch_access, lock_fd, package_icon,
                  report_phase, native_package_required, script=None, script_files=None, read_script_input=None,
                  script_values=None, source_archive=None, application_only=False, application_archive=None,
                  managed_acceptance=None, dependency_sources=None):
    started = time.monotonic_ns()
    phases = []

    def elapsed_millis():
        return (time.monotonic_ns() - started) // 1_000_000

    def log_stage(stage):
        require_active_attempt()
        elapsed = elapsed_millis()
        phases.append(f"{stage}:{elapsed}")
        record_build_output(f"\n--- {stage} ({elapsed} ms) ---\n".encode())
        if report_phase is not None:
            report_phase(stage)
        print(f"Build {task['id']} stage={stage}", flush=True)

    log_stage("claimed")
    transfers = []
    summary_path = workspace / "claimed.log"
    try:
        summary_path.unlink(missing_ok=True)
        settings = task.get("resourceFetchSettings")
        if pipeline and pipeline.get("template") == "auto-verify":
            settings = {**(settings or {}), "cacheEnabled": False}
        with POLICY.bind(settings), dependency_routes.bind(dependency_sources) as transfers, \
                managed_attempt(managed_acceptance):
            independent = task.get("source") == "WORKSPACE"
            log_stage("prepare-workspace" if independent or application_archive else "fetch-source")
            source_icon = package_icon and not package_icon.startswith(("base64:", "payload:"))
            access = None if independent or (application_archive and not source_icon) else fetch_access()
            if script is not None and script_files is not None:
                script = {
                    **script,
                    "fileInputs": stage_script_inputs(workspace, script_files["inputs"], read_script_input),
                    "producesFile": script_files["output"],
                }
            if script is not None and script_values is not None:
                script = {**script, "structuredValues": script_values}
            deadline_token = ATTEMPT_DEADLINE.set(time.monotonic() + execution_budget(task)["buildSeconds"] + 180)
            try:
                artifact, digest = build(task, workspace, log_stage, lock_fd, pipeline, package_version, access,
                                     package_icon, native_package_required=native_package_required, script=script,
                                     source_archive=source_archive, application_only=application_only,
                                     application_archive=application_archive)
                require_active_attempt()
            finally:
                ATTEMPT_DEADLINE.reset(deadline_token)
    except (OSError, EOFError, ValueError, tarfile.TarError, lzma.LZMAError, zlib.error, subprocess.SubprocessError,
            WorkerApiError) as error:
        stage = phases[-1].split(":")[0]
        verification_rejected = stage == "claimed" and (
            isinstance(error, NetworkCatalogError) or managed_acceptance is not None or dependency_sources is not None)
        if verification_rejected:
            stage = "prepare-workspace"
            log_stage(stage)
        original = stage
        termination = container_termination(error, workspace, stage)
        if task.get("executionBudget") and not verification_rejected:
            if resource_cause(error):
                stage = "resource-exhausted"
            elif stage == "fetch-source" and (not source_archive or isinstance(error, SourceIntegrityError)):
                stage = source_failure(error)
            elif termination in ("container-oom", "builder-oom"):
                stage = "resource-exhausted"
            elif stage != "claimed":
                stage = preparation_failure(error, workspace, phases, stage)
        if stage != original:
            # Keep the original start time and the same host log, including earlier transfer attempts.
            phases[-1] = f"{stage}:{phases[-1].partition(':')[2]}"
            with suppress(OSError):
                (workspace / f"{original}.log").replace(workspace / f"{stage}.log")
        diagnostic = f"Build {task['id']} stage={stage} failed ({type(error).__name__})"
        # Keep the existing phase protocol. These fixed codes only explain a failure, never authorize replay.
        cause = termination
        if verification_rejected:
            if isinstance(error, NetworkCatalogError):
                cause = "network-policy"
                diagnostic += " - 无法核验本次任务的网络配置，请检查平台与 Worker 的共享目录和授权。"
            elif dependency_sources is not None and isinstance(error, dependency_routes.DependencyArchiveError):
                cause = "dependency-policy"
                diagnostic += " - 无法核验依赖源，请检查 Worker 授权清单和代理。"
            else:
                cause = "acceptance-policy"
                diagnostic += " - 无法核验平台验收参数，请检查 Worker 基线和审批修订。"
        elif stage == "resource-exhausted" and not termination:
            cause = resource_cause(error)
            if isinstance(error, subprocess.CalledProcessError) and error.returncode == 47:
                cause = "docker-disk-full"
        elif isinstance(error, dependencies.DependencyFetchUnavailable) and stage.startswith("custom-stage-"):
            cause = "dependency-after-command"
        elif isinstance(error, subprocess.TimeoutExpired):
            cause = "process-timeout"
        if cause:
            diagnostic += f"\n[worker-cause] {cause}"
        if stage in ("assemble-spk", "validate-spk") and type(error) is UpgradeError:
            diagnostic += f" - {error}"
        if stage == "validate-spk" and (reason := spk_validation_diagnostic(error)):
            diagnostic += f" - {reason}"
        print(diagnostic, flush=True)
        record_build_output(f"\n{diagnostic}\n".encode())
        with suppress(OSError):
            with (workspace / f"{stage}.log").open("a", encoding="utf-8") as log:
                log.write(f"\n{diagnostic}\n")
        phases.append(f"attempt-end:{elapsed_millis()}")
        return None, {"phaseTrace": phases, "failureStage": stage,
                      **read_image_evidence(workspace / "image-evidence")}
    finally:
        if transfers:
            summary = "[dependency-summary] " + json.dumps(transfers, separators=(",", ":")) + "\n"
            with suppress(OSError):
                summary_path.write_text(summary, encoding="utf-8")
                record_build_output(summary.encode())
    if script is not None:
        log_stage("report-script")
        return artifact, {"phaseTrace": phases, "scriptSucceeded": True}
    log_stage("upload-archive" if application_only else "upload-spk")
    return artifact, {"phaseTrace": phases, "recipeSha256": digest,
                      **read_image_evidence(workspace / "image-evidence")}


def run_local(exchange, workspace, lock_fd):
    """Accept an in-process Java task over stdin and return files to that caller."""
    shutdown = threading.Event()
    sampler = LiveResources(workspace)
    threading.Thread(target=sampler.collect, args=(shutdown, exchange), daemon=True).start()
    try:
        return exchange_task(exchange, workspace, lock_fd)
    finally:
        shutdown.set()


def exchange_task(exchange, workspace, lock_fd):
    (exchange / "dependency-sources").write_text(dependency_routes.catalog_hash(), encoding="ascii")
    if catalog_available():
        (exchange / "dependency-catalog").write_text("1", encoding="ascii")
        (exchange / "dependency-catalog-v2").write_text("1", encoding="ascii")
    (exchange / "managed-acceptance").write_text(" ".join(installed_hashes()), encoding="ascii")
    (exchange / "script-tasks").touch()
    (exchange / "script-file-transfers").touch()
    (exchange / "script-value-transfers").touch()
    if offline_image_root():
        (exchange / "offline-images").touch()
    ready = exchange / ".ready"
    schema = worker_schema_version()
    if schema in BUILDKIT_CAPABILITIES:
        (exchange / "python-wheels").write_text("1", encoding="ascii")
        if revisions := buildkit_pnpm_revisions():
            (exchange / "buildkit-pnpm-revisions").write_text(revisions, encoding="ascii")
    (exchange / "capacity.json").write_text(json.dumps(worker_capacity(schema)), encoding="utf-8")
    ready.write_text(str(schema), encoding="utf-8")
    ready.replace(exchange / "ready")
    raw = sys.stdin.buffer.read()
    if not raw:
        return
    spec = json.loads(raw)
    if "prepareImage" in spec:
        outcome = prewarm_image(spec["prepareImage"], workspace, spec.get("resourceFetchSettings"))
        (exchange / "image-result.json").write_text(json.dumps(outcome), encoding="utf-8")
        return

    def report_phase(phase):
        with suppress(OSError):
            pending = exchange / ".progress"
            pending.write_text(phase, encoding="utf-8")
            pending.replace(exchange / "progress")

    try:
        artifact, result = execute_attempt(
            workspace, claimed_inputs(spec["task"], spec), spec.get("pipeline"), spec.get("packageVersion"),
            lambda: spec.get("access"), lock_fd, spec.get("packageIcon"), report_phase,
            native_package_required=spec.get("nativePackageRequired", False), script=spec.get("script"),
            script_files=spec.get("scriptFiles"),
            read_script_input=lambda name: (exchange / "script-inputs" / name).read_bytes(),
            script_values=spec.get("scriptValues"),
            source_archive=spec.get("sourceArchive"),
            application_only=spec.get("applicationOnly", False),
            application_archive=spec.get("applicationArchive"),
            managed_acceptance=spec.get("managedAcceptance"),
            dependency_sources=spec.get("dependencySources"),
        )
    except BuildLeaseRevoked:
        remove_scoped_containers(workspace.parent.name.removeprefix("sspks-worker-"))
        archive = workspace / ARCHIVE_LOG_NAME
        if archive.is_file():
            archive.replace(exchange / ARCHIVE_LOG_NAME)
        (exchange / "result.json").write_text(json.dumps({"cancelled": True}), encoding="utf-8")
        return
    (workspace / ARCHIVE_LOG_NAME).replace(exchange / ARCHIVE_LOG_NAME)
    log_path = stage_log_report(workspace, result["phaseTrace"])
    if log_path is not None:
        log_path.replace(exchange / log_path.name)
    if artifact is not None:
        filename = "script-output.bin" if spec.get("script") else "application.tar.gz" if spec.get("applicationOnly") else "package.spk"
        artifact.replace(exchange / filename)
    values = workspace / "script-values-output.json"
    if result.get("scriptSucceeded") and values.is_file():
        values.replace(exchange / values.name)
    (exchange / "result.json").write_text(json.dumps(result), encoding="utf-8")


def run_claimed_task(password, workspace, claim, task, lease, lock_fd, report_phase):
    """Build from the claimed inputs and report the outcome."""
    route = f"/{task['id']}/finish"
    fields = [f"leaseId={lease}"]
    artifact, result = execute_attempt(
        workspace, claimed_inputs(task, claim), claim.get("pipeline"), claim.get("packageVersion"),
        lambda: request(password, f"/{task['id']}/git-access", fields), lock_fd, claim.get("packageIcon"),
        report_phase, native_package_required=claim.get("nativePackageRequired", False), script=claim.get("script"),
        script_files=claim.get("scriptFiles"),
        read_script_input=lambda name: fetch_script_input(password, task["id"], lease, name),
        script_values=claim.get("scriptValues"),
        source_archive=claim.get("sourceArchive"),
        application_only=claim.get("applicationOnly", False),
        application_archive=claim.get("applicationArchive"),
        managed_acceptance=claim.get("managedAcceptance"),
        dependency_sources=claim.get("dependencySources"),
    )
    phase_trace = result.pop("phaseTrace")
    for phase in phase_trace:
        name, _, elapsed = phase.partition(":")
        fields.append(f"phaseEndMillis={elapsed}" if name == "attempt-end" else f"phaseTrace={phase}")
    fields.extend(f"{name}={value}" for name, value in result.items() if value is not None)
    fields.append(f"archiveLog=@{workspace / ARCHIVE_LOG_NAME}")
    log_path = stage_log_report(workspace, phase_trace)
    if log_path is not None:
        fields.append(f"buildLog=@{log_path}")
    require_active_attempt()
    values = workspace / "script-values-output.json"
    upload = list(fields)
    if result.get("scriptSucceeded") and values.is_file():
        upload.append(f"valuesOutput=@{values}")
    if artifact is not None:
        upload.append(f"file=@{artifact}")
    if len(upload) == len(fields):
        request(password, route, fields)
        return
    try:
        try:
            result = request(password, route, upload)
        except subprocess.CalledProcessError as error:
            require_active_attempt()
            # A dropped transport can hide a successful, idempotent submission.
            print(f"Build {task['id']} upload interrupted: {error.returncode}", flush=True)
            result = request(password, route, upload)
    except WorkerApiError as error:
        if not error.rejects_artifact():
            raise
        print(f"Build {task['id']} artifact rejected: {error}", flush=True)
        stage = "report-script" if claim.get("script") else "upload-archive" if claim.get("applicationOnly") else "upload-spk"
        failure = [field for field in fields if not field.startswith(("recipeSha256=", "scriptSucceeded="))]
        diagnostic = f"Platform rejected output (HTTP {error.status}, code {error.error_code or 'unknown'})."
        if error.error_code == "0010054":
            diagnostic += " 任务领取后受信规则已变更，请按新版本重新验收。"
        elif error.error_code == "0040155":
            diagnostic += " 平台未能核对本次提交、镜像和安装包的包内运行记录，验证包未入库。"
        (workspace / f"{stage}.log").write_text(diagnostic + "\n", encoding="utf-8")
        failure = [field for field in failure if not field.startswith("buildLog=")]
        report = stage_log_report(workspace, phase_trace)
        if report is not None:
            failure.append(f"buildLog=@{report}")
        request(password, route, [*failure, f"failureStage={stage}"])
        return
    if result["state"] != "SUCCEEDED":
        raise RuntimeError(f"Build {task['id']} finished as {result['state']}")

    print(f"Build {task['id']} returned its artifact", flush=True)


def cli():
    parser = argparse.ArgumentParser(description=__doc__)
    mode = parser.add_mutually_exclusive_group()
    mode.add_argument("--verify-projects", nargs=3, type=Path, metavar=("SOURCES", "CATALOG", "OUTPUT"),
                      help="Run independent cold project trials without publication or device access")
    mode.add_argument("--local", type=Path, metavar="EXCHANGE")
    mode.add_argument("--init-pool", type=Path, metavar="DIRECTORY", help="Create new per-instance credentials")
    mode.add_argument("--init-manager", type=Path, metavar="DIRECTORY", help="Create just a pool manager credential")
    mode.add_argument("--managed-member", type=int, nargs=2, help=argparse.SUPPRESS)
    mode.add_argument("--pool", type=Path, metavar="DIRECTORY", help="Run registered Workers concurrently")
    parser.add_argument("--count", type=int, help="Number of new Worker identities (default 2)")
    parser.add_argument("--prefix", help="Host-specific pool name prefix (default worker)")
    parser.add_argument("--once", action="store_true", help="Poll once per pool member")
    args = parser.parse_args()
    if args.count is not None and not args.init_pool:
        parser.error("--count requires --init-pool")
    if args.prefix is not None and not (args.init_pool or args.init_manager):
        parser.error("--prefix requires --init-pool or --init-manager")
    if args.once and os.environ.get("SPK_WORKER_POOL_MODE") == "managed":
        parser.error("--once is limited to fixed pools")
    if args.verify_projects:
        if args.once:
            parser.error("--once is limited to fixed pools")
        from sspks.build.sspks_delivery import verify_projects
        return verify_projects(*args.verify_projects)
    if args.init_pool:
        init_pool(args.init_pool, 2 if args.count is None else args.count,
                  "worker" if args.prefix is None else args.prefix)
    elif args.init_manager:
        if not args.prefix:
            parser.error("--init-manager requires --prefix")
        init_manager(args.init_manager, args.prefix)
    elif args.managed_member:
        managed_member(*args.managed_member, main)
    elif args.local:
        cancelled = threading.Event()
        BUILD_CANCELLED.set(cancelled)
        signal.signal(signal.SIGTERM, lambda *_: cancelled.set())
        in_worker_workspace(lambda workspace, lock: run_local(args.local, workspace, lock),
                            lambda check: report_local_preflight(args.local, preflight(check)))
    elif args.pool or os.environ.get("SPK_WORKER_POOL"):
        sys.exit(run_pool(args.pool or Path(os.environ["SPK_WORKER_POOL"]), args.once, pool_capacity))
    else:
        main()
