#!/usr/bin/env python3
"""Claim and execute one SPK build on a dedicated worker account."""

import base64
import fcntl
import hashlib
import json
import os
import re
import shutil
import stat
import subprocess
import tempfile
import threading
import time
from pathlib import Path
from urllib.parse import urlsplit

INSTALL_DIR = Path(__file__).resolve().parent
REPOSITORY_PATH = re.compile(r"/[A-Za-z0-9_.-]+(?:/[A-Za-z0-9_.-]+)+/?")
COMMIT = re.compile(r"[a-f0-9]{40}")
IDENTIFIER = re.compile(r"[a-f0-9-]{36}")
CONTAINER_SCOPE_LABEL = "com.morningtider.sspks.worker"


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
            (409, "0010002"),
            (409, "0010015"),
        }


def request(password, route, fields=(), timeout=90):
    """Call the loopback API without exposing the credential in process arguments."""
    port = os.environ.get("SPK_WORKER_API_PORT", "8090")
    if not re.fullmatch(r"[0-9]{1,5}", port) or not 1 <= int(port) <= 65535:
        raise ValueError("SPK_WORKER_API_PORT must be a TCP port from 1 to 65535")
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
        f"http://127.0.0.1:{int(port)}/api/worker/builds{route}",
    ]
    for field in fields:
        command.extend(("--form", field))
    response = subprocess.run(
        command,
        input=f'user = "spk-worker:{password}"\n',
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


def build(task, workspace, log_stage, lock_fd, pipeline=None, package_version=None, access=None):
    """Fetch the exact source snapshot and produce the SPK."""
    repository = task["repository"]
    commit = task["commitSha"]
    url = urlsplit(repository)
    if (url.scheme != "https" or not url.hostname or url.username is not None
            or url.query or url.fragment or not REPOSITORY_PATH.fullmatch(url.path)
            or any(part in (".", "..") for part in url.path.split("/"))
            or not COMMIT.fullmatch(commit)):
        raise ValueError("Invalid source snapshot")
    environment = {
        "PATH": os.environ["PATH"],
        "HOME": os.environ["HOME"],
        "GIT_CONFIG_NOSYSTEM": "1",
        "GIT_CONFIG_GLOBAL": "/dev/null",
        "GIT_TERMINAL_PROMPT": "0",
    }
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
    subprocess.run(
        [
            "git", "-C", str(workspace),
            "-c", "http.followRedirects=false",
            "-c", "protocol.allow=never",
            "-c", f"protocol.{protocol}.allow=always",
            "fetch", "--no-tags", "--depth=1", remote, commit,
        ],
        env=fetch_environment,
        stderr=subprocess.DEVNULL if access is not None else None,
        timeout=90,
        check=True,
    )
    environment.update(
        (name, os.environ[name])
        for name in ("DOCKER_HOST", "XDG_RUNTIME_DIR", "SPK_WORKER_DEPENDENCY_ROOT")
        if name in os.environ
    )
    environment["TMPDIR"] = str(workspace)
    environment["SPK_WORKER_CONTAINER_SCOPE"] = workspace.parent.name.removeprefix("sspks-worker-")
    environment["SPK_WORKER_IMAGE_EVIDENCE"] = str(workspace / "image-evidence")
    log_stage("build-spk")
    artifact = workspace / "package.spk"
    recipe_digest = workspace / "recipe.sha256"
    command = [
        str(INSTALL_DIR / "build-spk.sh"), str(workspace), commit, task["image"], str(artifact),
    ]
    if pipeline is not None:
        if pipeline["id"] != task["pipelineRevisionId"] or pipeline["image"] != task["image"]:
            raise ValueError("Pipeline revision does not match the claimed task")
        metadata = workspace / "dsm-metadata"
        scripts = metadata / "scripts"
        scripts.mkdir(parents=True)
        info = pipeline["packageInfo"]
        if package_version is not None:
            if not re.fullmatch(r"[0-9]+(?:[._-][0-9]+)+", package_version):
                raise ValueError("Invalid SPK version in build task")
            info, count = re.subn(r"(?m)^[ \t]*version[ \t]*=.*$", f'version="{package_version}"', info)
            if count != 1:
                raise ValueError("The approved INFO must define exactly one version")
        (metadata / "INFO").write_text(info, encoding="utf-8")
        service = scripts / "start-stop-status"
        service.write_text(pipeline["serviceScript"], encoding="utf-8")
        service.chmod(0o755)
        for field, filename in (("preUpgrade", "preupgrade"), ("postUpgrade", "postupgrade")):
            if pipeline.get(field):
                hook = scripts / filename
                hook.write_text(pipeline[field], encoding="utf-8")
                hook.chmod(0o755)
        command.extend(("", pipeline["template"], pipeline["workDirectory"],
                        pipeline["artifactPath"], str(metadata)))
    else:
        if task.get("pipelineRevisionId"):
            raise ValueError("Missing pipeline revision for the claimed task")
        command.append(str(recipe_digest))
    try:
        subprocess.run(command, env=environment, check=True, pass_fds=(lock_fd,))
    except subprocess.CalledProcessError as error:
        if error.returncode == 43:
            log_stage("check-image")
        elif pipeline is not None and error.returncode == 42:
            log_stage("assemble-spk")
        raise
    if pipeline is not None:
        return artifact, None
    log_stage("read-recipe-digest")
    return artifact, recipe_digest.read_text().strip()


def check_build_environment():
    """Keep tasks queued when the worker cannot start a build."""
    if os.geteuid() == 0:
        raise RuntimeError("Run the build worker under its dedicated non-root account")
    if not os.access(INSTALL_DIR / "build-spk.sh", os.X_OK):
        raise RuntimeError("The build script is missing or not executable")
    cache_root = os.environ.get("SPK_WORKER_DEPENDENCY_ROOT")
    if cache_root and not Path(cache_root).is_dir():
        raise RuntimeError("The configured dependency cache root is missing; no build task was claimed")
    try:
        subprocess.run(
            ["docker", "version", "--format", "{{.Server.Version}}"],
            stdout=subprocess.DEVNULL,
            timeout=10,
            check=True,
        )
    except (OSError, subprocess.SubprocessError) as error:
        raise RuntimeError("Docker is unavailable; no build task was claimed") from error


def worker_state():
    """Use a private state directory and stable ownership label for this worker."""
    base = Path(tempfile.gettempdir()).resolve()
    identity = f"{os.uname().nodename}\n{os.getuid()}\n{INSTALL_DIR}\n{base}"
    scope = hashlib.sha256(identity.encode()).hexdigest()[:24]
    state = base / f"sspks-worker-{scope}"
    state.mkdir(mode=0o700, exist_ok=True)
    metadata = state.lstat()
    if not stat.S_ISDIR(metadata.st_mode) or metadata.st_uid != os.getuid() or metadata.st_mode & 0o077:
        raise RuntimeError("Worker state must be a private directory owned by the worker")
    return state, scope


def remove_interrupted_work(state, scope):
    """Remove containers and workspaces left by an earlier process in this scope."""
    found = subprocess.run(
        ["docker", "ps", "--all", "--quiet", "--no-trunc",
         "--filter", f"label={CONTAINER_SCOPE_LABEL}={scope}"],
        capture_output=True, text=True, timeout=10, check=True,
    )
    containers = found.stdout.split()
    if any(not re.fullmatch(r"[0-9a-f]{64}", item) for item in containers):
        raise RuntimeError("Docker returned an invalid container identifier")
    for container in containers:
        subprocess.run(["docker", "rm", "-f", container],
                       stdout=subprocess.DEVNULL, timeout=15, check=True)
    for workspace in state.glob("attempt-*"):
        if workspace.is_dir() and not workspace.is_symlink():
            shutil.rmtree(workspace)


def check_workspace_capacity(state):
    """Keep queued work available when the worker disk is too full."""
    configured = os.environ.get("SPK_WORKER_MIN_FREE_BYTES", str(2 * 1024**3))
    if not re.fullmatch(r"[0-9]{1,19}", configured) or int(configured) < 1:
        raise ValueError("SPK_WORKER_MIN_FREE_BYTES must be a positive byte count")
    if shutil.disk_usage(state).free < int(configured):
        raise RuntimeError("Insufficient free space in the worker workspace; no build task was claimed")


def main():
    """Run one task and report its SPK or failure."""
    credential = Path(os.environ["CREDENTIALS_DIRECTORY"]) / "worker-password"
    password = credential.read_text().strip()
    if not re.fullmatch(r"[a-f0-9]{64}", password):
        raise ValueError("Invalid worker credential")
    state, scope = worker_state()
    lock = os.open(state / "worker.lock", os.O_RDWR | os.O_CREAT | os.O_NOFOLLOW, 0o600)
    with os.fdopen(lock, "r+b") as handle:
        try:
            fcntl.flock(handle, fcntl.LOCK_EX | fcntl.LOCK_NB)
        except BlockingIOError:
            return
        check_build_environment()
        remove_interrupted_work(state, scope)
        check_workspace_capacity(state)
        with tempfile.TemporaryDirectory(prefix="attempt-", dir=state) as directory:
            run_task(password, Path(directory), handle.fileno())


def run_task(password, workspace, lock_fd):
    """Claim a task only after the filesystem workspace is available."""
    supports_pipeline = all((INSTALL_DIR / name).is_file()
                            for name in ("build-application.sh", "package-spk.py"))
    capabilities = ["httpsGit=true", "heartbeat=true"]
    if supports_pipeline:
        capabilities.extend(("platformPipeline=true", "spkVersionOverride=true", "upgradeHooks=true"))
    claim = request(password, "/claim", capabilities)
    if claim is None:
        return

    task = claim["task"]
    lease = claim["leaseId"]
    if not IDENTIFIER.fullmatch(task["id"]) or not IDENTIFIER.fullmatch(lease):
        raise ValueError("Invalid build task or lease identifier")
    shutdown = threading.Event()
    heartbeat = None
    if claim.get("heartbeat"):
        request(password, f"/{task['id']}/heartbeat", [f"leaseId={lease}"], timeout=8)
        heartbeat = threading.Thread(
            target=send_heartbeats, args=(password, task["id"], lease, shutdown), daemon=True,
        )
        heartbeat.start()
    try:
        run_claimed_task(password, workspace, claim, task, lease, lock_fd)
    finally:
        if heartbeat is not None:
            shutdown.set()
            heartbeat.join(timeout=9)


def send_heartbeats(password, task_id, lease, shutdown):
    """Keep the active attempt alive during subprocess and upload work."""
    while not shutdown.wait(25):
        try:
            request(password, f"/{task_id}/heartbeat", [f"leaseId={lease}"], timeout=8)
        except WorkerApiError as error:
            if error.status == 409:
                return
            print(f"Build {task_id} heartbeat rejected (HTTP {error.status})", flush=True)
        except (OSError, ValueError, subprocess.SubprocessError):
            print(f"Build {task_id} heartbeat transport failed", flush=True)


def image_evidence(workspace):
    """Return metadata for the container that was actually created."""
    evidence = workspace / "image-evidence"
    if not evidence.is_file():
        return []
    lines = evidence.read_text().splitlines()
    if len(lines) != 2 or not re.fullmatch(r"sha256:[a-f0-9]{64}", lines[0]):
        return []
    image_id, platform = lines
    fields = [f"actualImageId={image_id}"]
    if platform == "linux/amd64":
        fields.append(f"actualImagePlatform={platform}")
    return fields


def run_claimed_task(password, workspace, claim, task, lease, lock_fd):
    """Build from the claimed inputs and report the outcome."""
    route = f"/{task['id']}/finish"
    fields = [f"leaseId={lease}"]
    stage = "claimed"
    started = time.monotonic_ns()
    phases = []

    def log_stage(next_stage):
        nonlocal stage
        stage = next_stage
        phases.append(f"phaseTrace={stage}:{(time.monotonic_ns() - started) // 1_000_000}")
        print(f"Build {task['id']} stage={stage}", flush=True)

    log_stage(stage)
    try:
        log_stage("fetch-source")
        access = request(password, f"/{task['id']}/git-access", fields)
        artifact, recipe_sha256 = build(
            task, workspace, log_stage, lock_fd, claim.get("pipeline"), claim.get("packageVersion"), access,
        )
    except (OSError, ValueError, subprocess.SubprocessError, WorkerApiError) as error:
        print(f"Build {task['id']} stage={stage} failed ({type(error).__name__})", flush=True)
        request(password, route, [*fields, *phases, *image_evidence(workspace), f"failureStage={stage}"])
        return
    log_stage("upload-spk")
    upload = [*fields, *phases, *image_evidence(workspace), f"file=@{artifact}"]
    if recipe_sha256 is not None:
        upload.append(f"recipeSha256={recipe_sha256}")
    try:
        try:
            result = request(password, route, upload)
        except subprocess.CalledProcessError as error:
            # A dropped transport can hide a successful, idempotent submission.
            print(f"Build {task['id']} upload interrupted: {error.returncode}", flush=True)
            result = request(password, route, upload)
    except WorkerApiError as error:
        if not error.rejects_artifact():
            raise
        print(f"Build {task['id']} artifact rejected: {error}", flush=True)
        request(password, route, [*fields, *phases, *image_evidence(workspace), f"failureStage={stage}"])
        return
    if result["state"] != "SUCCEEDED":
        raise RuntimeError(f"Build {task['id']} finished as {result['state']}")

    print(f"Build {task['id']} returned its SPK", flush=True)


if __name__ == "__main__":
    main()
