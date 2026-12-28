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


def validate(options):
    major = options.get("major")
    require(type(major) is int and major >= 10, "major-version")
    for key in ("directory", "bin", "share", "libs"):
        path = options.get(key)
        require(isinstance(path, str) and path and not Path(path).is_absolute()
                and ".." not in Path(path).parts, "runtime-path")
    require(options.get("localeProvider", "libc") in ("libc", "builtin")
            and (options.get("localeProvider") != "builtin" or major >= 17), "locale")
    if "ioMethod" in options:
        require(major >= 18 and options["ioMethod"] in ("worker", "sync", "io_uring"), "io-method")
    extensions = options.get("extensions")
    require(isinstance(extensions, list)
            and all(isinstance(name, str) and re.fullmatch("[a-z_][a-z_0-9-]{0,62}", name)
                    for name in extensions)
            and len(set(extensions)) == len(extensions), "extensions")
    sample = options.get("sample")
    require(isinstance(sample, dict), "sample")
    for key in ("initial", "added", "expected"):
        rows = sample.get(key)
        require(isinstance(rows, list) and 1 <= len(rows) <= 100
                and all(isinstance(row, str) and 1 <= len(row) <= 512 and row == row.strip()
                        and not re.search(r"[\x00-\x1f|]", row) for row in rows), "sample")
    require(len(sample["expected"]) == len(sample["initial"]) + len(sample["added"]), "sample")


class Runtime:
    def __init__(self, payload, state, password, options):
        validate(options)
        self.options = options
        self.extensions = options["extensions"]
        self.sample = options["sample"]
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
        locale = ["--locale=C"]
        if self.options.get("localeProvider") == "builtin":
            locale += ["--locale-provider=builtin", "--builtin-locale=C.UTF-8"]
        self.command("initdb", "-D", str(self.data), "-L", str(self.share), "--encoding=UTF8",
                     *locale,
                     "--auth-local=scram-sha-256", "--auth-host=scram-sha-256", "--username=probe_admin",
                     "--pwfile=/dev/stdin", data=self.password + "\n", timeout=90)
        with (self.data / "postgresql.conf").open("a") as conf:
            conf.write("\nlisten_addresses = ''\nport = 15432\nunix_socket_directories = '"
                       + str(self.state).replace("'", "''") + "'\nunix_socket_permissions = 0700\n"
                       "shared_buffers = '16MB'\nmax_connections = 10\nmax_worker_processes = 2\n"
                       "max_parallel_workers = 0\n")
            if self.options["major"] >= 11:
                conf.write("jit = off\n")
            if "ioMethod" in self.options:
                conf.write("io_method = " + self.options["ioMethod"] + "\n")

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

    def create_sample(self, owner):
        for extension in self.extensions:
            self.sql(f'CREATE EXTENSION "{extension}";', "sample")
        index = "USING gin(title gin_trgm_ops)" if "pg_trgm" in self.extensions else "(title)"
        self.sql("CREATE TABLE items (id integer GENERATED ALWAYS AS IDENTITY PRIMARY KEY, title text NOT NULL);"
                 f"CREATE INDEX items_idx ON items {index};", "sample", owner)
        self.insert(owner, "initial")

    def insert(self, owner, phase):
        # Encode values as bytes so that psql cannot parse sample text as SQL or meta-commands.
        values = ",".join(f"(convert_from(decode('{row.encode().hex()}','hex'),'UTF8'))"
                          for row in self.sample[phase])
        self.sql(f"INSERT INTO items(title) VALUES {values};", "sample", owner)

    def verify(self, database, app_password, updated):
        field = "unaccent(title)" if "unaccent" in self.extensions else "title"
        rows = self.sql(f"SELECT id, {field} FROM items ORDER BY id;", database, app_password)
        count = None if updated else len(self.sample["initial"])
        expected = "\n".join(f"{i}|{row}" for i, row in enumerate(self.sample["expected"][:count], 1))
        require(rows == expected, "rows")
        extensions = ",".join(f"'{extension}'" for extension in self.extensions)
        state = self.sql("SELECT current_user, rolsuper, rolcreatedb, to_regclass('items_idx') "
                         "FROM pg_roles WHERE rolname=current_user "
                         f"AND ARRAY[{extensions}]::text[] <@ ARRAY(SELECT extname::text FROM pg_extension);",
                         database, app_password)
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
        old.create_sample(owner)
        old.verify("sample", owner, False)
        old.dump(before)
    with new.running():
        new.verify("sample", owner, False)
        new.insert(owner, "added")
        new.verify("sample", owner, True)
        new.dump(after)
    with new.running():
        new.verify("sample", owner, True)
        for archive, database, updated in ((before, "before_restore", False), (after, "after_restore", True)):
            new.restore(archive, database)
            new.verify(database, owner, updated)
