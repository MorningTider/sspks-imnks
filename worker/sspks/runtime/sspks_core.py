"""Cancellation, subprocess supervision and bounded build transcripts."""

from __future__ import annotations

import json
import os
import platform
import re
import select
import signal
import subprocess
import sys
import time
from contextlib import suppress
from contextvars import ContextVar
from dataclasses import dataclass
from pathlib import Path
from typing import BinaryIO


INSTALL_DIR = Path(__file__).resolve().parents[2]
REPOSITORY_PATH = re.compile(r"/[A-Za-z0-9_.-]+(?:/[A-Za-z0-9_.-]+)*/?")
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
ATTEMPT_DEADLINE = ContextVar("attempt_deadline", default=None)
EXECUTION_PERMIT = ContextVar("execution_permit", default=None)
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


def require_execution_permit():
    """Obtain the negotiated, single-use server fence before the first project command."""
    require_active_attempt()
    grant = EXECUTION_PERMIT.get()
    if grant is not None:
        grant()
        EXECUTION_PERMIT.set(None)
        require_active_attempt()


def require_active_attempt():
    cancelled = BUILD_CANCELLED.get()
    if cancelled is not None and cancelled.is_set():
        raise BuildLeaseRevoked()
    deadline = ATTEMPT_DEADLINE.get()
    if deadline is not None and time.monotonic() >= deadline:
        raise TimeoutError("Attempt budget exhausted before delivery")


def execution_limits():
    """Deployment limits are the upper bounds, never read from a build recipe."""
    return {
        "buildSeconds": (60, int(os.environ.get("SPK_BUILD_TIMEOUT_SECONDS", "900")), 3600),
        "clientGiB": (1, int(os.environ.get("SPK_BUILDKIT_CLIENT_MEMORY_GIB", "1")), 16),
        "builderGiB": (1, int(os.environ.get("SPK_BUILDKIT_MEMORY_GIB", "2")), 64),
        "builderCpus": (1, 2, 2), "builderPids": (16, 512, 512), "containerPids": (16, 128, 128),
    }


def execution_budget(task):
    claimed = task.get("executionBudget") or {}
    values = {}
    for key, (minimum, limit, maximum) in execution_limits().items():
        value = claimed.get(key)
        if value is None:
            value = limit
        if type(value) is not int or not minimum <= value <= limit <= maximum:
            raise ValueError(f"Unsupported execution budget for {key}")
        values[key] = value
    return values


def signal_build_group(process, sig):
    """If group signalling is denied, stop the child we still own."""
    with suppress(ProcessLookupError):
        try:
            os.killpg(process.pid, sig)
        except PermissionError:
            if process.poll() is None:
                process.send_signal(sig)


def stop_build_process(process):
    signal_build_group(process, signal.SIGTERM)
    with suppress(subprocess.TimeoutExpired):
        process.wait(timeout=3)
    signal_build_group(process, signal.SIGKILL)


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


def run_build_command(command, environment, lock_fd, log_path, timeout=None, *, classify_private=None):
    """Limit private output to an in-memory tail, releasing only a classified error."""
    marker = TRUNCATED_LOG.encode()
    tail_limit = BUILD_LOG_LIMIT - len(marker)
    truncated = False
    output = bytearray(log_path.read_bytes() if classify_private is None and log_path.is_file() else b"")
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
                if classify_private is None:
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
    if classify_private is not None:
        if exit_code:
            raise subprocess.CalledProcessError(exit_code, command, output=classify_private(bytes(output)))
        return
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
        budget = BUILD_LOG_LIMIT - overhead - 128 * len(outputs)
        limit = budget // len(outputs)
        # The server validates environment changes from this host-only phase, including
        # Dockerfile approvals near the beginning. Never ship just a tail of that evidence.
        preparation = outputs.get("prepare-toolchain", "")
        proof = "".join(line for line in preparation.splitlines(keepends=True)
                        if line.startswith(("Environment trial: ", "Environment catalog: ",
                                            "Environment selection: ", "Environment upgrade: ",
                                            "Dockerfile upgrade: ", "Dockerfile plan: ")))
        if proof:
            maximum = budget - 1024 * (len(outputs) - 1)
            if len(encode(preparation)) > limit:
                preparation = TRUNCATED_LOG + proof
            if len(encode(preparation)) > maximum:
                preparation = "Environment trial: FAILED\nEnvironment evidence exceeds the report limit.\n"
            outputs["prepare-toolchain"] = preparation
            limit = (budget - len(encode(preparation))) // max(1, len(outputs) - 1)
        for stage, output in outputs.items():
            if (stage == "prepare-toolchain" and proof) or len(encode(output)) <= limit:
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
MAX_SCRIPT_FILE_BYTES = 8 * 1024 * 1024
MAX_SCRIPT_VALUES_BYTES = 64 * 1024


def host_architecture():
    """Report the host ISA separately from the Docker execution target."""
    machine = platform.machine().lower()
    if machine in ("aarch64", "arm64"):
        return "arm64"
    if machine in ("x86_64", "amd64"):
        return "x86_64"
    raise ValueError("Unsupported Worker architecture")


def worker_target_platform():
    """Keep existing Docker workers on amd64 until an ARM host opts in explicitly."""
    target = os.environ.get("SPK_WORKER_TARGET_PLATFORM", "linux/amd64")
    if target == "linux/amd64" or target == "linux/arm64" and host_architecture() == "arm64":
        return target
    raise ValueError("Invalid Worker target. linux/arm64 requires an ARM64 host")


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
    if lines[1] == worker_target_platform():
        fields["actualImagePlatform"] = lines[1]
    return fields
