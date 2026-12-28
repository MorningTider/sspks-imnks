"""Offline regression for legacy file and script backup policies, using only scratch data."""

import argparse
import hashlib
import json
import os
from pathlib import Path
import subprocess
import sys
import tarfile
import tempfile
from unittest.mock import patch

ROOT = Path(__file__).resolve().parents[2]
sys.path.insert(0, str(ROOT / "worker"))
sys.path.insert(0, str(ROOT / "deploy" / "tools"))
from sspks_lifecycle_migration import draft_for, read_json, render_hooks, require, select_revision
from sspks.upgrade import sspks_upgrade as upgrade
from tests.test_build_worker import worker, write_entry
from tests.test_container_recipes import elf_fixture


PACKAGE = "offline-fixture"
VERSION = "2.0-1"


def migrate(policy, architecture):
    info = f'package="{PACKAGE}"\nversion="{VERSION}"\narch="{architecture}"\n'
    script = "#!/bin/sh\nexit 0\n"
    revision = select_revision({
        "id": "previous", "projectId": "fixture", "approvedBy": "fixture",
        "template": "package", "schemaVersion": 1, "stages": [],
        "packageInfo": info, "serviceScript": script, "preUpgrade": script,
        "postUpgrade": script, "cleanupAfterUpgrade": True,
    }, "fixture", "previous")
    try:
        render_hooks(dict(revision, upgradePolicy=None), None)
    except ValueError as error:
        require("缺少升级策略" in str(error), "unexpected rejection")
    else:
        raise AssertionError("unsafe legacy revision accepted")
    draft = draft_for(revision, PACKAGE, policy, True)
    require("approvedBy" not in draft and "id" not in draft, "copied approval")
    render_hooks(draft, None)
    return dict(draft, id="new")


def build_twice(root, policy, platform, architecture, machine):
    profile = migrate(policy, architecture)
    source = root / "application.tar.gz"
    with tarfile.open(source, "w:gz") as bundle:
        write_entry(bundle, "bin/fixture", elf_fixture(machine), mode=0o755)
    digest = hashlib.sha256(source.read_bytes()).hexdigest()
    source.rename(root / f"{digest}.tar.gz")
    task = {"id": "fixture", "source": "WORKSPACE", "commitSha": "0" * 40,
            "pipelineRevisionId": profile["id"], "targetPlatform": platform}
    results = []
    with tempfile.TemporaryFile() as lock, patch("platform.machine", return_value="arm64"), patch.dict(
        os.environ, clear=True, HOME=str(root), PATH=os.defpath, SPK_BUILD_DEPENDENCY_ARCHIVES=str(root),
        SPK_WORKER_TARGET_PLATFORM=platform, SPK_WORKER_MIN_FREE_BYTES="1",
    ):
        for attempt in ("first", "again"):
            workspace = root / attempt
            workspace.mkdir()
            stages = []
            artifact, _ = worker.build(task, workspace, stages.append, lock.fileno(), profile,
                                       application_archive=digest)
            require("validate-spk" in stages, "missing SPK verification")
            results.append(hashlib.sha256(artifact.read_bytes()).digest())
    require(results[0] == results[1], "different SPKs")
    with tarfile.open(artifact) as package:
        compile(package.extractfile("scripts/sspks-upgrade").read(), "sspks-upgrade", "exec")
        for name in ("preupgrade", "postupgrade", "start-stop-status"):
            body = package.extractfile("scripts/" + name).read()
            subprocess.run(["/bin/sh", "-n"], input=body, check=True, capture_output=True)


def nested(field, value):
    for key in reversed(field.split(".")):
        value = {key: value}
    return json.dumps(value)


def script_copy(state, spec):
    if "archive" in spec:
        target = state / spec["archive"]
        with tarfile.open(target, "w") as bundle:
            for name in spec["requiredEntries"]:
                write_entry(bundle, name, b"fixture")
        return target
    target = upgrade.backup_parent(state, spec) / "new-copy"
    target.mkdir(parents=True)
    for name in spec["requiredEntries"]:
        (target / name).write_bytes(b"fixture")
    value = str(target.relative_to(state))
    if spec.get("pointerField"):
        value = nested(spec["pointerField"], value)
    (state / spec["pointer"]).write_text(value)
    return target


def lifecycle(state, policy, cleanup):
    state.mkdir()
    rules = policy.get("rules") or {}
    spec = rules.get("scriptBackup")
    keep = [state / "unrelated.backup"]
    for pattern in policy["paths"]:
        item = state / pattern.replace("*", "sample")
        keep.append(item if "*" in pattern else item / "data")
    for item in keep:
        item.parent.mkdir(parents=True, exist_ok=True)
        item.write_bytes(b"untouched")

    def run(action, version=VERSION):
        upgrade.lifecycle(state, PACKAGE, version, cleanup, action)

    with patch.dict(os.environ, clear=True), patch.object(upgrade, "POLICY", policy), \
            patch.object(upgrade, "preflight"), \
            patch.object(upgrade, "service_status", return_value=1) as status, \
            patch("http.client.HTTPConnection") as client, patch("time.sleep"):
        run("preupgrade")
        copies = list((state / upgrade.MANAGED).glob("*.tar"))
        require(len(copies) == int(bool(policy["paths"])), "unexpected managed copies")
        if spec:
            copies.append(script_copy(state, spec))
            run("capture")
        run("postupgrade")
        if cleanup:
            try:
                run("check")
            except ValueError as error:
                require("尚未就绪" in str(error), "unexpected startup error")
            else:
                raise AssertionError("failed startup accepted")
            run("check", "1.0-1")
            require(all(item.exists() for item in copies), "premature cleanup")
        status.return_value = 0
        response = client.return_value.getresponse.return_value
        response.status = int(rules.get("healthStatuses", "200")[:3])
        if rules.get("versionField"):
            value = VERSION.split("-")[0] if rules.get("versionMode") == "APPLICATION" else VERSION
            response.read.return_value = nested(rules["versionField"], value).encode()
        run("check")
        require(all(item.exists() != cleanup for item in copies), "backup policy mismatch")
        require(all(item.read_bytes() == b"untouched" for item in keep), "unexpected data change")
        require(not (state / upgrade.PENDING).exists(), "pending marker remains")


def verify(path):
    policy = read_json(path, 65536)
    upgrade.validate_policy(policy)
    rules = policy.get("rules") or {}
    require((policy["paths"] or rules.get("scriptBackup")) and not rules.get("database")
            and not rules.get("lifecycle"), "only legacy file and script backups supported")
    with tempfile.TemporaryDirectory() as temporary:
        root = Path(temporary)
        for cpu, architecture, machine in (("amd64", "x86_64", 62), ("arm64", "armv8", 183)):
            target = root / cpu
            target.mkdir()
            build_twice(target, policy, "linux/" + cpu, architecture, machine)
        lifecycle(root / "retain", policy, False)
        lifecycle(root / "cleanup", policy, True)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("policies", nargs="+", type=Path)
    failures = 0
    for index, path in enumerate(parser.parse_args().policies, 1):
        try:
            verify(path)
        except (ValueError, OSError, AssertionError, subprocess.SubprocessError) as error:
            failures += 1
            print(f"{index} FAIL ({type(error).__name__})")
        else:
            print(f"{index} PASS")
    return int(bool(failures))


if __name__ == "__main__":
    sys.exit(main())
