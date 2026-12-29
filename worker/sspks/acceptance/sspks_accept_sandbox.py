"""The trusted parent owns Docker. The disposable child has only read-only package mounts."""
from __future__ import annotations

import json
import os
from pathlib import Path
import re
import sys
import time


def inside(*, candidate):
    import importlib.util
    live = {flag.parent.name for flag in Path("/sys/class/net").glob("*/flags")
            if int(flag.read_text().strip(), 16) & 1}
    if (os.geteuid() == 0 or live != {"lo"} or not Path("/.dockerenv").exists()
            or os.environ.get("SSPKS_TEST") != "isolated"):
        raise SystemExit(1)
    os.umask(0o077)
    spec = importlib.util.spec_from_file_location("runtime", "/runtime.py")
    module = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(module)
    state = Path("/tmp/state")
    state.mkdir()
    input_data = json.loads(sys.stdin.buffer.read(128 * 1024))
    result = os.dup(1)
    with open(os.devnull, "wb") as sink:
        os.dup2(sink.fileno(), 1)
        os.dup2(sink.fileno(), 2)
        rows = module.run(input_data, state, candidate=candidate)
    with os.fdopen(result, "w") as stream:
        json.dump(rows, stream, ensure_ascii=False)


def decode(raw, plan, *, candidate=False):
    from sspks.acceptance.sspks_accept_runtime import (
        CANDIDATE_SUCCESS, FAILURE, MISSING_HOOKS, STAGE_LABELS, SUCCESS, candidate_checks,
    )

    if len(raw) > 128 * 1024:
        raise ValueError("invalid-report")
    checks = json.loads(raw)
    success = CANDIDATE_SUCCESS if candidate else SUCCESS
    allowed = set(candidate_checks(plan)) if candidate else (
        set(SUCCESS) | {"api." + step["id"] for step in plan.get("checks", [])})
    done, retry = set(), None
    for item in checks:
        key, status = item["id"], item["status"]
        if key not in allowed or key in done or status not in {"PASSED", "FAILED", "UNCOVERED", "SKIPPED"}:
            raise ValueError("invalid-report")
        done.add(key)
        if status == "FAILED":
            # Only the trusted parent supplies human-readable text. Never echo child output.
            stage = item.pop("stage", None)
            if stage is not None and (not isinstance(stage, str) or stage not in STAGE_LABELS):
                raise ValueError("invalid-report")
            label = STAGE_LABELS[stage] + " · " if stage else ""
            item["detail"] = label + FAILURE[key.split(".")[0]]
        elif status == "PASSED":
            item["detail"] = success.get(key, "接口响应符合预期")
        elif status == "SKIPPED":
            item["detail"] = "前序检查未完成"
        elif candidate:
            item["detail"] = MISSING_HOOKS[key]
        elif item["detail"] not in {"旧版未产生可恢复的文件", "未指定监听端口", "未指定端口或健康检查路径",
                                    "未指定持久化路径", "未指定 SQLite 数据库", "没有可执行的接口步骤"}:
            item["detail"] = "未取得足够的运行证据"
        code = item.pop("code", None)
        if status == "FAILED" and code in {"PORT_BUSY", "START_TIMEOUT", "READY_TIMEOUT"}:
            retry = code
        if set(item) != {"id", "status", "detail"}:
            raise ValueError("invalid-report")
    if done != allowed:
        raise ValueError("incomplete-report")
    return checks, retry


class RunnerUnavailable(ValueError):
    """Do not start a container with a mutable or mismatched runner."""


def runner_image(gate, architecture, package):
    from sspks.acceptance.sspks_app_probe import RUNNER, active_extensions
    from sspks.config.registry import acceptance_runners

    platform = "linux/" + architecture
    try:
        spec = acceptance_runners().get(platform)
        profile = active_extensions().get(package, {})
        if not spec and profile.get("platform", "linux/amd64") == platform and profile.get("runnerImage"):
            spec = {"imageId": profile["runnerImage"]}
        # Existing amd64 installations may already have the original local image ID.
        if not spec and architecture == "amd64":
            try:
                if gate.docker("image", "inspect", "--format", "{{.Id}} {{.Os}}/{{.Architecture}}",
                               RUNNER) == RUNNER + " " + platform:
                    return RUNNER
            except gate.Refused:
                pass
            spec = {"manifest": RUNNER}
        if not spec:
            raise RunnerUnavailable()
        return resolve_runner(gate, platform, spec)
    except (OSError, ValueError, gate.Refused) as error:
        raise RunnerUnavailable() from error


def resolve_runner(gate, platform, spec):
    # Docker's local config ID and the registry manifest digest are different identities.
    if "manifest" not in spec:
        image = spec["imageId"]
        if gate.docker("image", "inspect", "--format", "{{.Id}} {{.Os}}/{{.Architecture}}",
                       image) != image + " " + platform:
            raise RunnerUnavailable()
        return image
    manifest = spec["manifest"]
    reference = "docker.io/library/python@" + manifest

    def inspect():
        return gate.docker("image", "inspect", "--format",
                           "{{.Id}} {{.Os}}/{{.Architecture}} {{json .RepoDigests}}", reference)

    try:
        raw = inspect()
    except gate.Refused:
        gate.docker("pull", "--platform", platform, reference, timeout=120)
        raw = inspect()
    image, actual, sources = raw.split(maxsplit=2)
    digests = json.loads(sources)
    accepted = {name + "@" + manifest for name in ("python", "library/python", "docker.io/library/python")}
    if (not re.fullmatch(r"sha256:[a-f0-9]{64}", image) or actual != platform
            or ("imageId" in spec and image != spec["imageId"]) or not isinstance(digests, list)
            or not any(isinstance(name, str) and name in accepted for name in digests)):
        raise RunnerUnavailable()
    return image


def run(gate, plan, previous, target, work, architecture):
    from sspks.acceptance.sspks_accept_runtime import candidate_checks
    from sspks.acceptance.sspks_app_probe import mount
    from sspks.acceptance.sspks_accept_services import dependencies

    here = Path(__file__).resolve().parent
    image = runner_image(gate, architecture, plan["packageId"])
    uid, gid = os.getuid() or 1000, os.getgid() or 1000
    shim = work / "interpreter"
    shim.write_text('#!/bin/sh\nexec /usr/local/bin/python3 -IB "$@"\n')
    shim.chmod(0o555)
    options = ["--network", "none", "--init", "--cpus=2", "--log-driver=none", "--platform", "linux/" + architecture, "--user", f"{uid}:{gid}",
               "--tmpfs", "/var/packages:rw,nosuid,nodev,noexec,mode=1777,size=16m", "--env", "SSPKS_TEST=isolated"]
    options.extend(mount(target / "payload", "/target"))
    options.extend(mount(target / "scripts", "/target-scripts"))
    options.extend(mount(shim, "/usr/bin/python3"))
    options.extend(mount(here / "sspks_accept_runtime.py", "/runtime.py"))
    options.extend(mount(Path(__file__), "/gate.py"))
    started = time.monotonic()

    def execute(*, candidate):
        with gate.container(*options, "--entrypoint", "/bin/sleep", image, "885",
                            scratch="/tmp:rw,nosuid,nodev,exec,mode=1777,size=1536m") as container:
            with dependencies(gate, container, plan.get("services", []), snapshots=not candidate) as (env, records):
                raw = gate.docker("exec", "-i", container, "/usr/local/bin/python3", "-IBS", "/gate.py",
                                  "--candidate" if candidate else "--inside",
                                  timeout=max(1, int(840 - (time.monotonic() - started))),
                                  data=json.dumps(dict(plan, serviceEnv=env), ensure_ascii=False))
                checks, retry = decode(raw, plan, candidate=candidate)
        if records and not candidate:
            checks.extend(records)
            checks.append({"id": "services", "status": "PASSED", "detail": "临时服务已完成独立读写检查"})
        return checks, retry

    fresh = []
    if candidate_checks(plan):
        fresh, retry = execute(candidate=True)
        if any(item["status"] != "PASSED" for item in fresh):
            return fresh, retry
    options.extend(mount(previous / "payload", "/previous"))
    options.extend(mount(previous / "scripts", "/previous-scripts"))
    checks, retry = execute(candidate=False)
    return fresh + checks, retry


if __name__ == "__main__" and sys.argv[1:] in (["--inside"], ["--candidate"]):
    inside(candidate=sys.argv[1] == "--candidate")
