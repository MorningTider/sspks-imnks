#!/usr/bin/env python3
"""Declarative PostgreSQL migration gate. Run on the trusted worker host, never inside a source build."""
import argparse
from contextlib import contextmanager
import hashlib
import json
import os
from pathlib import Path
import re
import secrets
import signal
import subprocess
import sys
import tarfile
import tempfile
import time


HERE = Path(__file__).resolve().parent
PROBE = HERE / "native_probe.py"
INSTALLED = (HERE / "upgrade-contracts.json").exists()
WORKER = HERE if INSTALLED else HERE.parent.parent / "worker"
RESOURCE = HERE if INSTALLED else HERE.parent.parent / "server/src/main/resources"
CONTRACTS = json.loads((RESOURCE / "upgrade-contracts.json").read_bytes())
PROFILES = json.loads((WORKER / "acceptance-extensions.json").read_bytes())["migrations"]


class Refused(Exception):
    """Only fixed diagnostics may reach the build log."""


def require(condition, message):
    if not condition:
        raise Refused(message)


def configure(package):
    """Each invocation loads a fresh module for its installed, trusted contract."""
    global CONTRACT, PROFILE, INVENTORY, META, REPORT, DB, PACKAGE
    require(package in CONTRACTS, "unknown migration profile")
    PACKAGE = package
    CONTRACT = CONTRACTS[package]
    PROFILE = PROFILES[CONTRACT["verifier"]]
    INVENTORY, META, REPORT = (CONTRACT[key] for key in ("inventory", "metadata", "receipt"))
    DB = PROFILE["database"]
    require(re.fullmatch(r"[a-z_][a-z0-9_]{0,62}", DB), "invalid scratch database")
    require(PROFILE["postgresMajor"] == CONTRACT["requirements"]["postgresMajor"], "database version mismatch")
    require(PROFILE["protection"]["requiredEntries"] and PROFILE["protection"]["response"],
            "incomplete backup verification")


if len(CONTRACTS) == 1:
    configure(next(iter(CONTRACTS)))


def sha(path):
    value = hashlib.sha256()
    with path.open("rb") as stream:
        for block in iter(lambda: stream.read(1024 * 1024), b""):
            value.update(block)
    return value.hexdigest()


def inventory(root):
    files = {}
    for path in root.rglob("*"):
        name = path.relative_to(root).as_posix()
        if path.is_symlink():
            link = os.readlink(path)
            require(not os.path.isabs(link) and name not in (META, INVENTORY, REPORT), "invalid payload link")
            path.resolve(strict=True).relative_to(root)
            files[name] = {"link": link}
        elif path.is_file():
            if name not in (META, INVENTORY, REPORT):
                files[name] = {"sha256": sha(path), "bytes": path.stat().st_size,
                               "executable": bool(path.stat().st_mode & 0o111)}
        else:
            require(path.is_dir(), "invalid payload file type")
    return files


def migrations(root):
    folder = root / CONTRACT["migrations"]
    hashes = {}
    fingerprint = hashlib.sha256()
    for path in sorted(folder.rglob("*")):
        require(not path.is_symlink(), "linked migration")
        if path.is_file():
            digest = sha(path)
            hashes[path.relative_to(folder).as_posix()] = digest
            fingerprint.update(path.relative_to(root).as_posix().encode() + b"\0" + bytes.fromhex(digest))
    entries = json.loads((folder / "meta/_journal.json").read_bytes())["entries"]
    require(isinstance(entries, list) and entries, "empty migration journal")
    rows = []
    names = set()
    last_time = last_index = -1
    for entry in entries:
        name, stamp, index = entry["tag"], entry["when"], entry["idx"]
        require(re.fullmatch(r"[A-Za-z0-9_-]+", name) and name not in names and
                type(stamp) is int and type(index) is int and stamp > last_time and index > last_index,
                "invalid migration journal order")
        names.add(name)
        last_time, last_index = stamp, index
        rows.append(hashes[name + ".sql"] + "|" + str(stamp))
    require({name + ".sql" for name in names} == {p for p in hashes if p.endswith(".sql")},
            "unjournaled migration SQL")
    return {"entries": entries, "ledger": rows, "files": hashes, "fingerprint": fingerprint.hexdigest()}


def verify_source(root, source, migration_files):
    archive = root / PROFILE["sourceArchive"]
    record = json.loads((root / PROFILE["sourceRecord"]).read_bytes())
    require(record["sourceCommit"] == source and record["sourceArchiveSha256"] == sha(archive) and
            all(record[k] == v and type(record[k]) is type(v) for k, v in PROFILE["sourceChecks"].items()),
            "source provenance mismatch")
    prefix = PROFILE["sourceMigrations"] + "/"
    expected = {prefix + name: digest for name, digest in migration_files.items()}
    for name in PROFILE["tools"]:
        expected[PROFILE["sourceTools"] + "/" + name] = sha(root / name)
    with tarfile.open(archive, "r:") as tar:
        require(tar.pax_headers.get("comment") == source, "Git archive commit mismatch")
        for member in tar:
            if member.isdir():
                continue
            if member.name.startswith(prefix) or member.name in expected:
                require(member.isfile() and member.size < 32 * 1024 * 1024 and
                        hashlib.sha256(tar.extractfile(member).read()).hexdigest() == expected.pop(member.name, None),
                        "migration or lifecycle file differs from Git archive")
    require(not expected, "source archive lacks migration or lifecycle files")


def package(root, candidate=False, *, delivery=False):
    files = inventory(root)
    meta = json.loads((root / META).read_bytes())
    require(re.fullmatch("[a-f0-9]{40}", meta["sourceCommit"]) and
            re.fullmatch(PROFILE["versionPattern"], meta["packageVersion"]), "invalid package identity")
    require(files[PROFILE["program"]]["executable"] and all(files[p]["bytes"] for p in PROFILE["requiredFiles"]), "missing runtime inputs")
    data = migrations(root)
    require(meta["applicationMigrationSha256"] == data["fingerprint"] and
            meta["schemaUpgradePolicySha256"] == sha(root / CONTRACT["policy"]) and
            meta["controllerSha256"] == sha(root / PROFILE["controller"]), "package digests mismatch")
    verify_source(root, meta["sourceCommit"], data["files"])
    if candidate:
        require(not (root / REPORT).exists() and "schemaUpgradeAcceptanceSha256" not in meta,
                "candidate already carries upgrade evidence")
    if delivery:
        receipt = root / REPORT
        require(meta.get("schemaUpgradeAcceptanceSha256") == (sha(receipt) if receipt.is_file() else None),
                "delivered receipt digest mismatch")
    if candidate or delivery:
        require(meta["payloadInventorySha256"] == sha(root / INVENTORY) and
                json.loads((root / INVENTORY).read_bytes()) == {"files": files}, "final inventory mismatch")
    data["meta"] = meta
    data["filesSha256"] = hashlib.sha256(json.dumps(files, sort_keys=True).encode()).hexdigest()
    return data


def version(value):
    return tuple(int(n) for n in re.split(r"[.-]", value))


def check_pair(previous, target):
    require(version(previous["meta"]["packageVersion"]) < version(target["meta"]["packageVersion"]),
            "previous package must be older")
    count = len(previous["ledger"])
    require(previous["entries"] == target["entries"][:count] and previous["ledger"] == target["ledger"][:count],
            "SQL, timestamps or journal history changed")


def select_sources(roots, target):
    # Every supplied history must match. For identical schemas exercise the latest released build.
    selected = {}
    for root in roots:
        previous = package(root)
        check_pair(previous, target)
        key = previous["fingerprint"]
        if key in selected:
            prior = selected[key][1]
            old = version(prior["meta"]["packageVersion"])
            proposed = version(previous["meta"]["packageVersion"])
            require(old != proposed or previous == prior, "ambiguous previous package")
            if proposed <= old:
                continue
        selected[key] = root, previous
    return [selected[key] for key in sorted(selected)]


def local_docker_host():
    # DOCKER_HOST comes from the trusted worker, not from the recipe or the payload.
    host = os.environ.get("DOCKER_HOST", "unix:///var/run/docker.sock")
    address = host[len("unix://"):]
    require(host.startswith("unix:///") and not address.startswith("//") and
            all(part not in ("", ".", "..") for part in address.split("/")[1:]) and
            not re.search(r"[?#%\x00-\x1f\x7f]", address), "require an absolute local Docker Unix socket")
    return host


def docker(*args, data=None, timeout=45, status=0, env=None):
    # Do not inherit Docker contexts, TLS settings, proxies or build variables.
    client_env = {key: os.environ[key] for key in ("PATH", "HOME") if key in os.environ}
    if env:
        client_env["POSTGRES_PASSWORD"] = env["POSTGRES_PASSWORD"]
    result = subprocess.run(["docker", "--host", local_docker_host(), *args], input=data,
                            env=client_env, text=True, capture_output=True, timeout=timeout,
                            start_new_session=args[0] == "rm")
    if result.returncode != status:
        if re.fullmatch(r"(not-isolated|arguments|service-exit|health-timeout|http-\d+|invalid-book|content|"
                        r"backup-(directory|file|permissions|pointer|contents)|service-config|upgrade-receipt|"
                        r"stale-result|dsm-log|lifecycle-(start|stop|status|preupgrade|postupgrade)|"
                        r"protection-(preupgrade|postupgrade|capture|check|cleanup|retained)|"
                        r"range|not-clean|login|new-import|probe-failed|probe-[A-Za-z]+-\d+)", result.stderr.strip()):
            raise Refused("isolated application probe failed: " + result.stderr.strip())
        raise Refused("isolated Docker step failed: " + args[0] + " (exit " + str(result.returncode) + ")")
    return result.stdout.strip()


def verify_image(image, amd64=False):
    require(re.fullmatch("sha256:[a-f0-9]{64}", image), "use a reviewed local image ID")
    info = docker("image", "inspect", "--format", "{{.Id}} {{.Os}}/{{.Architecture}}", image).split()
    require(info[0] == image and info[1] in (["linux/amd64"] if amd64 else ["linux/amd64", "linux/arm64"]),
            "incompatible local image")


@contextmanager
def cancel_on_term():
    def stop(signum, frame):
        signal.signal(signal.SIGTERM, signal.SIG_IGN)
        raise SystemExit(128 + signum)

    original = signal.signal(signal.SIGTERM, stop)
    try:
        yield
    finally:
        signal.signal(signal.SIGTERM, original)


@contextmanager
def defer_term():
    # Retain the exact container ID before unwinding, including a group SIGTERM during create.
    original = signal.pthread_sigmask(signal.SIG_BLOCK, {signal.SIGTERM})
    try:
        yield
    finally:
        signal.pthread_sigmask(signal.SIG_SETMASK, original)


@contextmanager
def container(*args, env=None, scratch="/tmp:rw,nosuid,nodev,size=512m"):
    ident = None
    try:
        with defer_term():
            result = docker("create", "--rm", "--pull=never", "--read-only", "--cap-drop=ALL",
                            "--security-opt=no-new-privileges", "--pids-limit=256", "--memory=3g",
                            "--tmpfs", scratch, *args, env=env)
            require(re.fullmatch("[a-f0-9]{64}", result), "invalid disposable container identity")
            ident = result
        docker("start", ident)
        yield ident
    finally:
        if ident:
            with defer_term():
                docker("rm", "--force", "--volumes", ident)


def sql(pg, statement, database=None):
    return docker("exec", "-i", pg, "psql", "-XqAt", "-v", "ON_ERROR_STOP=1", "-U", "postgres",
                  "-d", database or DB, data=statement)


def initialize(pg, password):
    for _ in range(60):
        if docker("exec", pg, "sh", "-c", "pg_isready -h 127.0.0.1 -U postgres -q && echo yes || echo no") == "yes":
            break
        time.sleep(1)
    require(sql(pg, "SELECT current_setting('server_version_num')::int / 10000;", "postgres") == str(PROFILE["postgresMajor"]),
            "incorrect database major version")
    require(sql(pg, "SELECT count(*) FROM pg_available_extensions WHERE name IN "
                "('uuid-ossp','pg_trgm','unaccent','vector');", "postgres") == "4",
            "PostgreSQL image must include uuid-ossp, pg_trgm, unaccent and vector")
    sql(pg, f"CREATE ROLE probe LOGIN PASSWORD '{password}'; CREATE DATABASE {DB} OWNER probe;", "postgres")
    sql(pg, "CREATE EXTENSION vector;")


def ledger(pg, expected):
    rows = sql(pg, "SELECT hash,created_at::text FROM drizzle.__drizzle_migrations "
                   f"ORDER BY created_at::bigint,id LIMIT {len(expected) + 1};").splitlines()
    require(rows == expected, "database migration ledger mismatch")


def interrupt(pg, last_hash):
    # A sequence increment survives the failed transaction and proves the intended fault was reached.
    sql(pg, f"""
        CREATE SEQUENCE public.acceptance_fault;
        GRANT USAGE ON SEQUENCE public.acceptance_fault TO probe;
        CREATE FUNCTION public.interrupt_upgrade() RETURNS trigger LANGUAGE plpgsql AS $$
        BEGIN
            PERFORM nextval('public.acceptance_fault');
            RAISE EXCEPTION 'intentional upgrade interruption';
        END $$;
        CREATE TRIGGER acceptance_fault BEFORE INSERT ON drizzle.__drizzle_migrations
        FOR EACH ROW WHEN (NEW.hash = '{last_hash}') EXECUTE FUNCTION public.interrupt_upgrade();
    """)


def verify_interruption(pg):
    require(sql(pg, "SELECT is_called FROM public.acceptance_fault;") == "t", "fault was not reached")
    sql(pg, """DROP TRIGGER acceptance_fault ON drizzle.__drizzle_migrations;
               DROP FUNCTION public.interrupt_upgrade(); DROP SEQUENCE public.acceptance_fault;""")


def run_pair(args, previous_root, previous, target, *, hooks=None):
    credentials = {key: secrets.token_hex(32) for key in ("db", "jwt", "key", "bootstrap")}
    credentials["password"] = "Verify9!" + secrets.token_hex(16)
    credentials.update(profile=PROFILE, package=PACKAGE)
    with container("--network", "none", "--user", "postgres", "--tmpfs",
                   "/var/lib/postgresql:rw,nosuid,nodev,size=1800m,mode=1777", "--tmpfs",
                   "/var/run/postgresql:rw,nosuid,nodev,size=16m,mode=1777",
                   "-e", "POSTGRES_PASSWORD", "-e", "PGDATA=/var/lib/postgresql/probe",
                   "--entrypoint", "timeout", args.pg_image, "2100", "docker-entrypoint.sh", "postgres",
                   env={"POSTGRES_PASSWORD": secrets.token_hex(32)}) as pg:
        initialize(pg, credentials["db"])
        mounts = []
        for root, dest in ((args.stage, "target"), (previous_root, "previous"), (PROBE, "probe.py"),
                           (WORKER / "sspks_probe_http.py", "sspks_probe_http.py")):
            require("," not in str(root), "unexpected mount name")
            mounts += ["--mount", f"type=bind,src={root},dst=/{dest},readonly"]
        if hooks:
            require("," not in str(hooks), "unexpected mount name")
            mounts += ["--mount", f"type=bind,src={hooks},dst=/hooks,readonly",
                       "--mount", f"type=bind,src={hooks}/python3,dst=/usr/bin/python3,readonly"]
            credentials.update(previousDigest=previous["fingerprint"], targetDigest=target["fingerprint"],
                               previousCount=len(previous["ledger"]), targetCount=len(target["ledger"]),
                               sourceCommit=target["meta"]["sourceCommit"])
            if args.protection_scripts:
                mounts += ["--mount", f"type=bind,src={args.protection_scripts},dst=/protection,readonly"]
                credentials["protectionVersion"] = target["meta"]["packageVersion"]
        with container("--network", "container:" + pg, "--platform", "linux/amd64",
                       "--user", f"{os.getuid() or 1000}:{os.getgid() or 1000}", *mounts,
                       "--entrypoint", "python3", args.runner_image, "-IBS", "-c", "import time; time.sleep(1800)") as app:
            def execute(action, root, status=0):
                print(f"{PACKAGE} {previous['meta']['packageVersion']} {action} {root} expected={status}",
                      file=sys.stderr, flush=True)
                result = docker("exec", "-i", app, "python3", "-IBS", "/probe.py", action, root,
                                data=json.dumps(credentials), status=status, timeout=660 if hooks else 420)
                if action in ("preupgrade", "retry"):
                    require(result in ("rosetta-supervise", "native-start"), "missing application start evidence")
                    print(f"{PACKAGE} {root} startup={result} health, login, import and read passed",
                          file=sys.stderr, flush=True)

            execute("migrate", "previous")
            ledger(pg, previous["ledger"])
            if hooks:
                execute("preupgrade", "previous")
                ledger(pg, previous["ledger"])
                for action in ("postupgrade", "retry"):
                    execute(action, "target")
                    ledger(pg, target["ledger"])
                if args.protection_scripts:
                    print(f"{PACKAGE} upgrade protection and backup cleanup passed", file=sys.stderr, flush=True)
                return
            execute("http", "previous")
            interrupted = len(previous["ledger"]) < len(target["ledger"])
            if interrupted:
                interrupt(pg, target["ledger"][-1].split("|")[0])
                execute("migrate", "target", 41)
                verify_interruption(pg)
                ledger(pg, previous["ledger"])
            for _ in range(2):
                execute("migrate", "target")
                ledger(pg, target["ledger"])
            execute("http", "target")
            ledger(pg, target["ledger"])
            return {"previousVersion": previous["meta"]["packageVersion"],
                    "previousMigrationSha256": previous["fingerprint"], "previousSourceCommit": previous["meta"]["sourceCommit"],
                    "previousFilesSha256": previous["filesSha256"], "previousCount": len(previous["ledger"]),
                    "targetCount": len(target["ledger"]), "interruptedRetry": interrupted}


def verify(args):
    require(not args.output.exists() and not args.output.is_symlink(), "output must be new")
    require(all(root not in args.output.parents for root in [args.stage, *args.previous_root]), "keep output outside payloads")
    target = package(args.stage, True)
    meta = target["meta"]
    require(meta["sourceCommit"] == args.source_commit and meta["packageVersion"] == args.package_version,
            "unexpected release identity")
    sources = select_sources(args.previous_root, target)
    counts = {previous["fingerprint"]: len(previous["ledger"]) for _, previous in sources}
    require(counts and min(counts.values()) < len(target["ledger"]), "need a real migration to exercise interruption")
    verify_image(args.pg_image)
    verify_image(args.runner_image, amd64=True)
    runs = []
    for root, previous in sources:
        runs.append(run_pair(args, root, previous, target))
        require(package(root) == previous, "previous payload changed during tests")
    require(package(args.stage, True) == target, "target changed during tests")
    require(any(run["interruptedRetry"] for run in runs), "interrupted migration not tested")
    report = {"kind": CONTRACT["kind"], "postgresMajor": PROFILE["postgresMajor"], "passed": True,
              "sourceCommit": args.source_commit, "packageVersion": args.package_version,
              "applicationMigrationSha256": target["fingerprint"], "payloadInventorySha256": meta["payloadInventorySha256"],
              "allowedPreviousMigrationSha256": sorted(counts), "previousMigrationCounts": counts,
              "checks": {"appendOnlySql": True, f"isolatedPg{PROFILE['postgresMajor']}Migration": True, "isolatedHttpImports": True,
                         "previousSchemaReviewed": True, "healthCheck": True,
                         "interruptedRetry": True},
              "evidence": {"pgImage": args.pg_image, "runnerImage": args.runner_image, "runs": runs}}
    with tempfile.TemporaryDirectory(dir=args.output.parent) as directory:
        result = Path(directory) / "report.json"
        result.write_text(json.dumps(report, indent=2, sort_keys=True) + "\n")
        os.link(result, args.output)


def stage_hooks(stage, hooks):
    # Copy only the two candidate hooks, never extract a source tree into a host directory.
    wanted = {"%s/%s" % (PROFILE["sourceHooks"], name): name for name in ("preupgrade", "postupgrade")}
    with tarfile.open(stage / PROFILE["sourceArchive"], "r:") as archive:
        for member in archive:
            if member.name in wanted:
                require(member.isfile() and 0 < member.size <= 1024 * 1024, "invalid upgrade hook")
                path = hooks / wanted[member.name]
                require(not path.exists(), "duplicate upgrade hook")
                path.write_bytes(archive.extractfile(member).read())
    require(all((hooks / name).is_file() for name in wanted.values()), "missing upgrade hook")
    # The pinned Python image uses /usr/local/bin. Supply DSM's interpreter path
    # as a read-only mount so the shell scripts run byte-for-byte as delivered.
    shim = hooks / "python3"
    shim.write_text('#!/bin/sh\nexec /usr/local/bin/python3 -IB "$@"\n')
    shim.chmod(0o555)


def check_delivery(args):
    """Check the delivered receipt offline, then rehearse the real hooks on an isolated database."""
    target = package(args.stage, delivery=True)
    require(target["meta"]["sourceCommit"] == args.source_commit and
            target["meta"]["packageVersion"] == args.package_version, "unexpected release identity")
    sources = select_sources(args.previous_root, target)
    require(sources, "missing previous package")
    if args.protection_scripts:
        scripts = args.protection_scripts
        require("," not in str(scripts) and scripts.is_dir() and not scripts.is_symlink()
                and all((scripts / name).is_file() and not (scripts / name).is_symlink()
                        for name in ("sspks-upgrade", "sspks-original-start-stop-status")),
                "invalid upgrade protection scripts")
    verify_image(args.pg_image)
    verify_image(args.runner_image, amd64=True)
    receipt = args.stage / REPORT
    for previous, prior in sources:
        mounts = []
        for root, dest in ((args.stage, "target"), (previous, "previous")):
            require("," not in str(root), "unexpected mount name")
            mounts.extend(("--mount", f"type=bind,src={root},dst=/{dest},readonly"))
        with container("--network", "none", "--platform", "linux/amd64",
                       "--user", f"{os.getuid() or 1000}:{os.getgid() or 1000}", *mounts,
                       "--entrypoint", "python3", args.runner_image, "-IBS", "-c", "import time; time.sleep(180)") as app:
            result = docker("exec", app, "python3", "-IBS", "/target/" + CONTRACT["policy"],
                            "--root", "/target", "--previous-root", "/previous", timeout=120)
        outcome = json.loads(result)
        require(outcome["packageCheckPassed"] is True and outcome["databaseChecked"] is False and
                outcome["schemaUpgradeEvidence"] is receipt.is_file() and
                outcome["previousMigrationSha256"] == prior["fingerprint"] and
                outcome["applicationMigrationSha256"] == target["fingerprint"] and
                outcome["previousMigrations"] == len(prior["ledger"]) and
                outcome["targetMigrations"] == len(target["ledger"]), "packaged upgrade policy rejected evidence")
    with tempfile.TemporaryDirectory() as directory:
        hooks = Path(directory).resolve()
        stage_hooks(args.stage, hooks)
        for previous, prior in sources:
            run_pair(args, previous, prior, target, hooks=hooks)
            require(package(previous) == prior, "previous payload changed during tests")
    require(package(args.stage, delivery=True) == target, "target changed during tests")


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--stage", required=True, type=Path)
    parser.add_argument("--package", choices=CONTRACTS, required=len(CONTRACTS) != 1)
    parser.add_argument("--previous-root", required=True, type=Path, action="append")
    parser.add_argument("--output", type=Path)
    parser.add_argument("--check-delivery", action="store_true")
    parser.add_argument("--protection-scripts", type=Path)
    for option in ("source-commit", "package-version", "pg-image", "runner-image"):
        parser.add_argument("--" + option, required=True)
    args = parser.parse_args()
    try:
        if args.package:
            configure(args.package)
        args.stage = args.stage.resolve(strict=True)
        args.previous_root = [path.resolve(strict=True) for path in args.previous_root]
        if args.protection_scripts:
            require(args.check_delivery, "upgrade protection requires delivery check")
            args.protection_scripts = args.protection_scripts.absolute()
        with cancel_on_term():
            if args.check_delivery:
                check_delivery(args)
            elif args.output is not None:
                args.output = args.output.parent.resolve(strict=True) / args.output.name
                verify(args)
            else:
                parser.error("--output is required when producing evidence")
    except Refused as error:
        raise SystemExit(str(error)) from None
    except (OSError, KeyError, TypeError, ValueError, tarfile.TarError, subprocess.SubprocessError):
        raise SystemExit("invalid or unavailable upgrade inputs, Docker runtime or test output") from None


if __name__ == "__main__":
    main()
