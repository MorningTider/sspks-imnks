"""Authenticated HTTP transport and lease renewal."""

from __future__ import annotations

import base64
import hashlib
import json
import os
import re
import subprocess
import tempfile
import time
from urllib.parse import urlsplit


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
            (400, "0040155"),
            (409, "0010002"),
            (409, "0010015"),
            (409, "0010021"),
            (409, "0010054"),
        }


def worker_api(name=None):
    """Resolve the registered worker and its loopback or HTTPS API origin."""
    if name is None:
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


def request(password, route, fields=(), timeout=90, *, name=None, instance_password=None):
    """Call the worker API without exposing credentials in process arguments."""
    name, origin = worker_api(name)
    config = f'user = "{name}:{password}"\n'
    if instance_password is not None:
        if route != "/pool/provision" or not re.fullmatch("[a-f0-9]{64}", instance_password):
            raise ValueError("Invalid Worker instance provisioning request")
        config += f'form-string = "password={instance_password}"\n'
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
        # A full compressed inventory may exceed the OS argument limit. Only base64 can enter curl's config.
        if route == "/pool" and re.fullmatch(r"dockerInventory=gzip:[A-Za-z0-9+/]+=*", field):
            config += f'form-string = "{field}"\n'
            continue
        command.extend(("--form-string" if field.startswith(("resources=", "metrics=", "processSample=", "proxy=",
                                                            "dockerInventory=", "dockerReclaimResult="))
                        else "--form", field))
    response = subprocess.run(
        command,
        input=config,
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
    if not isinstance(result, dict):
        raise ValueError("Unexpected Worker API response")
    if not 200 <= status < 300 or result.get("code") != "0":
        raise WorkerApiError(status, result.get("errorCode"))
    if "data" not in result:
        # Treat incomplete successes as failed renewals. A KeyError would kill
        # the heartbeat thread without ever asking the active build to stop.
        raise ValueError("Missing Worker API response data")
    return result["data"]


def fetch_script_input(password, task_id, lease, name):
    result = request(password, f"/{task_id}/script-input", [f"leaseId={lease}", f"name={name}"])
    payload = base64.b64decode(result["bytes"], validate=True)
    if hashlib.sha256(payload).hexdigest() != result["sha256"]:
        raise ValueError("Script input checksum mismatch")
    return payload


def send_heartbeats(password, task_id, lease, shutdown, cancelled, progress, monitor=None):
    """Keep the active attempt alive during subprocess and upload work."""
    # Leave time for the final request and process-group teardown within the 90s lease.
    renewed = time.monotonic()
    previous = None
    while not shutdown.wait(2):
        sent = time.monotonic()
        if sent - renewed >= 70:
            cancelled.set()
            return
        current = tuple(progress)
        if current == previous and sent - renewed < 10:
            continue
        try:
            with tempfile.NamedTemporaryFile() as tail:
                tail.write(current[1].decode("utf-8", errors="replace").replace("\x00", "").encode())
                tail.flush()
                fields = [f"leaseId={lease}", f"phase={current[0]}", f"logTail=<{tail.name}"]
                required = len(fields)
                if monitor is not None and (resources := monitor.latest()):
                    fields.append("resources=" + json.dumps(resources, separators=(",", ":")))
                if monitor is not None and (process := monitor.take_process()):
                    fields.append("processSample=" + json.dumps(process, separators=(",", ":")))
                try:
                    request(password, f"/{task_id}/heartbeat", fields, timeout=8)
                except WorkerApiError as error:
                    if error.status not in (400, 415, 422) or len(fields) == required:
                        raise
                    # Older deployments may reject the optional metric payload.
                    if time.monotonic() - renewed >= 70:
                        cancelled.set()
                        return
                    monitor = None
                    request(password, f"/{task_id}/heartbeat", fields[:required], timeout=8)
            previous = current
            renewed = sent
        except WorkerApiError as error:
            if (error.status, error.error_code) == (409, "0040003"):
                cancelled.set()
                return
            print(f"Build {task_id} heartbeat rejected (HTTP {error.status})", flush=True)
        except (OSError, ValueError, subprocess.SubprocessError):
            print(f"Build {task_id} heartbeat transport failed", flush=True)
