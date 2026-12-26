"""Verify same-major PostgreSQL runtime upgrades in an isolated test cluster."""
from contextlib import contextmanager
import os
from pathlib import Path
import pwd
import re
import secrets
import subprocess


def require(condition, stage):
    if not condition:
        raise ValueError("pg-" + stage)


class Runtime:
    def __init__(self, payload, state, password, options):
        runtime = payload / options["directory"]
        self.bin = runtime / options["bin"]
        self.share = runtime / options["share"]
        self.data = state / "cluster"
        self.state = state
        self.env = {"PATH": str(self.bin) + ":/usr/bin:/bin", "HOME": str(state),
                    "LANG": "C", "LC_ALL": "C", "LD_LIBRARY_PATH": str(runtime / options["libs"])}
        self.password = password
        # Use only the test cluster's private Unix socket. No inherited PG* settings or TCP listeners.
        self.connection = ["-w", "-h", str(state), "-p", "15432"]
        actual = self.command("postgres", "--version")
        match = re.match(r"postgres \(PostgreSQL\) (\d+\.\d+)\b", actual)
        require(match and int(match[1].split(".")[0]) == options["major"], "major-version")
        self.version = match[1]

    def command(self, name, *args, data="", password=None, timeout=60):
        env = self.env if password is None else dict(self.env, PGPASSWORD=password)
        result = subprocess.run([str(self.bin / name), *args], cwd=self.state, env=env, input=data,
                                stdout=subprocess.PIPE, stderr=subprocess.DEVNULL, encoding="utf-8",
                                timeout=timeout)
        require(result.returncode == 0, name.removeprefix("pg_"))
        return result.stdout.strip()

    def initialize(self):
        self.command("initdb", "-D", str(self.data), "-L", str(self.share), "--encoding=UTF8",
                     "--locale-provider=builtin", "--locale=C", "--builtin-locale=C.UTF-8",
                     "--auth-local=scram-sha-256", "--auth-host=scram-sha-256", "--username=probe_admin",
                     "--pwfile=/dev/stdin", data=self.password + "\n", timeout=90)
        with (self.data / "postgresql.conf").open("a") as conf:
            conf.write("\nlisten_addresses = ''\nport = 15432\nunix_socket_directories = '"
                       + str(self.state).replace("'", "''") + "'\nunix_socket_permissions = 0700\n"
                       "shared_buffers = '16MB'\nmax_connections = 10\nmax_worker_processes = 2\n"
                       "max_parallel_workers = 0\njit = off\nio_method = worker\n")

    def sql(self, query, database="postgres", app_password=None):
        user = "sample_owner" if app_password else "probe_admin"
        return self.command("psql", *self.connection, "-XAtq", "-v", "ON_ERROR_STOP=1", "-U", user,
                            "-d", database, data=query, password=app_password or self.password)

    @contextmanager
    def running(self):
        args = ["-D", str(self.data), "-w", "-t", "45"]
        self.command("pg_ctl", *args, "-l", str(self.state / "server.log"), "start")
        try:
            status = self.sql("SELECT current_setting('server_version'), current_setting('data_directory'),"
                              "current_setting('listen_addresses');")
            version, data, addresses = status.split("|")
            require(version.split()[0] == self.version and Path(data) == self.data and not addresses,
                    "server-identity")
            yield
        finally:
            self.command("pg_ctl", *args, "-m", "fast", "stop")
        require(not os.path.lexists(self.data / "postmaster.pid"), "stopped")

    def dump(self, archive):
        self.command("pg_dump", *self.connection, "-U", "probe_admin", "-Fc", "-f", str(archive), "sample",
                     password=self.password)
        require(archive.is_file() and archive.stat().st_size > 0, "dump")

    def restore(self, archive, database):
        self.sql(f"CREATE DATABASE {database} OWNER sample_owner;")
        self.command("pg_restore", *self.connection, "-U", "probe_admin", "-d", database,
                     "--exit-on-error", "--single-transaction", str(archive), password=self.password)

    def verify(self, database, app_password, updated):
        rows = self.sql("SELECT id, unaccent(title) FROM items ORDER BY id;", database, app_password)
        expected = "1|cafe\n2|旧记录" + ("\n3|升级后" if updated else "")
        require(rows == expected, "rows")
        state = self.sql("SELECT current_user, rolsuper, rolcreatedb, to_regclass('items_idx') "
                         "FROM pg_roles WHERE rolname=current_user;", database, app_password)
        require(state == "sample_owner|f|f|items_idx", "role-index")


def run(previous: Path, target: Path, state: Path, options):
    """Start both real servers over one PGDATA, then recover each logical backup separately."""
    require(os.geteuid() != 0 and pwd.getpwuid(os.geteuid()).pw_name != "root", "nonroot")
    require(Path("/tmp") in state.resolve().parents and not any(state.iterdir()), "scratch")
    admin, owner = secrets.token_hex(24), secrets.token_hex(24)
    old, new = Runtime(previous, state, admin, options), Runtime(target, state, admin, options)
    require(new.version == os.environ["SSPKS_TARGET_VERSION"].split("-")[0], "package-version")
    before, after = state / "before.dump", state / "after.dump"
    old.initialize()
    with old.running():
        old.sql(f"CREATE ROLE sample_owner LOGIN PASSWORD '{owner}';")
        old.sql("CREATE DATABASE sample OWNER sample_owner;")
        old.sql("CREATE EXTENSION unaccent; CREATE EXTENSION pg_trgm; CREATE EXTENSION \"uuid-ossp\";", "sample")
        old.sql("CREATE TABLE items (id integer GENERATED ALWAYS AS IDENTITY PRIMARY KEY, title text NOT NULL);"
                "INSERT INTO items(title) VALUES ('café'), ('旧记录');"
                "CREATE INDEX items_idx ON items USING gin(title gin_trgm_ops);", "sample", owner)
        old.verify("sample", owner, False)
        old.dump(before)
    with new.running():
        new.verify("sample", owner, False)
        new.sql("INSERT INTO items(title) VALUES ('升级后');", "sample", owner)
        new.verify("sample", owner, True)
        new.dump(after)
    with new.running():
        new.verify("sample", owner, True)
        for archive, database, updated in ((before, "before_restore", False), (after, "after_restore", True)):
            new.restore(archive, database)
            new.verify(database, owner, updated)
