"""Private, bounded Docker use receipts, pool observations and single-image reclamation."""
from __future__ import annotations

from contextlib import ExitStack
import base64
import gzip
import hashlib
import json
import os
from pathlib import Path
import re
import stat
import subprocess
import tempfile
import time

from sspks.runtime.sspks_core import IDENTIFIER, PINNED_IMAGE, worker_target_platform
from sspks.runtime.sspks_workspace import managed_scope, worker_scope
from sspks.sources.sspks_cache import lease, managed, usage_bytes
from sspks.sources.sspks_image_recovery import backup_root, IMAGE_ID
from sspks.sources.sspks_images import inspect_cached_image
from sspks.sources.sspks_resources import private_directory, resource_cache_root

INSTANCE = re.compile(r"wi-[0-9a-f]{20}")
CONTAINER = re.compile(r"[a-f0-9]{64}")
_BATCH = 64
_MAX_REPORT = 8 * 1024 * 1024
_RETENTION = 7 * 86400000
_ERRORS = (OSError, ValueError, TypeError, KeyError, RuntimeError, subprocess.SubprocessError)
_IMAGE_FORMAT = ('[{{json .Id}},{{json .Size}},{{json (index . "RepoTags")}},{{json (index . "RepoDigests")}},'
                 '{{with index .Config "Labels"}}{{json (index . "com.morningtider.sspks.trial")}}{{else}}null{{end}}]')
_CONTAINER_FORMAT = ('[{{json .Id}},{{json .Image}},{{json .State.Status}},'
                     '{{json (index .Config.Labels "com.morningtider.sspks.worker")}},'
                     '{{json (index .Config.Labels "com.morningtider.sspks.project")}},'
                     '{{json (index .Config.Labels "com.morningtider.sspks.task")}},'
                     '{{json (index .Config.Labels "com.morningtider.sspks.role")}}]')


def now():
    return int(time.time() * 1000)


def _receipts():
    return private_directory(resource_cache_root() / "image-use")


def _read(entry):
    with os.fdopen(os.open(entry, os.O_RDONLY | os.O_NOFOLLOW | os.O_NONBLOCK), "rb") as stream:
        meta = os.fstat(stream.fileno())
        if (not stat.S_ISREG(meta.st_mode) or meta.st_uid != os.getuid() or meta.st_nlink != 1
                or meta.st_size > _MAX_REPORT or meta.st_mode & 0o077):
            raise ValueError("Unsafe Docker receipt")
        item = json.load(stream)
    if (not isinstance(item, dict) or item.get("imageId") != "sha256:" + entry.name
            or not isinstance(item.get("projectIds"), list)
            or not all(isinstance(x, str) and IDENTIFIER.fullmatch(x) for x in item["projectIds"])
            or type(item.get("lastUsedAt")) is not int or not 0 < item["lastUsedAt"] <= now()
            or not isinstance(item.get("reference"), str) or not (
                item["reference"] == item["imageId"] or PINNED_IMAGE.fullmatch(item["reference"]))):
        raise ValueError("Invalid Docker receipt")
    return item


def _write(image_id, reference, environment, trial, builder=False, composition=None):
    task = environment.get("SPK_WORKER_TASK_ID") or ""
    project = environment.get("SPK_WORKER_PROJECT_ID") or ""
    if not managed() or not IMAGE_ID.fullmatch(image_id) or (not builder and not IDENTIFIER.fullmatch(task)):
        return
    if reference != image_id and not PINNED_IMAGE.fullmatch(reference):
        return
    folder = _receipts()
    entry = folder / image_id[7:]
    with lease(entry, time.monotonic() + 2):
        old = _read(entry) if os.path.lexists(entry) else None
        if builder and not task and old and old.get("builder") and old["reference"] == reference:
            return  # An idle maintenance poll is not another project use.
        projects = old["projectIds"] if old else []
        if IDENTIFIER.fullmatch(project) and project not in projects:
            projects.append(project)
        # Never convert an observed pre-existing image into an owned trial.
        member = os.getenv("SPK_WORKER_NAME", "")
        scope = environment.get("SPK_WORKER_CONTAINER_SCOPE")
        instance = Path(os.getenv("SPK_WORKER_INSTANCE_ROOT", ""))
        own = (trial and projects == [project] and (old is None or old.get("trial") == task)
               and INSTANCE.fullmatch(member) and instance.name == member and instance.is_absolute()
               and scope == managed_scope(instance, member))
        receipt = dict(imageId=image_id, reference=reference, projectIds=projects,
                       lastUsedAt=now(), trial=task if own else None, member=member if own else None,
                       scope=scope if own else None, truncated=bool(old and old.get("truncated")),
                       builder=builder or bool(old and old.get("builder")))
        if own and composition:
            receipt["composition"] = composition
        with tempfile.TemporaryDirectory(dir=folder) as tmp:
            staged = Path(tmp) / "receipt"
            staged.write_text(json.dumps(receipt))
            staged.chmod(0o600)
            staged.replace(entry)


def record_image(image_id, reference, environment):
    """Observed pins are not proof of Worker ownership."""
    try:
        _write(image_id, reference, environment, False)
    except _ERRORS:
        pass  # Missing telemetry may never cause a different build decision.


def record_builder_use(environment, verified_id=None):
    """Count the deployed BuildKit daemon even when idle, and attribute its use at each BuildKit step."""
    reference = environment.get("SPK_BUILDKIT_IMAGE")
    if not managed() or not reference or not (IMAGE_ID.fullmatch(reference) or PINNED_IMAGE.fullmatch(reference)):
        return
    try:
        if not verified_id:
            if IMAGE_ID.fullmatch(reference):
                verified_id = reference  # Admission already checked the exact local ID.
            else:
                info = inspect_cached_image(reference, environment=environment, timeout=3)
                if not info or info[2] != worker_target_platform():
                    return
                verified_id = info[1]
        _write(verified_id, reference, environment, False, builder=True)
    except _ERRORS:
        pass  # Telemetry cannot block a build or backup.


def composition_key(base, donors):
    """Provider order determines search paths and is part of the environment identity."""
    details = [1, worker_target_platform(), base, list(donors.items())]
    return hashlib.sha256(json.dumps(details, separators=(",", ":")).encode()).hexdigest()


def reuse_trial(image_id, base, donors, environment):
    """Claim an unchanged local trial under the same lease as inventory and reclamation."""
    if not managed() or not IMAGE_ID.fullmatch(image_id):
        return False
    try:
        entry = _receipts() / image_id[7:]
        with lease(entry, time.monotonic() + 2):
            item = _read(entry)
            if (item["projectIds"] != [environment.get("SPK_WORKER_PROJECT_ID")]
                    or item.get("composition") != composition_key(base, donors)
                    or not IDENTIFIER.fullmatch(item.get("trial") or "") or item["reference"] != image_id
                    or item.get("truncated") or item.get("builder")
                    or _inspect([image_id]).get(image_id, (None, None))[1] != item["trial"]):
                return False
            item["lastUsedAt"] = now()
            with tempfile.TemporaryDirectory(dir=entry.parent) as tmp:
                staged = Path(tmp) / "receipt"
                staged.write_text(json.dumps(item))
                staged.chmod(0o600)
                staged.replace(entry)
            return True
    except _ERRORS:
        return False


def register_trial(image_id, environment, composition=None):
    """Called only after the Worker locally creates its own labelled trial image."""
    try:
        _write(image_id, image_id, environment, True, composition=composition)
    except _ERRORS:
        pass  # Unrecorded trials cannot be deleted.


def _docker(*args, timeout=5):
    return subprocess.run(["docker", *args], capture_output=True, text=True, timeout=timeout, check=True).stdout


def _inspect(images):
    if not images:
        return {}
    absent = set()
    try:
        output = _docker("image", "inspect", "--format", _IMAGE_FORMAT, *images)
    except subprocess.CalledProcessError as error:
        if not error.stderr:
            raise
        for line in error.stderr.splitlines():
            missing = re.search(r"no such image:\s*(?:sha256:)?([a-f0-9]{64})\s*$", line, re.IGNORECASE)
            if not missing or "sha256:" + missing[1] not in images:
                raise
            absent.add("sha256:" + missing[1])
        output = error.stdout or ""
    results = {}
    for line in output.splitlines():
        image_id, size, tags, digests, trial = json.loads(line)
        if (image_id not in images or image_id in results or type(size) is not int or not 0 <= size < 2**55
                or tags is not None and not isinstance(tags, list)
                or digests is not None and not isinstance(digests, list)):
            raise ValueError("Inconsistent Docker image observation")
        results[image_id] = (size, not tags and not digests and trial or None)
    if set(results) != set(images) - absent:
        raise ValueError("Incomplete image inspection")
    return results


def _containers(owner):
    scopes = set()
    for directory in (owner.root, owner.pending):
        for path in directory.iterdir():
            if INSTANCE.fullmatch(path.name):
                original = owner.root / path.name
                scopes.update((managed_scope(original, path.name), worker_scope(original, path.name)))
    found = _docker("ps", "--all", "--quiet", "--no-trunc", "--filter", "label=com.morningtider.sspks.worker").split()
    if any(not CONTAINER.fullmatch(x) for x in found):
        raise ValueError("Invalid Docker container ID")
    items = []
    for start in range(0, len(found), _BATCH):
        batch = found[start:start + _BATCH]
        pending = set(batch)
        data = _docker("container", "inspect", "--format", _CONTAINER_FORMAT, *batch)
        for line in data.splitlines():
            container, image, state, scope, project, task, role = json.loads(line)
            pending.remove(container)
            if scope not in scopes:
                continue
            if (not IMAGE_ID.fullmatch(image)
                    or state not in ("created", "restarting", "running", "removing", "paused", "exited", "dead")):
                raise ValueError("Invalid Docker container state")
            items.append(dict(id=container, imageId=image, state=state,
                              projectId=project if IDENTIFIER.fullmatch(project or "") else None,
                              taskId=task if IDENTIFIER.fullmatch(task or "") else None,
                              role=role if role in ("builder", "step") else "step"))
        if pending:
            raise ValueError("Incomplete container inspection")
    return items


def _owned(owner, item, trial):
    member = item.get("member")
    return (isinstance(trial, str) and bool(IDENTIFIER.fullmatch(trial)) and trial == item.get("trial")
            and isinstance(member, str) and bool(INSTANCE.fullmatch(member))
            and item.get("scope") == managed_scope(owner.root / member, member)
            and item["reference"] == item["imageId"] and len(item["projectIds"]) == 1
            and not item.get("truncated") and not item.get("builder"))


def payload(sample):
    """Send one atomic snapshot. Bound the wire size independently of Docker's inspection batches."""
    raw = json.dumps(sample, separators=(",", ":"))
    if len(raw) <= 48 * 1024:
        return raw
    if len(raw) <= _MAX_REPORT:
        compressed = "gzip:" + base64.b64encode(gzip.compress(raw.encode("ascii"), compresslevel=1)).decode("ascii")
        if len(compressed) <= 1024 * 1024:
            return compressed
    return json.dumps(dict(sampledAt=sample["sampledAt"], status="PARTIAL", containers=[], images=[], cacheBytes=None))


def sample(owner):
    """Report no command lines, mount paths, tags, environment variables or arbitrary labels."""
    result = dict(sampledAt=now(), containers=[], images=[], cacheBytes=None, status="READY")
    try:
        result["containers"] = _containers(owner)
        result["cacheBytes"] = usage_bytes()
        entries = [p for p in _receipts().iterdir() if CONTAINER.fullmatch(p.name)]
        backups = backup_root()
        attached = {container["imageId"] for container in result["containers"]}
        for start in range(0, len(entries), _BATCH):
            items = [_read(entry) for entry in entries[start:start + _BATCH]]
            current = _inspect([item["imageId"] for item in items])
            for item in items:
                image_id = item["imageId"]
                size, trial = current.get(image_id, (None, None))
                backup = backups / (image_id[7:] + ".tar")
                try:
                    archive = backup.lstat()
                    backup_bytes = archive.st_size if stat.S_ISREG(archive.st_mode) else None
                except FileNotFoundError:
                    if size is None and image_id not in attached and not item.get("builder"):
                        continue  # Keep the receipt on disk in case the image reappears.
                    backup_bytes = 0
                result["images"].append(dict(imageId=image_id, bytes=size, backupBytes=backup_bytes,
                                             projectIds=item["projectIds"], reference=item["reference"],
                                             builder=bool(item.get("builder")), incompleteHistory=bool(item.get("truncated")),
                                             lastUsedAt=item["lastUsedAt"], managed=_owned(owner, item, trial)))
    except _ERRORS:
        result["status"] = "UNAVAILABLE"
    return result


def reclaim(owner, command):
    """Re-check server intent, local use, all pool workspaces and the engine before a non-forced removal."""
    image = command.get("imageId")
    reply = dict(id=command.get("id"), imageId=image, state="BLOCKED")
    expires = command.get("expiresAt")
    if (type(expires) is not int or not now() < expires <= now() + 30000
            or not isinstance(image, str) or not IMAGE_ID.fullmatch(image) or command.get("reference") != image
            or image == os.getenv("SPK_BUILDKIT_IMAGE")
            or not isinstance(reply["id"], str) or not IDENTIFIER.fullmatch(reply["id"]) or not managed()):
        return reply
    try:
        with ExitStack() as locks:
            for directory in (owner.root, owner.pending):
                for path in directory.iterdir():
                    if INSTANCE.fullmatch(path.name):
                        locks.enter_context(owner.locked_workspace(path))
            entry = _receipts() / image[7:]
            handle = lease(entry)
            if not handle:
                return reply
            locks.enter_context(handle)
            item = _read(entry)
            if "lastUsedAt" in command and command["lastUsedAt"] != item["lastUsedAt"]:
                return reply
            if item["lastUsedAt"] > now() - _RETENTION or os.path.lexists(backup_root() / (entry.name + ".tar")):
                return reply
            if _docker("ps", "--all", "--quiet", "--filter", "ancestor=" + image, timeout=2).strip():
                return reply
            if not _owned(owner, item, _inspect([image]).get(image, (None, None))[1]) or now() >= expires:
                return reply
            _docker("image", "rm", "--no-prune", image, timeout=5)
            entry.unlink()
            reply["state"] = "SUCCEEDED"
    except (FileNotFoundError, BlockingIOError, ValueError):
        pass
    except _ERRORS:
        reply["state"] = "FAILED"
    return reply
