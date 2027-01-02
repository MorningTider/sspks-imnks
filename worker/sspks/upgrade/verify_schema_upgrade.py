#!/usr/bin/env python3
"""Declarative PostgreSQL migration gate. Run on the trusted worker host, never inside a source build."""
import argparse
from contextlib import contextmanager, ExitStack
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


ROOT = Path(__file__).resolve().parents[2]
if not __package__:
    sys.path.insert(0, str(ROOT))
from sspks.config.registry import load_config
from sspks.upgrade.sspks_upgrade_protocol import NativeUpgrade

PROBE = Path(__file__).with_name("native_probe.py")
WORKER = ROOT / "sspks/acceptance"
CONTRACTS, extensions = load_config()
PROFILES = extensions["migrations"]
PLATFORMS = ("linux/amd64", "linux/arm64")
HTTP_LABELS = frozenset()


class Refused(Exception):
    """Only fixed diagnostics may reach the build log."""


class RestartRefused(Refused):
    """The target was stopped, but its next startup or persistent data could not be verified."""


class BackupRefused(Refused):
    """Restart succeeded, but restoring the application and database was not proven."""


def require(condition, message):
    if not condition:
        raise Refused(message)


def relative_path(name):
    return isinstance(name, str) and not name.startswith("/") and all(
        part not in ("", ".", "..") for part in name.split("/"))


def configure(package):
    """A separately loaded verifier binds to one explicitly selected trusted contract."""
    global CONTRACT, PROFILE, INVENTORY, META, REPORT, DB, PACKAGE, PLATFORM, TABLE, COLUMNS, HTTP_LABELS
    require(package in CONTRACTS, "unknown migration profile")
    contract = CONTRACTS[package]
    profile = PROFILES[contract["verifier"]]
    database = profile["database"]
    require(re.fullmatch(r"[a-z_][a-z0-9_]{0,62}", database), "invalid scratch database")
    major = profile["postgresMajor"]
    require(type(major) is int and major > 0 and major == contract["requirements"]["postgresMajor"],
            "database version mismatch")
    declared = contract.get("checks")
    supported = {"appendOnlySql", "previousSchemaReviewed", f"isolatedPg{major}Migration",
                 "interruptedRetry", "isolatedHttpImports", "healthCheck"}
    require(isinstance(declared, list) and declared and all(isinstance(item, str) for item in declared)
            and len(set(declared)) == len(declared) and set(declared) <= supported,
            "invalid or unsupported migration checks")
    try:
        NativeUpgrade(profile["protection"])
    except ValueError:
        raise Refused("invalid native upgrade protocol") from None
    platform = profile["sourceChecks"]["platform"]
    require(platform in PLATFORMS, "unsupported application platform")

    journal = profile["journal"]
    paths = [contract[k] for k in ("migrations", "policy", "inventory", "metadata", "receipt")]
    paths.extend(profile[k] for k in ("sourceArchive", "sourceRecord", "sourceTools", "sourceHooks",
                                      "sourceMigrations", "program", "controller", "storage"))
    require(all(relative_path(path) for path in (*paths, *profile["tools"], *profile["requiredFiles"],
                                                  journal["path"])), "invalid migration profile path")
    require(re.fullmatch(r"\.[A-Za-z0-9]+", journal["suffix"]) and
            all(re.fullmatch(r"[A-Za-z_][A-Za-z0-9_]*", journal[k]) for k in ("entries", "name", "time", "index")) and
            len({journal[k] for k in ("name", "time", "index")}) == 3, "invalid journal format")
    ledger = profile["ledger"]
    require(all(re.fullmatch(r"[A-Za-z_][A-Za-z0-9_]{0,62}", ledger[k]) for k in
                ("schema", "table", "hash", "timestamp", "id")), "invalid ledger identifier")
    required, initialized = profile["extensions"], profile["initializeExtensions"]
    require(isinstance(required, list) and isinstance(initialized, list)
            and all(re.fullmatch(r"[A-Za-z_][A-Za-z0-9_-]{0,62}", ext) for ext in required)
            and len(set(required)) == len(required) and set(initialized) <= set(required),
            "invalid database extensions")
    require(isinstance(profile["secrets"], list) and all(re.fullmatch(r"[A-Za-z][A-Za-z0-9_]*", key)
            and key not in ("db", "password", "profile", "package") for key in profile["secrets"]),
            "invalid credential names")
    require(profile["protection"]["requiredEntries"] and profile["protection"]["response"],
            "incomplete backup verification")
    plan = profile["http"]
    require(plan["groups"]["seed"] and plan["groups"]["verify"] and plan["distinct"] in plan["preserve"],
            "incomplete HTTP verification")

    PACKAGE, CONTRACT, PROFILE, DB, PLATFORM = package, contract, profile, database, platform
    INVENTORY, META, REPORT = (contract[key] for key in ("inventory", "metadata", "receipt"))
    HTTP_LABELS = {"http-" + step["id"] for steps in plan["groups"].values() for step in steps
                   if re.fullmatch(r"[A-Za-z0-9_-]{1,64}", step.get("id", ""))}
    TABLE = '"{schema}"."{table}"'.format(**ledger)
    COLUMNS = {key: f'"{ledger[key]}"' for key in ("hash", "timestamp", "id")}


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
    journal = PROFILE["journal"]
    suffix = journal["suffix"]
    entries = json.loads((folder / journal["path"]).read_bytes())[journal["entries"]]
    require(isinstance(entries, list) and entries, "empty migration journal")
    rows = []
    names = set()
    last_time = last_index = -1
    for entry in entries:
        name, stamp, index = (entry[journal[k]] for k in ("name", "time", "index"))
        require(re.fullmatch(r"[A-Za-z0-9_-]+", name) and name not in names and
                type(stamp) is int and type(index) is int and stamp > last_time and index > last_index,
                "invalid migration journal order")
        names.add(name)
        last_time, last_index = stamp, index
        require(name + suffix in hashes, "missing migration SQL")
        rows.append(hashes[name + suffix] + "|" + str(stamp))
    require({name + suffix for name in names} == {p for p in hashes if p.endswith(suffix)},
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
    return {key: record[key] for key in PROFILE["sourceChecks"]}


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
    data["sourceChecks"] = verify_source(root, meta["sourceCommit"], data["files"])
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
        if result.stderr.strip() in HTTP_LABELS:
            raise Refused("isolated HTTP check failed: " + result.stderr.strip())
        if re.fullmatch(r"(not-isolated|arguments|service-exit|health-timeout|http-\d+|http-evidence|sample-state|"
                        r"backup-(directory|file|permissions|pointer|contents)|service-config|upgrade-receipt|"
                        r"stale-result|dsm-log|install-isolation|install-state|reinstall-receipt|"
                        r"lifecycle-(start|stop|status|preupgrade|postupgrade|(?:reinstall-)?(?:preinst|postinst))|"
                        r"protection-(preupgrade|postupgrade|capture|check|cleanup|retained)|"
                        r"identity-reused|probe-failed|probe-[A-Za-z]+-\d+)", result.stderr.strip()):
            raise Refused("isolated application probe failed: " + result.stderr.strip())
        raise Refused("isolated Docker step failed: " + args[0] + " (exit " + str(result.returncode) + ")")
    return result.stdout.strip()


def verify_image(image, amd64=False, *, platform=None):
    require(re.fullmatch("sha256:[a-f0-9]{64}", image), "use a reviewed local image ID")
    info = docker("image", "inspect", "--format", "{{.Id}} {{.Os}}/{{.Architecture}}", image).split()
    expected = "linux/amd64" if amd64 else platform
    require(len(info) == 2 and info[0] == image and info[1] in PLATFORMS
            and (expected is None or info[1] == expected),
            "incompatible local image")


def verify_images(args):
    require(args.pg_image == PROFILE["databaseImage"] and args.runner_image == PROFILE["runnerImage"],
            "images differ from trusted profile")
    verify_image(args.pg_image)
    verify_image(args.runner_image, platform=PLATFORM)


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
    major = sql(pg, "SELECT current_setting('server_version_num')::int / 10000;", "postgres")
    require(major == str(PROFILE["postgresMajor"]), "incorrect database major version")
    required = PROFILE["extensions"]
    if required:
        names = ",".join(f"'{name}'" for name in required)
        require(sql(pg, f"SELECT count(*) FROM pg_available_extensions WHERE name IN ({names});",
                    "postgres") == str(len(required)), "required PostgreSQL extension unavailable")
    require(re.fullmatch("[0-9a-f]{64}", password), "invalid scratch credentials")
    sql(pg, f"CREATE ROLE probe LOGIN PASSWORD '{password}'; CREATE DATABASE {DB} OWNER probe;", "postgres")
    for name in PROFILE["initializeExtensions"]:
        sql(pg, f'CREATE EXTENSION "{name}";')
    return int(major)


def ledger(pg, expected):
    timestamp = COLUMNS["timestamp"]
    rows = sql(pg, f"SELECT {COLUMNS['hash']},{timestamp}::text FROM {TABLE} "
                   f"ORDER BY {timestamp}::bigint,{COLUMNS['id']} LIMIT {len(expected) + 1};").splitlines()
    require(rows == expected, "database migration ledger mismatch")
    return len(rows)


def interrupt(pg, last_hash):
    require(re.fullmatch("[0-9a-f]{64}", last_hash), "invalid interruption digest")
    # A sequence increment survives the failed transaction and proves the intended fault was reached.
    sql(pg, f"""
        CREATE SEQUENCE public.acceptance_fault;
        GRANT USAGE ON SEQUENCE public.acceptance_fault TO probe;
        CREATE FUNCTION public.interrupt_upgrade() RETURNS trigger LANGUAGE plpgsql AS $$
        BEGIN
            PERFORM nextval('public.acceptance_fault');
            RAISE EXCEPTION 'intentional upgrade interruption';
        END $$;
        CREATE TRIGGER acceptance_fault BEFORE INSERT ON {TABLE}
        FOR EACH ROW WHEN (NEW.{COLUMNS["hash"]} = '{last_hash}') EXECUTE FUNCTION public.interrupt_upgrade();
    """)


def verify_interruption(pg):
    require(sql(pg, "SELECT is_called FROM public.acceptance_fault;") == "t", "fault was not reached")
    sql(pg, f"""DROP TRIGGER acceptance_fault ON {TABLE};
               DROP FUNCTION public.interrupt_upgrade(); DROP SEQUENCE public.acceptance_fault;""")


def database_container(args):
    return container("--network", "none", "--user", "postgres", "--tmpfs",
                   "/var/lib/postgresql:rw,nosuid,nodev,size=1800m,mode=1777", "--tmpfs",
                   "/var/run/postgresql:rw,nosuid,nodev,size=16m,mode=1777",
                   "-e", "POSTGRES_PASSWORD", "-e", "PGDATA=/var/lib/postgresql/probe",
                   "--entrypoint", "timeout", args.pg_image, "2100", "docker-entrypoint.sh", "postgres",
                   env={"POSTGRES_PASSWORD": secrets.token_hex(32)})


def application_container(args, pg, mounts):
    return container("--network", "container:" + pg, "--platform", PLATFORM,
                   "--user", f"{os.getuid() or 1000}:{os.getgid() or 1000}", *mounts,
                   "--entrypoint", "python3", args.runner_image, "-IBS", "-c", "import time; time.sleep(1800)")


def transfer_snapshot(container_id, command, stream, *, restore=False):
    """Send binary backup data on anonymous files, outside both application containers."""
    argv = ["docker", "--host", local_docker_host(), "exec", "-i", container_id, *command]
    env = {key: os.environ[key] for key in ("PATH", "HOME") if key in os.environ}
    stream.seek(0)
    result = subprocess.run(argv, env=env, stdin=stream if restore else subprocess.DEVNULL,
                            stdout=subprocess.PIPE if restore else stream, stderr=subprocess.DEVNULL, timeout=150)
    require(result.returncode == 0 and os.fstat(stream.fileno()).st_size > 0, "backup transfer failed")
    stream.seek(0)
    if restore:
        return result.stdout.strip()
    return hashlib.file_digest(stream, "sha256").hexdigest().encode()


def recover_pair(args, credentials, old_pg, old_app, archives, hashes, target, mounts):
    database, state = archives
    with database_container(args) as pg:
        require(pg != old_pg, "original database reused")
        initialize(pg, credentials["db"])
        for archive, digest in zip(archives, hashes):
            archive.seek(0)
            require(hashlib.file_digest(archive, "sha256").hexdigest().encode() == digest, "backup digest mismatch")
        transfer_snapshot(pg, ["pg_restore", "--exit-on-error", "--single-transaction",
                               "-U", "postgres", "-d", DB], database, restore=True)
        ledger(pg, target["ledger"])
        with application_container(args, pg, mounts) as app:
            require(app != old_app, "original application reused")
            restored = transfer_snapshot(app, ["python3", "-IBS", "/probe.py", "restore", "target"],
                                         state, restore=True)
            require(restored == hashes[1], "restored state mismatch")
            evidence = docker("exec", "-i", app, "python3", "-IBS", "/probe.py", "restart", "target",
                              data=json.dumps(credentials), timeout=660)
            require(evidence in ("rosetta-supervise", "native-start"), "missing restore readback")
        ledger(pg, target["ledger"])
    print("Fresh application and database restore, ledger and sample readback passed", file=sys.stderr, flush=True)
    return True


def run_pair(args, previous_root, previous, target, *, hooks=None, restart=False, restore=False):
    require(not restore or restart, "restore requires a successful restart")
    with ExitStack() as files:
        archives = [files.enter_context(tempfile.TemporaryFile()) for _ in range(2)] if restore else None
        return _exercise_pair(args, previous_root, previous, target, hooks, restart, archives)


def install_mounts(args, hooks, credentials):
    scripts = getattr(args, "delivery_scripts", None) or hooks
    names = [name for name in ("preinst", "postinst") if os.path.lexists(scripts / name)]
    if not names:
        return []
    require(scripts.is_dir() and not scripts.is_symlink() and "," not in str(scripts)
            and all((scripts / name).is_file() and not (scripts / name).is_symlink() for name in names),
            "invalid installation hooks")
    mounts = ["--mount", f"type=bind,src={scripts},dst=/install-hooks,readonly"]
    deps = []
    for item in CONTRACT["dependency"].split(":"):
        match = re.fullmatch(r"([a-zA-Z0-9_][a-zA-Z0-9_.-]{0,127})(?:[<>=]{1,2}[a-zA-Z0-9_.-]+)?", item.strip())
        require(match and match[1] != PACKAGE and match[1] not in deps, "invalid installation dependency")
        deps.append(match[1])
        mounts += ["--tmpfs", f"/var/packages/{match[1]}/target:ro,nosuid,nodev,noexec,mode=0700,size=1m"]
    credentials.update(installHooks=names, privateDependencies=deps)
    return mounts


@contextmanager
def reinstall_database(args, pg, config, previous, target):
    # postinst in INSTALL may itself migrate the database. Never let that satisfy the UPGRADE check.
    with tempfile.TemporaryFile() as database:
        digest = transfer_snapshot(pg, ["pg_dump", "-Fc", "-U", "postgres", "-d", DB], database)
        with database_container(args) as clone:
            require(clone != pg, "reinstall database reused")
            initialize(clone, config["db"])
            database.seek(0)
            require(hashlib.file_digest(database, "sha256").hexdigest().encode() == digest,
                    "reinstall database digest mismatch")
            transfer_snapshot(clone, ["pg_restore", "--exit-on-error", "--single-transaction",
                                      "-U", "postgres", "-d", DB], database, restore=True)
            ledger(clone, previous["ledger"])
            yield clone
            ledger(clone, target["ledger"])


def transition_installation(args, pg, active, old, mounts, target_mount, config, previous, target):
    """Destroy the old app. Fork normal upgrade and interrupted reinstall from the retained state."""
    def run(app, action):
        result = docker("exec", "-i", app, "python3", "-IBS", "/probe.py", action, "target",
                        data=json.dumps(config), timeout=330)
        require(result == "checked-" + action, "missing install evidence: " + action)

    def snapshot(app, stream):
        return transfer_snapshot(app, ["python3", "-IBS", "/probe.py", "snapshot", "target"], stream)

    def restore(app, stream, digest):
        require(transfer_snapshot(app, ["python3", "-IBS", "/probe.py", "restore", "target"],
                                  stream, restore=True) == digest, "installation state mismatch")

    with tempfile.TemporaryFile() as retained, tempfile.TemporaryFile() as staged:
        digest = snapshot(old, retained)
        active.close()
        with application_container(args, pg, mounts) as gap:
            restore(gap, retained, digest)
            run(gap, "preinst")
            pending = snapshot(gap, staged)
        # No program tree survives this interruption. DSM can next enter INSTALL with the old state.
        with reinstall_database(args, pg, config, previous, target) as clone:
            with application_container(args, clone, mounts) as gap:
                restore(gap, retained, digest)
                run(gap, "reinstall-preinst")
                retained.seek(0)
                retained.truncate()
                retry = snapshot(gap, retained)
            with application_container(args, clone, mounts + target_mount) as retry_app:
                restore(retry_app, retained, retry)
                run(retry_app, "reinstall-postinst")
                ledger(clone, target["ledger"])
                evidence = docker("exec", "-i", retry_app, "python3", "-IBS", "/probe.py", "restart",
                                  "target", data=json.dumps(config), timeout=660)
                require(evidence in ("rosetta-supervise", "native-start"), "missing reinstall readback")
        app = active.enter_context(application_container(args, pg, mounts + target_mount))
        restore(app, staged, pending)
        run(app, "postinst")
        print("Isolated installation hooks and interrupted reinstall passed", file=sys.stderr, flush=True)
        return app


def _exercise_pair(args, previous_root, previous, target, hooks, restart, archives):
    require(not restart or hooks, "restart requires lifecycle hooks")
    credentials = {key: secrets.token_hex(32) for key in ("db", *PROFILE["secrets"])}
    credentials["password"] = "Verify9!" + secrets.token_hex(16)
    credentials.update(profile=PROFILE, package=PACKAGE)
    with database_container(args) as pg:
        major = initialize(pg, credentials["db"])
        require("," not in str(args.stage) and "," not in str(previous_root), "unexpected mount name")
        target_mount = ["--mount", f"type=bind,src={args.stage},dst=/target,readonly"]
        old_mount = ["--mount", f"type=bind,src={previous_root},dst=/previous,readonly"]
        mounts = []
        for root, dest in ((PROBE, "probe.py"),
                           (PROBE.with_name("sspks_upgrade_protocol.py"), "sspks_upgrade_protocol.py"),
                           (WORKER / "sspks_probe_http.py", "sspks_probe_http.py")):
            require("," not in str(root), "unexpected mount name")
            mounts += ["--mount", f"type=bind,src={root},dst=/{dest},readonly"]
        if hooks:
            require("," not in str(hooks), "unexpected mount name")
            mounts += ["--mount", f"type=bind,src={hooks},dst=/hooks,readonly",
                       "--mount", f"type=bind,src={hooks}/python3,dst=/usr/bin/python3,readonly"]
            credentials.update(previousVersion=previous["meta"]["packageVersion"],
                               targetVersion=target["meta"]["packageVersion"],
                               previousDigest=previous["fingerprint"], targetDigest=target["fingerprint"],
                               previousCount=len(previous["ledger"]), targetCount=len(target["ledger"]),
                               sourceCommit=target["meta"]["sourceCommit"])
            if args.protection_scripts:
                mounts += ["--mount", f"type=bind,src={args.protection_scripts},dst=/protection,readonly"]
                credentials["protectionVersion"] = target["meta"]["packageVersion"]
        install = install_mounts(args, hooks, credentials) if hooks else []
        mounts += install
        with ExitStack() as active:
            initial = mounts + old_mount + ([] if install else target_mount)
            app = active.enter_context(application_container(args, pg, initial))
            def execute(action, root, status=0):
                print(f"{PACKAGE} {previous['meta']['packageVersion']} {action} {root} expected={status}",
                      file=sys.stderr, flush=True)
                result = docker("exec", "-i", app, "python3", "-IBS", "/probe.py", action, root,
                                data=json.dumps(credentials), status=status, timeout=660 if hooks else 420)
                if action == "http":
                    evidence = json.loads(result)
                    require(isinstance(evidence, dict) and set(evidence) == {"ready", "reads", "writes"}
                            and evidence["ready"] is True and all(type(evidence[k]) is int and evidence[k] > 0
                                                                  for k in ("reads", "writes")),
                            "missing HTTP evidence")
                    return evidence
                if action in ("preupgrade", "retry", "restart"):
                    require(result in ("rosetta-supervise", "native-start"), "missing application start evidence")
                    print(f"{PACKAGE} {root} startup={result} health and HTTP checks passed",
                          file=sys.stderr, flush=True)

            execute("migrate", "previous")
            ledger(pg, previous["ledger"])
            if hooks:
                execute("preupgrade", "previous")
                ledger(pg, previous["ledger"])
                if install:
                    app = transition_installation(args, pg, active, app, mounts, target_mount,
                                                  credentials, previous, target)
                    ledger(pg, previous["ledger"])
                for action in ("postupgrade", "retry"):
                    execute(action, "target")
                    ledger(pg, target["ledger"])
                if restart:
                    try:
                        execute("restart", "target")
                        ledger(pg, target["ledger"])
                    except Refused as error:
                        raise RestartRefused(str(error)) from error
                if args.protection_scripts:
                    print(f"{PACKAGE} upgrade protection and backup cleanup passed", file=sys.stderr, flush=True)
                if not archives:
                    return
                try:
                    hashes = (transfer_snapshot(pg, ["pg_dump", "-Fc", "-U", "postgres", "-d", DB], archives[0]),
                              transfer_snapshot(app, ["python3", "-IBS", "/probe.py", "snapshot", "target"], archives[1]))
                except (Refused, OSError, subprocess.SubprocessError) as exc:
                    raise BackupRefused("backup capture failed") from exc
            else:
                return _migration_only(execute, previous, target, pg, major)
    # Both original containers and their writable volumes have been destroyed.
    try:
        return recover_pair(args, credentials, pg, app, archives, hashes, target, mounts + target_mount)
    except (Refused, OSError, subprocess.SubprocessError) as exc:
        raise BackupRefused("backup restore failed") from exc


def _migration_only(execute, previous, target, pg, major):
    before = execute("http", "previous")
    interrupted = len(previous["ledger"]) < len(target["ledger"])
    if interrupted:
        interrupt(pg, target["ledger"][-1].split("|")[0])
        execute("migrate", "target", 41)
        verify_interruption(pg)
        ledger(pg, previous["ledger"])
    for _ in range(2):
        execute("migrate", "target")
        ledger(pg, target["ledger"])
    after = execute("http", "target")
    verified = ledger(pg, target["ledger"])
    return {"postgresMajor": major, "http": {"previous": before, "target": after},
            "previousVersion": previous["meta"]["packageVersion"],
            "previousMigrationSha256": previous["fingerprint"], "previousSourceCommit": previous["meta"]["sourceCommit"],
            "previousFilesSha256": previous["filesSha256"], "previousCount": len(previous["ledger"]),
            "targetCount": verified, "interruptedRetry": interrupted}


def confirmed_checks(sources, target, runs):
    """Only report declared checks that have evidence for every historical starting point."""
    require(sources and len(runs) == len(sources), "missing historical run")
    facts = set()
    major = PROFILE["postgresMajor"]
    pairs = list(zip((prior for _, prior in sources), runs))
    if all(prior["entries"] == target["entries"][:len(prior["ledger"])]
           and prior["ledger"] == target["ledger"][:len(prior["ledger"])] for prior, _ in pairs):
        facts.add("appendOnlySql")
    if all(run["previousMigrationSha256"] == prior["fingerprint"]
           and run["previousCount"] == len(prior["ledger"])
           and run["previousVersion"] == prior["meta"]["packageVersion"]
           and run["previousSourceCommit"] == prior["meta"]["sourceCommit"]
           and run["previousFilesSha256"] == prior["filesSha256"] for prior, run in pairs):
        facts.add("previousSchemaReviewed")
    if all(run["postgresMajor"] == major and run["targetCount"] == len(target["ledger"]) for run in runs):
        facts.add(f"isolatedPg{major}Migration")
    if (any(run["interruptedRetry"] is True for run in runs) and
            all(run["interruptedRetry"] is (run["previousCount"] < run["targetCount"]) for run in runs)):
        facts.add("interruptedRetry")
    endpoints = [run["http"][end] for run in runs for end in ("previous", "target")]
    if all(item["ready"] is True for item in endpoints):
        facts.add("healthCheck")
    if all(type(item[key]) is int and item[key] > 0 for item in endpoints for key in ("reads", "writes")):
        facts.add("isolatedHttpImports")
    require("interruptedRetry" in facts and set(CONTRACT["checks"]) <= facts, "unproved migration check")
    return {key: key in facts for key in CONTRACT["checks"]}


def confirmed_requirements(args, target, runs):
    """Bind the actual inspected image IDs, database version and verified source record."""
    require(runs and all(run["postgresMajor"] == PROFILE["postgresMajor"] for run in runs),
            "unverified PostgreSQL version")
    observed = {"postgresMajor": runs[0]["postgresMajor"], "databaseImage": args.pg_image,
                "runnerImage": args.runner_image, "sourceChecks": target["sourceChecks"]}
    required = CONTRACT["requirements"]
    require("postgresMajor" in required and all(key in observed and
            json.dumps(observed[key], sort_keys=True) == json.dumps(value, sort_keys=True)
            for key, value in required.items()), "unproved migration requirement")
    return {key: observed[key] for key in required}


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
    verify_images(args)
    runs = []
    for root, previous in sources:
        runs.append(run_pair(args, root, previous, target))
        require(package(root) == previous, "previous payload changed during tests")
    require(package(args.stage, True) == target, "target changed during tests")
    checks = confirmed_checks(sources, target, runs)
    report = {"kind": CONTRACT["kind"], **confirmed_requirements(args, target, runs), "passed": True,
              "sourceCommit": args.source_commit, "packageVersion": args.package_version,
              "applicationMigrationSha256": target["fingerprint"], "payloadInventorySha256": meta["payloadInventorySha256"],
              "allowedPreviousMigrationSha256": sorted(counts), "previousMigrationCounts": counts,
              "checks": checks,
              "evidence": {"pgImage": args.pg_image, "runnerImage": args.runner_image, "runs": runs}}
    with tempfile.TemporaryDirectory(dir=args.output.parent) as directory:
        result = Path(directory) / "report.json"
        result.write_text(json.dumps(report, indent=2, sort_keys=True) + "\n")
        os.link(result, args.output)


def stage_hooks(stage, hooks):
    # Installation hooks are optional only if the approved source AND delivered scripts omit them.
    wanted = {PROFILE["sourceHooks"] + "/" + name: name for name in
              ("preupgrade", "preinst", "postinst", "postupgrade")}
    with tarfile.open(stage / PROFILE["sourceArchive"], "r:") as archive:
        for member in archive:
            if member.name in wanted:
                require(member.isfile() and 0 < member.size <= 1024 * 1024, "invalid upgrade hook")
                path = hooks / wanted[member.name]
                require(not path.exists(), "duplicate upgrade hook")
                path.write_bytes(archive.extractfile(member).read())
                path.chmod(0o555)
    require(all((hooks / name).is_file() for name in ("preupgrade", "postupgrade")), "missing upgrade hook")
    # The pinned Python image uses /usr/local/bin. Supply DSM's interpreter path
    # as a read-only mount so the shell scripts run byte-for-byte as delivered.
    shim = hooks / "python3"
    shim.write_text('#!/bin/sh\nexec /usr/local/bin/python3 -IB "$@"\n')
    shim.chmod(0o555)
    hooks.chmod(0o755)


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
    verify_images(args)
    receipt = args.stage / REPORT
    for previous, prior in sources:
        mounts = []
        for root, dest in ((args.stage, "target"), (previous, "previous")):
            require("," not in str(root), "unexpected mount name")
            mounts.extend(("--mount", f"type=bind,src={root},dst=/{dest},readonly"))
        with container("--network", "none", "--platform", PLATFORM,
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
        hooks = Path(directory).resolve() / "hooks"
        hooks.mkdir()
        stage_hooks(args.stage, hooks)
        for previous, prior in sources:
            run_pair(args, previous, prior, target, hooks=hooks)
            require(package(previous) == prior, "previous payload changed during tests")
    require(package(args.stage, delivery=True) == target, "target changed during tests")


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--stage", required=True, type=Path)
    parser.add_argument("--package", choices=CONTRACTS, required=True)
    parser.add_argument("--previous-root", required=True, type=Path, action="append")
    parser.add_argument("--output", type=Path)
    parser.add_argument("--check-delivery", action="store_true")
    parser.add_argument("--protection-scripts", type=Path)
    parser.add_argument("--delivery-scripts", type=Path)
    for option in ("source-commit", "package-version", "pg-image", "runner-image"):
        parser.add_argument("--" + option, required=True)
    args = parser.parse_args()
    try:
        configure(args.package)
        args.stage = args.stage.resolve(strict=True)
        args.previous_root = [path.resolve(strict=True) for path in args.previous_root]
        if args.delivery_scripts:
            require(args.check_delivery and args.delivery_scripts.is_dir()
                    and not args.delivery_scripts.is_symlink(), "invalid delivery scripts")
            args.delivery_scripts = args.delivery_scripts.resolve(strict=True)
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
