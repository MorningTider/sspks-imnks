#!/usr/bin/env python3
"""Claim and execute one SPK build on a dedicated worker account."""

from __future__ import annotations

import argparse
import base64
import fcntl
import gzip
import hashlib
import http.client
import importlib.util
import io
import json
import lzma
import os
import posixpath
import re
import select
import shutil
import signal
import stat
import subprocess
import sys
import tarfile
import tempfile
import threading
import time
import zlib
from contextlib import suppress
from contextvars import ContextVar
from dataclasses import dataclass
from pathlib import Path, PurePosixPath
from typing import BinaryIO, Protocol
from urllib.parse import urlsplit

INSTALL_DIR = Path(__file__).resolve().parent
REPOSITORY_PATH = re.compile(r"/[A-Za-z0-9_.-]+(?:/[A-Za-z0-9_.-]+)+/?")
COMMIT = re.compile(r"[a-f0-9]{40}")
IDENTIFIER = re.compile(r"[a-f0-9-]{36}")
IMAGE_COMPONENT = r"[a-z0-9]+(?:[._-]+[a-z0-9]+)*"
REGISTRY_LABEL = r"[a-z0-9](?:[a-z0-9-]*[a-z0-9])?"
REGISTRY_HOST = rf"(?:localhost|{REGISTRY_LABEL}(?:[.]{REGISTRY_LABEL})+)"
PINNED_IMAGE = re.compile(
    rf"{REGISTRY_HOST}(?::[1-9][0-9]{{0,4}})?/{IMAGE_COMPONENT}"
    rf"(?:/{IMAGE_COMPONENT})*@sha256:[a-f0-9]{{64}}"
)
CONTAINER_SCOPE_LABEL = "com.morningtider.sspks.worker"
BUILD_LOG_LIMIT = 262144
ARCHIVE_LOG_LIMIT = 8 * 1024 * 1024
ARCHIVE_LOG_NAME = "build-output.log.gz"
ARCHIVE_LIMIT_NOTICE = b"\n[Log archive reached the 8 MiB retention limit; later output is available in the journal.]\n"
TRUNCATED_LOG = "[Earlier build output omitted]\n"
STEP_PIPELINE_SCHEMA_VERSION = 4
PIPELINE_SCHEMA_VERSION = 5
TEST_PIPELINE_SCHEMA_VERSION = 7
DEPENDENCY_ARCHIVE_SCHEMA_VERSION = 8
NODE_SCRIPT_SCHEMA_VERSION = 9
PAYLOAD_ICON_SCHEMA_VERSION = 10
APPLICATION_PIPELINE_CAPABILITY = 13
BUILDKIT_SCHEMA_VERSION = 14
NODE_TEMPLATES = {"npm", "pnpm"}
NODE_SCRIPT = re.compile(r"[A-Za-z0-9][A-Za-z0-9:._-]{0,63}")
TEST_STEP_EXECUTOR = "test-shell"
MAX_ICON_BYTES = 256 * 1024
MAX_ICON_EDGE = 2048
PACKAGE_ICONS = (("PACKAGE_ICON.PNG", 64), ("PACKAGE_ICON_256.PNG", 256))
MAX_STEPS = 12
STEP_KEY = re.compile(r"[a-z][a-z0-9-]{0,31}")
LOCAL_SOURCE_TIMEOUT = 90
GIT_FETCH_TIMEOUT = 10 * 60
GIT_LOW_SPEED_SECONDS = 90
SOURCE_FETCH_ATTEMPTS = 3
SOURCE_ARCHIVE_TIMEOUT = 420
SOURCE_ARCHIVE_MAX_BYTES = 256 * 1024 * 1024
SOURCE_TREE_MAX_BYTES = 2 * 1024 * 1024 * 1024
GITHUB_REPOSITORY = re.compile(r"https://github\.com/([A-Za-z0-9-]{1,39})/([A-Za-z0-9_.-]{1,100})/?")
GIT_TRANSIENT_ERROR = re.compile(
    rb"operation too slow|empty reply from server|curl (?:18|28|52|55|56)\b|"
    rb"connection (?:timed out|reset by peer)|GnuTLS recv error \(-110\)|"
    rb"failed to connect to [^\s]+ port [0-9]+|"
    rb"(?:http(?: error)?|the requested url returned error:) (?:502|503|504)\b",
    re.IGNORECASE,
)
BUILD_CANCELLED = ContextVar("build_cancelled", default=None)
BUILD_TRANSCRIPT = ContextVar("build_transcript", default=None)
LIVE_PROGRESS = ContextVar("live_progress", default=None)
LIVE_OUTPUT_LIMIT = 12288


@dataclass
class BuildTranscript:
    stream: BinaryIO
    remaining: int = ARCHIVE_LOG_LIMIT - len(ARCHIVE_LIMIT_NOTICE)
    truncated: bool = False

    def write(self, data):
        if self.truncated:
            return
        kept = data[:self.remaining]
        self.stream.write(kept)
        self.remaining -= len(kept)
        if len(kept) < len(data):
            self.stream.write(ARCHIVE_LIMIT_NOTICE)
            self.truncated = True


def record_build_output(data):
    progress = LIVE_PROGRESS.get()
    if progress is not None:
        progress[1] = (progress[1] + data)[-LIVE_OUTPUT_LIMIT:]
    transcript = BUILD_TRANSCRIPT.get()
    if transcript is not None:
        transcript.write(data)


class BuildLeaseRevoked(Exception):
    """The current attempt must stop before any result can be reported."""


class DependencyArchiveError(ValueError):
    """The requested dependency archive cannot be mounted safely."""


def require_active_attempt():
    cancelled = BUILD_CANCELLED.get()
    if cancelled is not None and cancelled.is_set():
        raise BuildLeaseRevoked()


def stop_build_process(process):
    with suppress(ProcessLookupError):
        os.killpg(process.pid, signal.SIGTERM)
    with suppress(subprocess.TimeoutExpired):
        process.wait(timeout=3)
    with suppress(ProcessLookupError):
        os.killpg(process.pid, signal.SIGKILL)


def wait_for_build_process(process, timeout=None):
    deadline = None if timeout is None else time.monotonic() + timeout
    while True:
        require_active_attempt()
        remaining = 0.5 if deadline is None else deadline - time.monotonic()
        if remaining <= 0:
            raise subprocess.TimeoutExpired(process.args, timeout)
        try:
            return process.wait(timeout=min(0.5, remaining))
        except subprocess.TimeoutExpired:
            continue


def run_build_command(command, environment, lock_fd, log_path, timeout=None):
    """Stream all output to the journal and retain a bounded tail for this phase."""
    marker = TRUNCATED_LOG.encode()
    tail_limit = BUILD_LOG_LIMIT - len(marker)
    truncated = False
    output = bytearray(log_path.read_bytes() if log_path.is_file() else b"")
    current_output_bytes = 0
    require_active_attempt()
    deadline = None if timeout is None else time.monotonic() + timeout
    with subprocess.Popen(command, env=environment, pass_fds=(lock_fd,), start_new_session=True,
                          stdout=subprocess.PIPE, stderr=subprocess.STDOUT) as process:
        try:
            while True:
                require_active_attempt()
                remaining = 0.5 if deadline is None else deadline - time.monotonic()
                if remaining <= 0:
                    raise subprocess.TimeoutExpired(command, timeout)
                ready, _, _ = select.select([process.stdout], [], [], min(0.5, remaining))
                if not ready:
                    continue
                chunk = os.read(process.stdout.fileno(), 8192)
                if not chunk:
                    break
                sys.stdout.buffer.write(chunk)
                sys.stdout.buffer.flush()
                record_build_output(chunk)
                output.extend(chunk)
                current_output_bytes += len(chunk)
                if len(output) > tail_limit:
                    del output[:-tail_limit]
                    truncated = True
            remaining = None if deadline is None else deadline - time.monotonic()
            exit_code = wait_for_build_process(process, remaining)
        except BaseException:
            stop_build_process(process)
            raise
    log_path.write_bytes((marker if truncated else b"") + output)
    if exit_code != 0:
        current_output = output[max(0, len(output) - current_output_bytes):]
        raise subprocess.CalledProcessError(exit_code, command, output=bytes(current_output))


def stage_log_report(workspace, phase_trace):
    """Keep each phase's preview and host-recorded container identity addressable."""
    outputs = {}
    images = {}
    for phase in phase_trace:
        stage = phase.partition(":")[0]
        path = workspace / f"{stage}.log"
        if path.is_file():
            output = path.read_bytes().decode("utf-8", errors="replace")
            if output:
                outputs[stage] = output
        if step := re.fullmatch(r"custom-stage-([1-9]|1[0-2])", stage):
            evidence = workspace / f"stage-{step.group(1)}-image-evidence"
        elif stage == "build-spk":
            evidence = workspace / "image-evidence"
        else:
            continue
        image = read_image_evidence(evidence)
        if image.get("actualImagePlatform"):
            images[stage] = image
    if not outputs and not images:
        return None

    def encode(entries):
        return json.dumps(entries, ensure_ascii=False, separators=(",", ":")).encode()

    report = {"phaseOutputs": outputs, "phaseImages": images} if images else outputs
    encoded = encode(report)
    if len(encoded) > BUILD_LOG_LIMIT:
        overhead = len(encode({"phaseOutputs": {}, "phaseImages": images})) if images else 0
        limit = (BUILD_LOG_LIMIT - overhead - 128 * len(outputs)) // len(outputs)
        for stage, output in outputs.items():
            if len(encode(output)) <= limit:
                continue
            start, end = 0, len(output)
            while start < end:
                offset = (start + end + 1) // 2
                if len(encode(TRUNCATED_LOG + output[-offset:])) <= limit:
                    start = offset
                else:
                    end = offset - 1
            outputs[stage] = TRUNCATED_LOG + output[len(output) - start:]
        encoded = encode(report)
    path = workspace / ("build-stage-report.json" if images else "build-stage-logs.json")
    path.write_bytes(encoded)
    return path


def read_source_icon(workspace, commit, path, environment):
    git = ["git", "-C", str(workspace), "--literal-pathspecs"]
    source = environment.get("SPK_WORKER_VERIFIED_TREE", commit)
    entry = subprocess.check_output(
        [*git, "ls-tree", "-z", source, "--", path], env=environment, timeout=10,
    )
    header, separator, _ = entry.partition(b"\t")
    if not separator or not re.fullmatch(rb"100(?:644|755) blob [a-f0-9]{40}", header):
        raise ValueError("The selected icon must be a regular file in the source commit")
    blob = header.rsplit(b" ", 1)[1].decode("ascii")
    size = int(subprocess.check_output(
        [*git, "cat-file", "-s", blob], env=environment, timeout=10,
    ))
    if not 0 < size <= MAX_ICON_BYTES:
        raise ValueError("The source icon exceeds 256 KiB or is empty")
    return subprocess.check_output(
        [*git, "cat-file", "blob", blob], env=environment, timeout=10,
    )


def write_package_icons(icon, workspace, commit, environment, metadata):
    """Produce both DSM icon sizes from an approved upload or a fixed Git blob."""
    if icon.startswith("base64:"):
        encoded = icon.removeprefix("base64:")
        if len(encoded) > (MAX_ICON_BYTES + 2) // 3 * 4:
            raise ValueError("The uploaded icon exceeds 256 KiB")
        image_bytes = base64.b64decode(encoded, validate=True)
    else:
        image_bytes = read_source_icon(workspace, commit, icon, environment)
    write_package_icon_variants(image_bytes, metadata)


def write_payload_icons(payload, icon_path, metadata):
    """Render a completed build output into both DSM icon sizes."""
    relative = Path(icon_path)
    if relative.is_absolute() or ".." in relative.parts:
        raise ValueError("The package icon path leaves the build output")
    root = payload.resolve()
    source = (root / relative).resolve(strict=True)
    if not source.is_relative_to(root) or not source.is_file():
        raise ValueError("The package icon must be a file inside the build output")
    with source.open("rb") as stream:
        write_package_icon_variants(stream.read(MAX_ICON_BYTES + 1), metadata)


def write_package_icon_variants(image_bytes, metadata):
    """Render validated PNG or JPEG bytes at the sizes required by DSM."""
    from PIL import Image, ImageOps

    if not 0 < len(image_bytes) <= MAX_ICON_BYTES:
        raise ValueError("The icon exceeds 256 KiB or is empty")
    try:
        source_image = Image.open(io.BytesIO(image_bytes), formats=["PNG", "JPEG"])
    except Image.DecompressionBombError as error:
        raise ValueError("The icon exceeds 2048 pixels") from error
    with source_image as source:
        if max(source.size) > MAX_ICON_EDGE:
            raise ValueError("The icon exceeds 2048 pixels")
        rgba = ImageOps.exif_transpose(source).convert("RGBA")
        for filename, side in PACKAGE_ICONS:
            resized = ImageOps.contain(rgba, (side, side), Image.Resampling.LANCZOS)
            canvas = Image.new("RGBA", (side, side))
            canvas.paste(resized, ((side - resized.width) // 2, (side - resized.height) // 2))
            destination = metadata / filename
            canvas.save(destination, "PNG", optimize=True)
            if destination.stat().st_size > MAX_ICON_BYTES:
                canvas.quantize(method=Image.Quantize.FASTOCTREE).save(destination, "PNG", optimize=True)


def validate_spk(artifact, metadata=None, native=False):
    """Check the assembled archive and its payload without extracting or executing files."""
    with tarfile.open(artifact, "r:") as package:
        required = ["INFO", "package.tgz"]
        if metadata is not None:
            required.append("scripts/start-stop-status")
            required.extend(
                path.relative_to(metadata).as_posix()
                for path in sorted((metadata / "scripts").iterdir())
                if path.name != "start-stop-status"
            )
        entries_by_name = {}
        for name in required:
            entries = [entry for entry in package.getmembers()
                       if posixpath.normpath(entry.name) == name]
            if len(entries) != 1 or not entries[0].isfile() or entries[0].size == 0:
                raise ValueError(f"Invalid SPK entry: {name}")
            entries_by_name[name] = entries[0]
        if metadata is not None:
            validate_managed_metadata(package, entries_by_name, metadata)
        if native:
            info = entries_by_name["INFO"]
            if info.size > 65536:
                raise ValueError("Invalid SPK entry: INFO")
            require_native_dependencies(package.extractfile(info).read().decode("utf-8"))
            validate_native_configuration(package)
        with package.extractfile(entries_by_name["package.tgz"]) as compressed:
            if compressed.peek(6).startswith(b"\xfd7zXZ\x00"):
                decoded = lzma.LZMAFile(compressed)
            else:
                decoded = gzip.GzipFile(fileobj=compressed)
            with decoded, tarfile.open(fileobj=decoded, mode="r|") as payload:
                contains_file = False
                for entry in payload:
                    contains_file |= entry.isfile()
                if not contains_file:
                    raise ValueError("SPK payload contains no regular application files")
                while decoded.read(65536):
                    pass  # Check compression integrity after reaching the tar end marker.


def require_native_dependencies(info):
    if re.search(r"(?im)^[ \t]*install_dep_packages[ \t]*=[^\r\n]*\b(?:Docker|ContainerManager)\b", info):
        raise ValueError("A native SPK cannot depend on Docker or Container Manager")


def validate_native_configuration(package):
    configurations = {}
    for entry in package.getmembers():
        name = posixpath.normpath(entry.name)
        if name not in ("conf/resource", "conf/PKG_DEPS"):
            continue
        if name in configurations or not entry.isfile() or entry.size > 65536:
            raise ValueError(f"Invalid DSM configuration: {name}")
        configurations[name] = entry
    resource = configurations.get("conf/resource")
    if resource is not None:
        declaration = json.load(package.extractfile(resource))
        if not isinstance(declaration, dict):
            raise ValueError("Invalid DSM resource declaration")
        if "docker-project" in declaration:
            raise ValueError("A native SPK cannot declare a Docker project")
    dependencies = configurations.get("conf/PKG_DEPS")
    if dependencies is not None:
        content = package.extractfile(dependencies).read().decode("utf-8-sig")
        if re.search(r"(?im)^[ \t]*\[[ \t]*(?:Docker|ContainerManager)[ \t]*\]", content):
            raise ValueError("A native SPK cannot declare Docker or Container Manager in conf/PKG_DEPS")


def validate_managed_metadata(package, entries, metadata):
    """Verify that platform-managed entries match the approved revision."""
    if package.extractfile(entries["INFO"]).read() != (metadata / "INFO").read_bytes():
        raise ValueError("SPK INFO differs from the approved package metadata")
    for directory in ("conf", "WIZARD_UIFILES"):
        for path in sorted((metadata / directory).glob("*")):
            entry = package.getmember(path.relative_to(metadata).as_posix())
            if not entry.isfile() or package.extractfile(entry).read() != path.read_bytes():
                raise ValueError(f"SPK {directory} entry differs from the packaging input: {path.name}")
    for name, _ in PACKAGE_ICONS:
        icon = metadata / name
        if icon.is_file() and package.extractfile(name).read() != icon.read_bytes():
            raise ValueError("SPK icon differs from the approved icon")
    for name, entry in entries.items():
        if not name.startswith("scripts/"):
            continue
        approved = (metadata / name).read_bytes()
        if (not entry.mode & 0o111 or entry.size != len(approved)
                or package.extractfile(entry).read() != approved):
            raise ValueError(f"SPK script differs from the approved executable: {name}")


def configure_compose_project(payload, metadata, artifact_path):
    """Let DSM's Container Manager resource worker own the Compose lifecycle."""
    info = (metadata / "INFO").read_text(encoding="utf-8")
    names = re.findall(r"""(?m)^[ \t]*package[ \t]*=[ \t]*(["'])([A-Za-z0-9_.-]{1,128})\1[ \t]*$""", info)
    if len(names) != 1:
        raise ValueError("Compose requires a single valid package identifier")
    project_id = hashlib.sha256(names[0][1].lower().encode()).hexdigest()[:24]
    compose = payload / Path(artifact_path).name
    if compose.is_symlink() or not compose.is_file():
        raise ValueError("The Compose payload must contain its regular application file")
    project = payload / "compose"
    project.mkdir()
    compose.rename(project / "compose.yaml")
    config = metadata / "conf"
    config.mkdir()
    resource = {
        "docker-project": {
            "projects": [{
                "name": f"sspks-{project_id}",
                "path": "compose",
                "build_params": {"build": False},
            }],
        },
    }
    (config / "resource").write_text(json.dumps(resource) + "\n", encoding="utf-8")


def set_build_timeout(environment, deadline):
    remaining = int(deadline - time.monotonic())
    if remaining < 1:
        raise ValueError("The pipeline exceeded its container build time budget")
    environment["SPK_WORKER_BUILD_SECONDS"] = str(remaining)


def check_pipeline_images(images, environment, workspace, log_stage):
    """Reject a missing stage image before any pipeline command runs."""
    for image in dict.fromkeys(images):
        try:
            inspected = inspect_cached_image(image, environment=environment, timeout=10)
        except subprocess.TimeoutExpired:
            reason = "Docker image inspection timed out"
        else:
            if inspected and inspected[2] == "linux/amd64" and (
                    not image.startswith("sha256:") or inspected[1] == image):
                continue
            reason = "the pinned linux/amd64 image configuration could not be verified locally"
        log_stage("check-image")
        diagnostic = f"Pinned image {image}: {reason}.\n"
        (workspace / "check-image.log").write_text(diagnostic, encoding="utf-8")
        record_build_output(diagnostic.encode())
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
        return "custom", {
            "SPK_WORKER_STAGE_COMMAND": str(script),
            "SPK_WORKER_STAGE_EXECUTOR": self.interpreter,
        }


STEP_EXECUTORS: dict[str, StepExecutor] = {
    "shell": ScriptStepExecutor("shell"),
    "buildkit-shell": ScriptStepExecutor("buildkit-shell"),
    TEST_STEP_EXECUTOR: ScriptStepExecutor("shell"),
    "python-script": ScriptStepExecutor("python"),
    **{template: TemplateStepExecutor(template) for template in ("maven", "npm", "pnpm", "python", "compose")},
}


def stage_dependency_directory(workspace, index, digest, environment, deadline):
    if not re.fullmatch(r"[a-f0-9]{64}", digest):
        raise DependencyArchiveError("Invalid dependency archive SHA-256.")
    sources = []
    if managed := environment.get("SPK_BUILD_DEPENDENCY_ARCHIVES"):
        sources.append(Path(managed).resolve() / f"{digest}.tar.gz")
    if configured := environment.get("SPK_WORKER_DEPENDENCY_ROOT"):
        root = Path(configured).resolve()
        archives = (root / "archives").resolve()
        if not archives.is_relative_to(root):
            raise DependencyArchiveError("Dependency archives must be inside the configured cache.")
        sources.append(archives / f"{digest}.tar.gz")
    if not sources:
        raise DependencyArchiveError("Worker dependency cache is not configured.")
    destination = workspace / f"stage-{index}-dependencies"
    limit = shutil.disk_usage(workspace).free - minimum_workspace_bytes()
    checksum = hashlib.sha256()
    copied = 0
    for source_path in sources:
        try:
            descriptor = os.open(source_path, os.O_RDONLY | os.O_NOFOLLOW | os.O_NONBLOCK)
            break
        except FileNotFoundError:
            continue
        except OSError as error:
            raise DependencyArchiveError("The pinned dependency archive cannot be opened.") from error
    else:
        raise DependencyArchiveError("The pinned dependency archive is missing.")

    def require_budget():
        require_active_attempt()
        if time.monotonic() >= deadline:
            raise DependencyArchiveError("The dependency archive exceeded the build deadline.")

    try:
        with os.fdopen(descriptor, "rb") as source, tempfile.TemporaryFile(dir=workspace) as snapshot:
            source_stat = os.fstat(source.fileno())
            if not stat.S_ISREG(source_stat.st_mode):
                raise DependencyArchiveError("The pinned dependency archive must be a regular file.")
            if source_stat.st_size > limit:
                raise DependencyArchiveError("Insufficient space to verify the dependency archive.")
            while block := source.read(1024 * 1024):
                require_budget()
                copied += len(block)
                if copied > limit:
                    raise DependencyArchiveError("Insufficient space to verify the dependency archive.")
                checksum.update(block)
                snapshot.write(block)
            if checksum.hexdigest() != digest:
                raise DependencyArchiveError("Dependency archive SHA-256 mismatch.")
            snapshot.seek(0)
            destination.mkdir()
            remaining = shutil.disk_usage(workspace).free - minimum_workspace_bytes()
            block_size = os.statvfs(workspace).f_frsize

            def bounded_data(member, path):
                nonlocal remaining
                require_budget()
                entry = tarfile.data_filter(member, path)
                remaining -= ((max(1, entry.size) + block_size - 1) // block_size) * block_size
                if remaining < 0:
                    raise DependencyArchiveError("Insufficient space to extract the dependency archive.")
                return entry

            with tarfile.open(fileobj=snapshot, mode="r:gz") as archive:
                archive.extractall(destination, filter=bounded_data)
    except (OSError, EOFError, tarfile.TarError, zlib.error) as error:
        raise DependencyArchiveError("The pinned dependency archive could not be read or extracted.") from error
    return destination


def dependency_log(log_path, message):
    output = (message + "\n").encode()
    with log_path.open("ab") as log:
        log.write(output)
    record_build_output(output)


def execute_step(executor, step, workspace, commit, metadata, environment,
                 lock_fd, log_stage, deadline, index, inputs):
    log_stage(f"custom-stage-{index}")
    log_path = workspace / f"custom-stage-{index}.log"
    template, options = executor.prepare(step, workspace, index)
    stage_environment = {**environment, **options}
    if dependency := step.get("dependencyArchiveSha256"):
        try:
            directory = stage_dependency_directory(workspace, index, dependency, environment, deadline)
        except DependencyArchiveError as error:
            dependency_log(log_path, str(error))
            raise
        stage_environment["SPK_WORKER_STAGE_DEPENDENCIES"] = str(directory)
        dependency_log(log_path, f"Verified dependency archive SHA-256 {dependency}.")
    test_only = step.get("executor") == TEST_STEP_EXECUTOR
    stage_environment["SPK_WORKER_PAYLOAD_ONLY"] = "1"
    if test_only:
        stage_environment["SPK_WORKER_TEST_ONLY"] = "1"
    stage_environment["SPK_WORKER_IMAGE_EVIDENCE"] = str(workspace / f"stage-{index}-image-evidence")
    if len(inputs) == 1:
        stage_environment["SPK_WORKER_STAGE_INPUT"] = str(next(iter(inputs.values())))
    archive_path = workspace / f"stage-{index}.tar"
    mounts = [argument for key, path in inputs.items() for argument in (key, str(path))]
    set_build_timeout(stage_environment, deadline)
    run_build_command(
        [str(INSTALL_DIR / "build-spk.sh"), str(workspace), commit, step["image"], str(archive_path),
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
    return output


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


class WorkerApiError(RuntimeError):
    """A completed HTTP response that rejected a worker operation."""

    def __init__(self, status, error_code):
        super().__init__(f"Worker API returned HTTP {status} ({error_code or 'no code'})")
        self.status = status
        self.error_code = error_code

    def rejects_artifact(self):
        """Identify responses that confirm the artifact was rejected."""
        return self.status == 413 or (self.status, self.error_code) in {
            (400, "0010001"),
            (400, "0040020"),
            (400, "0040027"),
            (400, "0040050"),
            (400, "0040051"),
            (409, "0010002"),
            (409, "0010015"),
            (409, "0010021"),
        }


def worker_api():
    """Resolve the registered worker and its loopback or HTTPS API origin."""
    name = os.environ.get("SPK_WORKER_NAME", "spk-worker")
    if not re.fullmatch(r"[a-z][a-z0-9-]{0,31}", name):
        raise ValueError("Invalid SPK_WORKER_NAME")
    origin = os.environ.get("SPK_WORKER_API_URL")
    if origin:
        url = urlsplit(origin)
        if (name == "spk-worker" or url.scheme != "https" or not url.hostname
                or not re.fullmatch(r"[A-Za-z0-9.\[\]:-]+", url.netloc)
                or url.port == 0 or url.path not in ("", "/") or url.query or url.fragment):
            raise ValueError("SPK_WORKER_API_URL requires an HTTPS origin and a registered worker name")
        return name, f"https://{url.netloc}"
    port = os.environ.get("SPK_WORKER_API_PORT", "8090")
    if not re.fullmatch(r"[0-9]{1,5}", port) or not 1 <= int(port) <= 65535:
        raise ValueError("SPK_WORKER_API_PORT must be a TCP port from 1 to 65535")
    return name, f"http://127.0.0.1:{int(port)}"


def request(password, route, fields=(), timeout=90):
    """Call the worker API without exposing credentials in process arguments."""
    name, origin = worker_api()
    command = [
        "curl",
        "--disable",
        "--write-out",
        "\n%{http_code}",
        "--silent",
        "--show-error",
        "--max-time",
        str(timeout),
        "--config",
        "-",
        "--noproxy",
        "*",
        "--request",
        "POST",
        f"{origin}/api/worker/builds{route}",
    ]
    for field in fields:
        command.extend(("--form", field))
    response = subprocess.run(
        command,
        input=f'user = "{name}:{password}"\n',
        capture_output=True,
        text=True,
        check=True,
    )
    body, _, status_text = response.stdout.rpartition("\n")
    status = int(status_text)
    try:
        result = json.loads(body)
    except json.JSONDecodeError:
        if 200 <= status < 300:
            raise
        result = {}
    if not 200 <= status < 300 or result.get("code") != "0":
        raise WorkerApiError(status, result.get("errorCode"))
    return result["data"]


MAX_SCRIPT_FILE_BYTES = 8 * 1024 * 1024
MAX_SCRIPT_VALUES_BYTES = 64 * 1024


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


def fetch_script_input(password, task_id, lease, name):
    result = request(password, f"/{task_id}/script-input", [f"leaseId={lease}", f"name={name}"])
    payload = base64.b64decode(result["bytes"], validate=True)
    if hashlib.sha256(payload).hexdigest() != result["sha256"]:
        raise ValueError("Script input checksum mismatch")
    return payload


def fetch_public_git(command, environment, lock_fd, log_path, timeout=GIT_FETCH_TIMEOUT, max_attempts=SOURCE_FETCH_ATTEMPTS):
    """Retry interrupted public HTTPS transfers within one source-stage deadline."""
    deadline = time.monotonic() + timeout
    for attempt in range(max_attempts):
        try:
            run_build_command(command, environment, lock_fd, log_path, timeout=deadline - time.monotonic())
            return
        except subprocess.CalledProcessError as error:
            if (attempt + 1 == max_attempts or time.monotonic() >= deadline
                    or not GIT_TRANSIENT_ERROR.search(error.output or b"")):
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
    connection = http.client.HTTPSConnection(host, timeout=min(source_time_remaining(deadline), 15))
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

    subprocess.run(["git", "init", "--quiet", str(workspace)], env=environment, check=True)
    fetch_environment = environment.copy()
    proxy = os.environ.get("SPK_GIT_HTTPS_PROXY") if protocol == "https" else None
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
    fallback = policy.get("archiveFallback", True) and not require_git_checkout
    if protocol == "https":
        fetch_command[1:1] = ["-c", "http.lowSpeedLimit=1", "-c", f"http.lowSpeedTime={low_speed}"]
    if access is None and not proxy and protocol == "https":
        dependency_log(workspace / "fetch-source.log",
                       f"Git HTTPS: timeout {timeout}s, low-speed window {low_speed}s, "
                       f"up to {attempts} attempts, official archive fallback {fallback}.")
        fetch_environment["LC_ALL"] = "C"
        try:
            fetch_public_git(fetch_command, fetch_environment, lock_fd, workspace / "fetch-source.log", timeout, attempts)
        except (subprocess.TimeoutExpired, subprocess.CalledProcessError) as error:
            github = GITHUB_REPOSITORY.fullmatch(repository)
            if (not fallback or not github or ca_file or not hasattr(tarfile, "data_filter")
                    or (isinstance(error, subprocess.CalledProcessError)
                        and not GIT_TRANSIENT_ERROR.search(error.output or b""))):
                raise
            owner, repo = github.groups()
            dependency_log(workspace / "fetch-source.log", "Trying the official GitHub source archive.")
            prepare_github_source(owner, repo.removesuffix(".git"), commit, workspace, environment, lock_fd, archive_timeout)
    elif access is None and not proxy:
        run_build_command(fetch_command, fetch_environment, lock_fd, workspace / "fetch-source.log",
                          timeout=LOCAL_SOURCE_TIMEOUT)
    else:
        # Authenticated remotes and proxies may return credential-bearing error text.
        with subprocess.Popen(fetch_command, env=fetch_environment, start_new_session=True,
                              stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL) as fetch:
            try:
                exit_code = wait_for_build_process(fetch, timeout=timeout)
            except BaseException:
                stop_build_process(fetch)
                raise
            if exit_code != 0:
                raise subprocess.CalledProcessError(exit_code, fetch_command)


def build(task, workspace, log_stage, lock_fd, pipeline=None, package_version=None, access=None,
          package_icon=None, *, native_package_required=False, script=None, source_archive=None,
          application_only=False, application_archive=None):
    """Run the fixed build recipe or script within the Worker container."""
    environment = {
        "PATH": os.environ["PATH"],
        "HOME": os.environ["HOME"],
        "TMPDIR": str(workspace),
        "GIT_CONFIG_NOSYSTEM": "1",
        "GIT_CONFIG_GLOBAL": "/dev/null",
        "GIT_TERMINAL_PROMPT": "0",
    }
    attempt_deadline = time.monotonic() + 18 * 60
    commit = task["commitSha"]
    environment["SPK_WORKER_SOURCE_REF"] = task.get("refName") or ""
    environment.update(
        (name, os.environ[name])
        for name in ("DOCKER_HOST", "XDG_RUNTIME_DIR", "SPK_WORKER_DEPENDENCY_ROOT",
                     "SPK_BUILD_DEPENDENCY_ARCHIVES", "SPK_BUILDKIT_IMAGE", "SPK_BUILDKIT_NETWORK",
                     "SPK_BUILDKIT_PROXY", "SPK_BUILDKIT_MEMORY_GIB", "SPK_BUILDKIT_CONFIG")
        if name in os.environ
    )
    if application_archive is not None:
        if pipeline is None or pipeline["id"] != task["pipelineRevisionId"]:
            raise ValueError("Packaging revision does not match the claimed task")
        deadline = time.monotonic() + 900
        log_stage("prepare-archive")
        payload = stage_dependency_directory(workspace, "application", application_archive, environment, deadline)
        metadata = prepare_package_metadata(workspace, pipeline, package_version)
        if task.get("source") == "WORKSPACE" and pipeline["template"] == "package":
            payload = local_application_payload(payload, metadata)
        if package_icon:
            if package_icon.startswith("payload:"):
                log_stage("render-icon")
                write_payload_icons(payload, package_icon.removeprefix("payload:"), metadata)
            else:
                log_stage("prepare-icon")
                if not package_icon.startswith("base64:"):
                    fetch_pinned_source(task, workspace, environment, lock_fd, access)
                write_package_icons(package_icon, workspace, commit, environment, metadata)
        log_stage("assemble-spk")
        artifact = workspace / "package.spk"
        assemble_spk(payload, pipeline, metadata, artifact, log_stage, environment, lock_fd)
        return artifact, None
    if task.get("source") == "WORKSPACE":
        if (task["repository"] or commit != "0" * 40 or source_archive is not None
                or (script is None and (pipeline is None or pipeline.get("schemaVersion", 1) < STEP_PIPELINE_SCHEMA_VERSION))
                or (script is not None and pipeline is not None)):
            raise ValueError("Invalid independent workspace task")
        environment["SPK_WORKER_EMPTY_SOURCE"] = "1"
        if pipeline is not None:
            environment["SPK_WORKER_WORKSPACE_PIPELINE"] = "1"
    elif source_archive is not None:
        if access is not None:
            raise ValueError("A prepared public archive cannot replace an authenticated checkout")
        restore_source_archive(task, source_archive, workspace, environment, lock_fd)
    else:
        require_git_checkout = pipeline is not None and pipeline.get("schemaVersion") == BUILDKIT_SCHEMA_VERSION
        fetch_pinned_source(task, workspace, environment, lock_fd, access, require_git_checkout=require_git_checkout)
    environment["SPK_WORKER_CONTAINER_SCOPE"] = workspace.parent.name.removeprefix("sspks-worker-")
    environment["SPK_WORKER_IMAGE_EVIDENCE"] = str(workspace / "image-evidence")
    deadline = min(time.monotonic() + 900, attempt_deadline)
    if script is not None:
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
        str(INSTALL_DIR / "build-spk.sh"), str(workspace), commit, task["image"], str(build_output),
    ]
    if pipeline is not None:
        schema_version = pipeline.get("schemaVersion", 1)
        stages = pipeline.get("stages") or []
        executors = {stage.get("executor", "shell") for stage in stages}
        step_pipeline = schema_version in (
            STEP_PIPELINE_SCHEMA_VERSION, PIPELINE_SCHEMA_VERSION, TEST_PIPELINE_SCHEMA_VERSION,
            DEPENDENCY_ARCHIVE_SCHEMA_VERSION, NODE_SCRIPT_SCHEMA_VERSION, PAYLOAD_ICON_SCHEMA_VERSION, BUILDKIT_SCHEMA_VERSION,
        )
        payload_icon = package_icon is not None and package_icon.startswith("payload:")
        if ("buildkit-shell" in executors) != (schema_version == BUILDKIT_SCHEMA_VERSION):
            raise ValueError("BuildKit steps require pipeline schema version 14")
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
            metadata = workspace / "dsm-metadata"
            metadata.mkdir()
        else:
            metadata = prepare_package_metadata(workspace, pipeline, package_version)
            if package_icon and not payload_icon:
                log_stage("prepare-icon")
                write_package_icons(package_icon, workspace, commit, environment, metadata)
        if stages:
            check_pipeline_images([stage["image"] for stage in stages] + [task["image"]],
                                  environment, workspace, log_stage)
        if step_pipeline:
            selected = next((stage for stage in stages if stage["stepKey"] == pipeline["packageStep"]), None)
            if (selected is None or selected["image"] != pipeline["image"]
                    or selected["executor"] != pipeline["template"] or selected["executor"] == TEST_STEP_EXECUTOR):
                raise ValueError("Packaging step does not match the claimed task")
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
                return archive_path, None
            if payload_icon:
                log_stage("render-icon")
                write_payload_icons(payload, package_icon.removeprefix("payload:"), metadata)
            log_stage("assemble-spk")
            assemble_spk(payload, pipeline, metadata, artifact, log_stage, environment, lock_fd)
            return artifact, None
        command.extend(("", pipeline["template"], pipeline["workDirectory"],
                        pipeline["artifactPath"], str(metadata)))
        environment["SPK_WORKER_PAYLOAD_ONLY"] = "1"
        run_custom_stages(stages, workspace, commit, metadata, environment, lock_fd, log_stage, deadline)
    else:
        if task.get("pipelineRevisionId"):
            raise ValueError("Missing pipeline revision for the claimed task")
        command.append(str(recipe_digest))
    log_stage("build-spk")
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
        return artifact, None
    log_stage("validate-spk")
    validate_spk(artifact, native=native_package_required)
    log_stage("read-recipe-digest")
    return artifact, recipe_digest.read_text().strip()


def prepare_package_metadata(workspace, pipeline, package_version):
    metadata = workspace / "dsm-metadata"
    scripts = metadata / "scripts"
    scripts.mkdir(parents=True)
    info = pipeline["packageInfo"]
    if pipeline["template"] != "compose":
        require_native_dependencies(info)
    if package_version is not None:
        if not re.fullmatch(r"[0-9]+(?:[._-][0-9]+)+", package_version):
            raise ValueError("Invalid SPK version in build task")
        info, count = re.subn(r"(?m)^[ \t]*version[ \t]*=.*$", f'version="{package_version}"', info)
        if count != 1:
            raise ValueError("The approved INFO must define exactly one version")
    (metadata / "INFO").write_text(info, encoding="utf-8")
    for field, filename in (("serviceScript", "start-stop-status"), ("preUpgrade", "preupgrade"),
                            ("postUpgrade", "postupgrade")):
        if pipeline.get(field):
            hook = scripts / filename
            hook.write_text(pipeline[field], encoding="utf-8")
            hook.chmod(0o755)
    return metadata


def local_application_payload(archive, metadata):
    """Read the optional DSM layout supplied with an uploaded application."""
    manifest = archive / "sspks-application.json"
    if not manifest.exists() and not manifest.is_symlink():
        return archive
    if manifest.is_symlink() or not manifest.is_file() or manifest.stat().st_size > 4096:
        raise ValueError("Invalid local application manifest")
    declared = json.loads(manifest.read_text(encoding="utf-8"))
    info = (metadata / "INFO").read_text(encoding="utf-8")
    fields = {
        field: value for field, _, value in re.findall(
            r"""(?m)^[ \t]*(package|version)[ \t]*=[ \t]*(["'])([^"'\r\n]+)\2[ \t]*$""", info,
        )
    }
    if fields.keys() != {"package", "version"}:
        raise ValueError("The approved package must define a package ID and version")
    expected = {
        "schemaVersion": 1,
        "packageId": fields["package"],
        "version": fields["version"],
    }
    if declared != expected:
        raise ValueError("Local application manifest must match the approved package ID and run version")
    payload = archive / "payload"
    if payload.is_symlink() or not payload.is_dir():
        raise ValueError("The local application must contain a payload directory")
    dsm = archive / "dsm"
    if not dsm.exists() and not dsm.is_symlink():
        return payload
    if dsm.is_symlink() or not dsm.is_dir():
        raise ValueError("Invalid DSM metadata directory")
    file_limit = 1024 * 1024
    for item in dsm.iterdir():
        if item.name in ("scripts", "conf", "WIZARD_UIFILES"):
            if item.is_symlink() or not item.is_dir():
                raise ValueError(f"Invalid DSM metadata directory: {item.name}")
            target_directory = metadata / item.name
            target_directory.mkdir(exist_ok=True)
            for entry in item.iterdir():
                if (entry.is_symlink() or not entry.is_file()
                        or entry.stat().st_size > file_limit):
                    raise ValueError(f"Invalid DSM metadata file: {entry.name}")
                shutil.copy2(entry, target_directory / entry.name)
        elif item.name in dict(PACKAGE_ICONS):
            if item.is_symlink() or not item.is_file() or item.stat().st_size > MAX_ICON_BYTES:
                raise ValueError(f"Invalid DSM icon: {item.name}")
            shutil.copy2(item, metadata / item.name)
        else:
            raise ValueError(f"Unsupported DSM metadata entry: {item.name}")
    return payload


def assemble_spk(payload, pipeline, metadata, artifact, log_stage, environment, lock_fd):
    if pipeline["template"] == "compose":
        configure_compose_project(payload, metadata, pipeline["artifactPath"])
    run_build_command(
        [sys.executable, str(INSTALL_DIR / "package-spk.py"), str(payload), str(metadata), str(artifact)],
        environment, lock_fd, artifact.parent / "assemble-spk.log",
    )
    log_stage("validate-spk")
    validate_spk(artifact, metadata, pipeline["template"] != "compose")


class PreflightFailure(RuntimeError):
    def __init__(self, state, message, **measurements):
        super().__init__(message)
        self.check = {"state": state, **measurements}


def report_http_preflight(password, check):
    fields = [f"{key}={value}" for key, value in check.items() if value is not None]
    try:
        request(password, "/preflight", fields, timeout=3)
    except WorkerApiError as error:
        if error.status not in (403, 404):
            print(f"Build preflight report rejected (HTTP {error.status})", flush=True)
    except (OSError, ValueError, subprocess.SubprocessError):
        print("Build preflight report could not reach the platform", flush=True)


def report_local_preflight(exchange, check):
    with suppress(OSError):
        temporary = exchange / ".preflight"
        temporary.write_text(json.dumps(check), encoding="utf-8")
        temporary.replace(exchange / "preflight.json")


def check_build_environment():
    """Keep tasks queued when the worker cannot start a build."""
    if os.geteuid() == 0:
        raise PreflightFailure("ROOT_ACCOUNT", "Run the build worker under its dedicated non-root account")
    if not os.access(INSTALL_DIR / "build-spk.sh", os.X_OK):
        raise PreflightFailure("BUILD_TOOLS_UNAVAILABLE", "The build script is missing or not executable")
    cache_root = os.environ.get("SPK_WORKER_DEPENDENCY_ROOT")
    if cache_root and not Path(cache_root).is_dir():
        raise PreflightFailure("DEPENDENCY_CACHE_UNAVAILABLE", "The configured dependency cache root is missing; no build task was claimed")
    try:
        subprocess.run(
            ["docker", "version", "--format", "{{.Server.Version}}"],
            stdout=subprocess.DEVNULL,
            timeout=10,
            check=True,
        )
    except (OSError, subprocess.SubprocessError) as error:
        raise PreflightFailure("DOCKER_UNAVAILABLE", "Docker is unavailable; no build task was claimed") from error


def worker_state():
    """Use a private state directory and stable ownership label for this worker."""
    base = Path(tempfile.gettempdir()).resolve()
    identity = f"{os.uname().nodename}\n{os.getuid()}\n{INSTALL_DIR}\n{base}"
    scope = hashlib.sha256(identity.encode()).hexdigest()[:24]
    state = base / f"sspks-worker-{scope}"
    state.mkdir(mode=0o700, exist_ok=True)
    metadata = state.lstat()
    if not stat.S_ISDIR(metadata.st_mode) or metadata.st_uid != os.getuid() or metadata.st_mode & 0o077:
        raise PreflightFailure("WORKSPACE_UNAVAILABLE", "Worker state must be a private directory owned by the worker")
    return state, scope


def remove_scoped_containers(scope):
    """Remove containers belonging to this worker workspace."""
    found = subprocess.run(
        ["docker", "ps", "--all", "--quiet", "--no-trunc",
         "--filter", f"label={CONTAINER_SCOPE_LABEL}={scope}"],
        capture_output=True, text=True, timeout=10, check=True,
    )
    containers = found.stdout.split()
    if any(not re.fullmatch(r"[0-9a-f]{64}", item) for item in containers):
        raise RuntimeError("Docker returned an invalid container identifier")
    for container in containers:
        subprocess.run(["docker", "rm", "-fv", container],
                       stdout=subprocess.DEVNULL, timeout=15, check=True)


def remove_interrupted_work(state, scope):
    """Remove containers and workspaces left by an earlier process in this scope."""
    remove_scoped_containers(scope)
    for workspace in state.glob("attempt-*"):
        if workspace.is_dir() and not workspace.is_symlink():
            shutil.rmtree(workspace)


def minimum_workspace_bytes():
    configured = os.environ.get("SPK_WORKER_MIN_FREE_BYTES", str(2 * 1024**3))
    if not re.fullmatch(r"[0-9]{1,19}", configured) or not 1 <= int(configured) <= 2**63 - 1:
        raise ValueError("SPK_WORKER_MIN_FREE_BYTES must be a positive byte count")
    return int(configured)


def check_workspace_capacity(state):
    """Keep queued work available when the worker disk is too full."""
    try:
        minimum = minimum_workspace_bytes()
    except ValueError as error:
        raise PreflightFailure("INVALID_CONFIGURATION", str(error)) from error
    free = shutil.disk_usage(state).free
    if free < minimum:
        raise PreflightFailure("DISK_LOW", "Insufficient free space in the worker workspace; no build task was claimed",
                               freeBytes=free, minimumFreeBytes=minimum)
    return free, minimum


def available_memory_bytes():
    content = Path("/proc/meminfo").read_text(encoding="ascii")
    available = re.search(r"(?m)^MemAvailable:[ \t]+([0-9]+)[ \t]+kB$", content)
    if available is None:
        raise ValueError("MemAvailable is missing")
    return int(available.group(1)) * 1024


def check_memory_capacity():
    """Apply the optional Linux host memory reserve before claiming work."""
    configured = os.environ.get("SPK_WORKER_MIN_AVAILABLE_MEMORY_BYTES", "0")
    if not re.fullmatch(r"[0-9]{1,19}", configured) or int(configured) > 2**63 - 1:
        raise PreflightFailure("INVALID_CONFIGURATION", "SPK_WORKER_MIN_AVAILABLE_MEMORY_BYTES must be a nonnegative byte count")
    minimum = int(configured)
    if minimum == 0:
        return {}
    try:
        available = available_memory_bytes()
    except (OSError, ValueError) as error:
        raise PreflightFailure("MEMORY_UNAVAILABLE", "Available host memory is unknown; no build task was claimed") from error
    measurements = {"availableMemoryBytes": available, "minimumAvailableMemoryBytes": minimum}
    if available < minimum:
        raise PreflightFailure("MEMORY_LOW", "Insufficient available host memory; no build task was claimed", **measurements)
    return measurements


def in_worker_workspace(run, report):
    """Prepare and lock a private workspace before accepting a build."""
    try:
        state, scope = worker_state()
        lock = os.open(state / "worker.lock", os.O_RDWR | os.O_CREAT | os.O_NOFOLLOW, 0o600)
    except PreflightFailure as error:
        report(error.check)
        raise
    except OSError as error:
        failure = PreflightFailure("WORKSPACE_UNAVAILABLE", "Worker state or lock is unavailable")
        report(failure.check)
        raise failure from error
    with os.fdopen(lock, "r+b") as handle:
        try:
            fcntl.flock(handle, fcntl.LOCK_EX | fcntl.LOCK_NB)
        except BlockingIOError:
            return
        except OSError as error:
            failure = PreflightFailure("WORKSPACE_UNAVAILABLE", "Worker state lock is unavailable")
            report(failure.check)
            raise failure from error
        try:
            check_build_environment()
            remove_interrupted_work(state, scope)
            free, minimum = check_workspace_capacity(state)
            memory = check_memory_capacity()
            workspace = tempfile.TemporaryDirectory(prefix="attempt-", dir=state)
        except PreflightFailure as error:
            report(error.check)
            raise
        except (OSError, subprocess.SubprocessError) as error:
            failure = PreflightFailure("WORKSPACE_UNAVAILABLE", "Unable to prepare or clean the worker workspace")
            report(failure.check)
            raise failure from error
        with workspace as directory:
            report({"state": "READY", "freeBytes": free, "minimumFreeBytes": minimum, **memory})
            run(Path(directory), handle.fileno())


def supports_pipeline():
    return hasattr(tarfile, "data_filter") and all(
        (INSTALL_DIR / name).is_file() for name in ("build-application.sh", "package-spk.py")
    )


def worker_schema_version():
    if not supports_pipeline():
        return 0
    if importlib.util.find_spec("PIL") is None:
        return PIPELINE_SCHEMA_VERSION
    if os.environ.get("SPK_BUILDKIT_IMAGE"):
        # Capability is opt-in. Validate local deployment settings before taking a lease.
        try:
            probe = subprocess.run([str(INSTALL_DIR / "build-spk.sh"), "--check-buildkit"], timeout=8)
        except (OSError, subprocess.TimeoutExpired):
            print("BuildKit capability check unavailable; claiming ordinary jobs only", flush=True)
        else:
            if probe.returncode == 0:
                return BUILDKIT_SCHEMA_VERSION
    return APPLICATION_PIPELINE_CAPABILITY


def main():
    """Run one task and report its SPK or failure."""
    credential = Path(os.environ["CREDENTIALS_DIRECTORY"]) / "worker-password"
    password = credential.read_text().strip()
    if not re.fullmatch(r"[a-f0-9]{64}", password):
        raise ValueError("Invalid worker credential")
    in_worker_workspace(lambda workspace, lock: run_task(password, workspace, lock),
                        lambda check: report_http_preflight(password, check))


def inspect_cached_image(image, *, environment=None, timeout=15):
    """Read the cached image configuration, resolving an index to its amd64 variant."""
    base = ["docker", "image", "inspect"]
    fields = ["--format", "{{.Id}} {{.Os}}/{{.Architecture}}", image]
    evidence_format = r"(sha256:[a-f0-9]{64}) (\w*/\w*)"
    checked = subprocess.run(
        base + fields, env=environment, capture_output=True, text=True, timeout=timeout,
    )
    if checked.returncode != 0:
        return None
    inspected = re.fullmatch(evidence_format, checked.stdout.strip())
    if inspected is None or inspected[2] == "linux/amd64":
        return inspected
    selected = subprocess.run(
        base + ["--platform", "linux/amd64"] + fields,
        env=environment, capture_output=True, text=True, timeout=timeout,
    )
    variant = re.fullmatch(evidence_format, selected.stdout.strip()) if selected.returncode == 0 else None
    if variant and variant[2] == "linux/amd64":
        return variant
    return None if inspected[2] == "/" else inspected


def offline_image_root():
    configured = os.environ.get("SPK_BUILD_IMAGE_ARCHIVES")
    if not configured:
        return None
    root = Path(configured)
    return root if root.is_absolute() and root.is_dir() and os.access(root, os.R_OK | os.X_OK) else None


class BoundedTarReader:
    def __init__(self, source):
        self.source = source

    def read(self, count=-1):
        if count < 0 or count > 4 * 1024 * 1024:
            raise tarfile.ReadError("Archive metadata exceeds the read limit")
        return self.source.read(count)

    def tell(self):
        return self.source.tell()

    def seek(self, offset, origin=0):
        return self.source.seek(offset, origin)


def docker_load_archive(snapshot, output, image, deadline):
    """Rebuild a one-image Docker archive, removing all submitted repository tags."""
    with tarfile.open(fileobj=BoundedTarReader(snapshot), mode="r:") as source:
        members = {}
        for count, entry in enumerate(source, start=1):
            name = PurePosixPath(entry.name)
            if count > 1024 or name.is_absolute() or ".." in name.parts:
                raise ValueError("Invalid Docker archive path")
            if entry.isdir():
                continue
            if not entry.isreg() or entry.issparse() or str(name) in members:
                raise ValueError("Invalid Docker archive entry")
            members[str(name)] = entry

        def member(path):
            name = PurePosixPath(path)
            if name.is_absolute() or ".." in name.parts:
                raise ValueError("Invalid Docker archive reference")
            return members[str(name)]

        def metadata(path):
            info = member(path)
            if info.size > 4 * 1024 * 1024:
                raise ValueError("Docker image metadata is too large")
            with source.extractfile(info) as content:
                return content.read()

        manifest = json.loads(metadata("manifest.json"))
        if not isinstance(manifest, list) or len(manifest) != 1 or not isinstance(manifest[0], dict):
            raise ValueError("Expected one image in Docker archive")
        primary = manifest[0]
        config_bytes = metadata(primary["Config"])
        if hashlib.sha256(config_bytes).hexdigest() != image.removeprefix("sha256:"):
            raise ValueError("Docker image configuration digest mismatch")
        config = json.loads(config_bytes)
        if config.get("os") != "linux" or config.get("architecture") != "amd64":
            return "WRONG_PLATFORM"
        layers = primary["Layers"]
        digests = config["rootfs"]["diff_ids"]
        if (config["rootfs"]["type"] != "layers" or not isinstance(layers, list)
                or not isinstance(digests, list) or len(layers) != len(digests) or len(layers) > 128):
            raise ValueError("Invalid Docker image layers")
        entries = [member(path) for path in layers]
        free = shutil.disk_usage(output.parent).free - minimum_workspace_bytes()
        archive_size = sum(entry.size for entry in entries)
        remaining = free - archive_size
        if remaining < 0:
            return "ARCHIVE_SPACE"

        for entry, expected in zip(entries, digests):
            checksum = hashlib.sha256()
            with source.extractfile(entry) as raw:
                reader = gzip.GzipFile(fileobj=raw) if raw.peek(2).startswith(b"\x1f\x8b") else raw
                with reader:
                    while block := reader.read(1024 * 1024):
                        if time.monotonic() >= deadline:
                            return "PULL_TIMEOUT"
                        remaining -= len(block)
                        if remaining < 0:
                            return "ARCHIVE_SPACE"
                        checksum.update(block)
            if "sha256:" + checksum.hexdigest() != expected:
                raise ValueError("Docker image layer digest mismatch")

        names = [f"layers/{index}/layer.tar" for index in range(len(entries))]
        with tarfile.open(output, "w") as safe_archive:
            def add(name, content):
                item = tarfile.TarInfo(name)
                item.size = len(content)
                safe_archive.addfile(item, io.BytesIO(content))

            add("config.json", config_bytes)
            for name, entry in zip(names, entries):
                if time.monotonic() >= deadline:
                    return "PULL_TIMEOUT"
                item = tarfile.TarInfo(name)
                item.size = entry.size
                with source.extractfile(entry) as content:
                    safe_archive.addfile(item, content)
            add("manifest.json", json.dumps([{
                "Config": "config.json", "RepoTags": None, "Layers": names,
            }]).encode())
    return None


def import_offline_image(image, workspace):
    root = offline_image_root()
    if root is None or workspace is None:
        return {"failure": "ARCHIVE_MISSING"}
    deadline = time.monotonic() + 240
    path = root / (image.removeprefix("sha256:") + ".tar")
    try:
        descriptor = os.open(path, os.O_RDONLY | os.O_NOFOLLOW | os.O_NONBLOCK)
    except FileNotFoundError:
        return {"failure": "ARCHIVE_MISSING"}
    except OSError:
        return {"failure": "ARCHIVE_INVALID"}
    try:
        prepared = workspace / "image.tar"
        with os.fdopen(descriptor, "rb") as source:
            if not stat.S_ISREG(os.fstat(source.fileno()).st_mode):
                return {"failure": "ARCHIVE_INVALID"}
            failure = docker_load_archive(source, prepared, image, deadline)
        if failure is not None:
            return {"failure": failure}
    except (OSError, TypeError, ValueError, KeyError, EOFError, tarfile.TarError, zlib.error):
        return {"failure": "ARCHIVE_INVALID"}
    try:
        inspected = inspect_cached_image(image)
        if inspected is None:
            timeout = deadline - time.monotonic()
            if timeout <= 0:
                return {"failure": "PULL_TIMEOUT"}
            loaded = subprocess.run(
                ["docker", "image", "load", "--quiet", "--input", str(prepared)],
                stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL, timeout=timeout,
            )
            if loaded.returncode != 0:
                return {"failure": "LOAD_FAILED"}
            inspected = inspect_cached_image(image)
        if inspected is None or inspected[1] != image:
            return {"failure": "VERIFY_FAILED"}
        if inspected[2] != "linux/amd64":
            return {"failure": "WRONG_PLATFORM"}
        return {"actualImageId": image}
    except subprocess.TimeoutExpired:
        return {"failure": "PULL_TIMEOUT"}
    except (OSError, UnicodeError):
        return {"failure": "WORKER_ERROR"}


def prepare_image(image, workspace=None):
    """Prepare a scoped registry digest or approved offline image."""
    if re.fullmatch(r"sha256:[a-f0-9]{64}", image):
        return import_offline_image(image, workspace)
    if not PINNED_IMAGE.fullmatch(image):
        return {"failure": "VERIFY_FAILED"}
    try:
        inspected = inspect_cached_image(image)
        if not inspected:
            pulled = subprocess.run(
                ["docker", "pull", "--platform", "linux/amd64", image],
                stdout=subprocess.DEVNULL, stderr=subprocess.PIPE, text=True, timeout=240,
            )
            if pulled.returncode != 0:
                response = pulled.stderr.lower()
                if any(word in response for word in ("unauthorized", "authentication required", "denied")):
                    return {"failure": "REGISTRY_AUTH"}
                return {"failure": "PULL_FAILED"}
            inspected = inspect_cached_image(image)
        if not inspected:
            return {"failure": "VERIFY_FAILED"}
        if inspected[2] != "linux/amd64":
            return {"failure": "WRONG_PLATFORM"}
        return {"actualImageId": inspected[1]}
    except subprocess.TimeoutExpired:
        return {"failure": "PULL_TIMEOUT"}
    except (OSError, UnicodeError):
        return {"failure": "WORKER_ERROR"}


def run_image_preparation(password, workspace):
    route = "/image-preparations"
    try:
        fields = ["offlineImages=true"] if offline_image_root() else []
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
    outcome = prepare_image(image["image"], workspace)
    fields = [f"leaseId={lease}", *(f"{key}={value}" for key, value in outcome.items())]
    request(password, f"{route}/{task}/finish", fields)
    print(f"Image preparation {task}: {outcome.get('failure', 'SUCCEEDED')}", flush=True)
    return True


def run_task(password, workspace, lock_fd):
    """Claim a task only after the filesystem workspace is available."""
    if run_image_preparation(password, workspace):
        return
    capabilities = ["httpsGit=true", "heartbeat=true"]
    schema = worker_schema_version()
    if schema:
        capabilities.extend(("platformPipeline=true", "spkVersionOverride=true", "upgradeHooks=true",
                             f"pipelineSchemaVersion={schema}", "composePipeline=true", "scriptTasks=true", "scriptFileTransfers=true", "scriptValueTransfers=true"))
    claim = request(password, "/claim", capabilities)
    if claim is None:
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
            heartbeat = threading.Thread(
                target=send_heartbeats, args=(password, task["id"], lease, shutdown, cancelled, progress), daemon=True,
            )
            heartbeat.start()

        def report_phase(phase):
            progress[0] = phase

        run_claimed_task(password, workspace, claim, task, lease, lock_fd, report_phase)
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


def send_heartbeats(password, task_id, lease, shutdown, cancelled, progress):
    """Keep the active attempt alive during subprocess and upload work."""
    while not shutdown.wait(10):
        try:
            with tempfile.NamedTemporaryFile() as tail:
                tail.write(progress[1].decode("utf-8", errors="replace").replace("\x00", "").encode())
                tail.flush()
                request(password, f"/{task_id}/heartbeat",
                        [f"leaseId={lease}", f"phase={progress[0]}", f"logTail=<{tail.name}"], timeout=8)
        except WorkerApiError as error:
            if (error.status, error.error_code) == (409, "0040003"):
                cancelled.set()
                return
            print(f"Build {task_id} heartbeat rejected (HTTP {error.status})", flush=True)
        except (OSError, ValueError, subprocess.SubprocessError):
            print(f"Build {task_id} heartbeat transport failed", flush=True)


def read_image_evidence(evidence):
    """Return metadata for the container that was actually created."""
    if evidence.is_symlink() or not evidence.is_file():
        return {}
    try:
        lines = evidence.read_text().splitlines()
    except (OSError, UnicodeError):
        return {}
    if len(lines) != 2 or not re.fullmatch(r"sha256:[a-f0-9]{64}", lines[0]):
        return {}
    fields = {"actualImageId": lines[0]}
    if lines[1] == "linux/amd64":
        fields["actualImagePlatform"] = lines[1]
    return fields


def execute_attempt(workspace, task, pipeline, package_version, fetch_access, lock_fd, package_icon=None,
                    report_phase=None, *, native_package_required=False, script=None,
                    script_files=None, read_script_input=None, script_values=None, source_archive=None,
                    application_only=False, application_archive=None):
    """Archive this execution for either the local executor or HTTP worker."""
    with gzip.open(workspace / ARCHIVE_LOG_NAME, "wb", compresslevel=3) as stream:
        token = BUILD_TRANSCRIPT.set(BuildTranscript(stream))
        try:
            return build_attempt(workspace, task, pipeline, package_version, fetch_access, lock_fd, package_icon,
                                 report_phase, native_package_required, script, script_files, read_script_input,
                                 script_values, source_archive, application_only, application_archive)
        except BuildLeaseRevoked:
            record_build_output(b"\n[Build execution stopped after its lease was revoked.]\n")
            raise
        finally:
            BUILD_TRANSCRIPT.reset(token)


def build_attempt(workspace, task, pipeline, package_version, fetch_access, lock_fd, package_icon,
                  report_phase, native_package_required, script=None, script_files=None, read_script_input=None,
                  script_values=None, source_archive=None, application_only=False, application_archive=None):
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
    try:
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
        artifact, digest = build(task, workspace, log_stage, lock_fd, pipeline, package_version, access,
                                 package_icon, native_package_required=native_package_required, script=script,
                                 source_archive=source_archive, application_only=application_only,
                                 application_archive=application_archive)
    except (OSError, EOFError, ValueError, tarfile.TarError, lzma.LZMAError, zlib.error, subprocess.SubprocessError,
            WorkerApiError) as error:
        stage = phases[-1].split(":")[0]
        diagnostic = f"Build {task['id']} stage={stage} failed ({type(error).__name__})"
        print(diagnostic, flush=True)
        record_build_output(f"\n{diagnostic}\n".encode())
        with suppress(OSError):
            with (workspace / f"{stage}.log").open("a", encoding="utf-8") as log:
                log.write(f"\n{diagnostic}\n")
        phases.append(f"attempt-end:{elapsed_millis()}")
        return None, {"phaseTrace": phases, "failureStage": stage,
                      **read_image_evidence(workspace / "image-evidence")}
    if script is not None:
        log_stage("report-script")
        return artifact, {"phaseTrace": phases, "scriptSucceeded": True}
    log_stage("upload-archive" if application_only else "upload-spk")
    return artifact, {"phaseTrace": phases, "recipeSha256": digest,
                      **read_image_evidence(workspace / "image-evidence")}


def run_local(exchange, workspace, lock_fd):
    """Accept an in-process Java task over stdin and return files to that caller."""
    (exchange / "script-tasks").touch()
    (exchange / "script-file-transfers").touch()
    (exchange / "script-value-transfers").touch()
    if offline_image_root():
        (exchange / "offline-images").touch()
    ready = exchange / ".ready"
    ready.write_text(str(worker_schema_version()), encoding="utf-8")
    ready.replace(exchange / "ready")
    raw = sys.stdin.buffer.read()
    if not raw:
        return
    spec = json.loads(raw)
    if "prepareImage" in spec:
        outcome = prepare_image(spec["prepareImage"], workspace)
        (exchange / "image-result.json").write_text(json.dumps(outcome), encoding="utf-8")
        return

    def report_phase(phase):
        with suppress(OSError):
            pending = exchange / ".progress"
            pending.write_text(phase, encoding="utf-8")
            pending.replace(exchange / "progress")

    try:
        artifact, result = execute_attempt(
            workspace, {**spec["task"], "gitFetchSettings": spec.get("gitFetchSettings")}, spec.get("pipeline"), spec.get("packageVersion"),
            lambda: spec.get("access"), lock_fd, spec.get("packageIcon"), report_phase,
            native_package_required=spec.get("nativePackageRequired", False), script=spec.get("script"),
            script_files=spec.get("scriptFiles"),
            read_script_input=lambda name: (exchange / "script-inputs" / name).read_bytes(),
            script_values=spec.get("scriptValues"),
            source_archive=spec.get("sourceArchive"),
            application_only=spec.get("applicationOnly", False),
            application_archive=spec.get("applicationArchive"),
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
        workspace, {**task, "gitFetchSettings": claim.get("gitFetchSettings")}, claim.get("pipeline"), claim.get("packageVersion"),
        lambda: request(password, f"/{task['id']}/git-access", fields), lock_fd, claim.get("packageIcon"),
        report_phase, native_package_required=claim.get("nativePackageRequired", False), script=claim.get("script"),
        script_files=claim.get("scriptFiles"),
        read_script_input=lambda name: fetch_script_input(password, task["id"], lease, name),
        script_values=claim.get("scriptValues"),
        source_archive=claim.get("sourceArchive"),
        application_only=claim.get("applicationOnly", False),
        application_archive=claim.get("applicationArchive"),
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
        request(password, route, [*failure, f"failureStage={stage}"])
        return
    if result["state"] != "SUCCEEDED":
        raise RuntimeError(f"Build {task['id']} finished as {result['state']}")

    print(f"Build {task['id']} returned its artifact", flush=True)


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--local", type=Path, metavar="EXCHANGE")
    args = parser.parse_args()
    if args.local is None:
        main()
    else:
        cancelled = threading.Event()
        BUILD_CANCELLED.set(cancelled)
        signal.signal(signal.SIGTERM, lambda *_: cancelled.set())
        in_worker_workspace(lambda workspace, lock: run_local(args.local, workspace, lock),
                            lambda check: report_local_preflight(args.local, check))
