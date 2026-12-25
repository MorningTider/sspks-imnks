"""Database portion of the DSM hook. Inlined only for an approved database policy."""
import hashlib
import json
import os
from pathlib import Path
import re
import subprocess
import tempfile
import time
from contextlib import closing, contextmanager

DB_NAME = r"[a-zA-Z_][a-zA-Z_0-9]{0,62}"
DB_PATH = r"(?:[A-Za-z0-9_][A-Za-z0-9_.-]*/)*[A-Za-z0-9_][A-Za-z0-9_.-]*"
DB_FAILURE = "数据库操作失败，保留副本。请检查客户端、连接配置、权限、空间和数据库状态。"


def validate_database(spec, restore, paths):
    def name(value):
        return isinstance(value, str) and re.fullmatch(DB_NAME, value)

    def number(value):
        return type(value) is int and 0 <= value <= 2147483647

    if not isinstance(spec, dict):
        raise ValueError("数据库策略无效。")
    engine = spec.get("engine")
    keys = {"engine", "checks"}
    if engine == "SQLITE":
        file = spec.get("file")
        keys.add("file")
        if not isinstance(file, str) or len(file) > 240 or not re.fullmatch(DB_PATH, file):
            raise ValueError("SQLite 文件必须在套件数据目录中。")
        # Do not capture an inconsistent second copy of the DB or its journal.
        for path in paths:
            for suffix in ("", "-wal", "-shm", "-journal"):
                if re.fullmatch(re.escape(path).replace(r"\*", "[^/]*") + r"(?:/.*)?", file + suffix):
                    raise ValueError("SQLite 数据库和日志不能同时纳入文件快照。")
    elif engine in ("POSTGRESQL", "MYSQL"):
        keys.update(("name", "profile"))
        if restore:
            keys.add("restoreProfile")
        if (any(not name(spec.get(k)) for k in keys - {"engine", "checks"})
                or spec["profile"] == spec.get("restoreProfile")):
            raise ValueError("请指定数据库名称和独立的连接配置名。")
    else:
        raise ValueError("不支持的数据库类型。")
    checks = spec.get("checks")
    if (set(spec) != keys or not isinstance(checks, list) or not 1 <= len(checks) <= 16):
        raise ValueError("请配置数据库类型及 1 至 16 条数据检查。")
    for check in checks:
        if (not isinstance(check, dict)
                or set(check) - {"table", "minimumRows", "keyColumn", "keyValue", "valueColumn"}
                or not name(check.get("table")) or not number(check.get("minimumRows", 0))
                or ("keyColumn" in check) != ("keyValue" in check)
                or ("keyColumn" in check and (not name(check["keyColumn"]) or not number(check["keyValue"])))
                or ("valueColumn" in check and ("keyColumn" not in check or not name(check["valueColumn"])))):
            raise ValueError("数据库检查仅支持表名、最低行数、数字键和可选的稳定列。")


@contextmanager
def database_errors():
    # Neither the command line nor output, credential content, or sample data goes to DSM.
    try:
        yield
    except (OSError, ImportError, UnicodeError, subprocess.SubprocessError, json.JSONDecodeError):
        raise ValueError(DB_FAILURE) from None


def db_regular(file, private=True):
    stat = file.lstat()
    if (file.is_symlink() or not file.is_file() or file.is_mount() or stat.st_nlink != 1
            or stat.st_uid != os.geteuid() or (private and stat.st_mode & 0o077)):
        raise ValueError("数据库文件属主、权限或类型不符合要求。")
    return [stat.st_dev, stat.st_ino, stat.st_size, stat.st_mtime_ns, stat.st_ctime_ns]


def db_digest(file):
    digest = hashlib.sha256()
    with file.open("rb") as source:
        for chunk in iter(lambda: source.read(1024 * 1024), b""):
            digest.update(chunk)
    return digest.hexdigest()


def db_sync(folder):
    fd = os.open(folder, os.O_RDONLY | os.O_DIRECTORY)
    try:
        os.fsync(fd)
    finally:
        os.close(fd)


@contextmanager
def db_sqlite(file, write=False, immutable=False):
    import sqlite3
    try:
        mode = "rwc" if write else ("ro&immutable=1" if immutable else "ro")
        with closing(sqlite3.connect(file.absolute().as_uri() + "?mode=" + mode, uri=True, timeout=5)) as db:
            db.execute("PRAGMA trusted_schema=OFF")
            yield db
    except sqlite3.Error:
        raise ValueError("SQLite 数据库读取或一致性校验失败，保留副本。") from None


def db_sqlite_copy(source, target, restoring=False):
    deadline = time.monotonic() + 900

    def progress(*args):
        if time.monotonic() > deadline:
            raise ValueError("SQLite 备份超时，停止操作。")

    with db_sqlite(source, immutable=restoring) as live, db_sqlite(target, True) as copy:
        live.backup(copy, pages=512, progress=progress)
        # Finalize as one file, even when the source uses WAL.
        if (copy.execute("PRAGMA journal_mode=DELETE").fetchone() != ("delete",)
                or copy.execute("PRAGMA quick_check").fetchall() != [("ok",)]):
            raise ValueError("SQLite 备份未通过完整性检查。")


class DatabaseClient:
    """Invoke the vendor clients with a per-package native file. No shell or inherited DB settings."""

    def __init__(self, spec, package, profile, state):
        self.pg = spec["engine"] == "POSTGRESQL"
        etc = Path(os.environ.get("SYNOPKG_PKG_ETC") or "/var/packages/" + package + "/etc")
        folder = etc / "sspks-db"
        self.file = folder / (spec[profile] + ".conf")
        self.identity = db_regular(self.file)
        if (not etc.is_absolute() or state.resolve() in self.file.resolve().parents
                or folder.is_symlink() or folder.stat().st_mode & 0o077
                or folder.stat().st_uid != os.geteuid() or self.identity[2] > 4096):
            raise ValueError("请使用套件账号私有的数据库连接目录。")
        lines = self.file.read_text().splitlines()
        section = "[sspks]" if self.pg else "[client]"
        # Reject includes, client init commands, plugins and inherited connection overrides.
        if (len(lines) != 5 or lines[0] != section or lines[1] != "host=127.0.0.1"
                or not re.fullmatch(r"port=[1-9][0-9]{0,4}", lines[2]) or int(lines[2][5:]) > 65535
                or not re.fullmatch("user=" + DB_NAME, lines[3]) or not lines[4].startswith("password=")
                or not lines[4][9:] or any(ord(c) < 32 for c in lines[4])):
            raise ValueError("连接文件应依次指定本机地址、端口、账号和密码。")
        self.port = int(lines[2][5:])
        self.env = {"PATH": os.environ["PATH"], "HOME": "/nonexistent", "LC_ALL": "C"}
        if self.pg:
            self.env.update(PGSERVICEFILE=str(self.file), PGSERVICE="sspks", PGCONNECT_TIMEOUT="5",
                            PGCLIENTENCODING="UTF8", PGOPTIONS="-c search_path=pg_catalog")

    def run(self, command, arguments, *, source=None, target=None):
        if self.identity != db_regular(self.file):
            raise ValueError("连接配置已改变，停止数据库操作。")
        flags = ["--no-password"] if self.pg else ["--defaults-file=" + str(self.file), "--protocol=TCP"]
        if command == "mysql":
            flags.append("--connect-timeout=5")
        result = subprocess.run([command, *flags, *arguments], env=self.env, check=True,
                                timeout=900 if source or target else 30, stderr=subprocess.DEVNULL,
                                stdin=source or subprocess.DEVNULL, stdout=target or subprocess.PIPE)
        return result.stdout

    def sql(self, name, statement):
        if self.pg:
            output = self.run("psql", ["-X", "-qAt", "-v", "ON_ERROR_STOP=1", "-F", "\t", "-P", "null=NULL",
                                       "--dbname", name, "--command", statement])
        else:
            output = self.run("mysql", ["--batch", "--skip-column-names", "--raw", "--local-infile=0",
                                        "--database", name, "--execute", statement])
        return [line.split("\t") for line in output.decode("ascii").splitlines()]

    def dump(self, name, target):
        if self.pg:
            self.run("pg_dump", ["--format=custom", "--no-owner", "--no-acl", "--lock-wait-timeout=10s",
                                 "--dbname", name], target=target)
        else:
            self.run("mysqldump", ["--single-transaction", "--quick", "--skip-lock-tables",
                                   "--no-tablespaces", "--hex-blob", "--set-gtid-purged=OFF",
                                   "--skip-add-drop-table", name], target=target)

    def restore(self, name, source):
        if self.pg:
            self.run("createdb", ["--template=template0", name])
            self.run("pg_restore", ["--no-owner", "--no-acl", "--single-transaction",
                                    "--exit-on-error", "--dbname", name], source=source)
        else:
            self.sql("information_schema", "CREATE DATABASE " + name)
            self.run("mysql", ["--local-infile=0", "--binary-mode",
                               "--database", name], source=source)


def db_query(engine, check):
    quote = "\x60" if engine == "MYSQL" else '"'
    relation = quote + check["table"] + quote
    if engine == "POSTGRESQL":
        relation = "public." + relation
    if "keyColumn" not in check:
        return "SELECT count(*) FROM " + relation
    condition = quote + check["keyColumn"] + quote + "=" + str(check["keyValue"])
    fields = "count(*), count(CASE WHEN " + condition + " THEN 1 END)"
    if "valueColumn" in check:
        column = quote + check["valueColumn"] + quote
        if engine == "SQLITE":
            data = "CAST(" + column + " AS BLOB)"
            length, encode = "length(" + data + ")", "hex(" + data + ")"
        elif engine == "MYSQL":
            length, encode = "OCTET_LENGTH(" + column + ")", "HEX(" + column + ")"
        else:
            data = "convert_to(CAST(" + column + " AS text),'UTF8')"
            length, encode = "octet_length(" + data + ")", "encode(" + data + ",'hex')"
        fields += ", max(CASE WHEN " + condition + " AND " + length + " <= 65536 THEN " + encode + " END)"
    return "SELECT " + fields + " FROM " + relation


def db_samples(spec, source, salt, name=None):
    checks = spec["checks"]
    statements = [db_query(spec["engine"], check) for check in checks]
    if not name:
        rows = []
        with db_sqlite(source) as connection:
            connection.execute("BEGIN")
            for check, sql in zip(checks, statements):
                # SQLite can silently treat misspelled quoted column names as text literals.
                table = check["table"]
                if not connection.execute("SELECT 1 FROM sqlite_master WHERE type='table' AND name=?",
                                          (table,)).fetchone():
                    raise ValueError("SQLite 数据表不存在。")
                fields = {row[1] for row in connection.execute('PRAGMA table_info("' + table + '")')}
                if any(check[k] not in fields for k in ("keyColumn", "valueColumn") if k in check):
                    raise ValueError("SQLite 检查列不存在。")
                rows.append(connection.execute(sql).fetchone())
    else:
        if source.pg:
            prefix = "BEGIN ISOLATION LEVEL REPEATABLE READ READ ONLY;"
        else:
            prefix = ("SET TRANSACTION ISOLATION LEVEL REPEATABLE READ; START TRANSACTION READ ONLY;"
                      "SELECT count(*) FROM information_schema.tables WHERE table_schema=database()"
                      " AND (engine IS NULL OR engine <> 'InnoDB');")
        rows = source.sql(name, prefix + ";".join(statements) + ";COMMIT")
        if not source.pg and (not rows or rows.pop(0) != ["0"]):
            raise ValueError("MySQL 一致性备份仅支持全部使用 InnoDB 的数据表。")
    if len(rows) != len(checks):
        raise ValueError("数据库检查结果不完整。")
    result = []
    for index, (row, check) in enumerate(zip(rows, checks), 1):
        expected = 1 + int("keyColumn" in check) + int("valueColumn" in check)
        if (len(row) != expected or not re.fullmatch("[0-9]+", str(row[0]))
                or int(row[0]) < check.get("minimumRows", 0)
                or (expected >= 2 and str(row[1]) != "1")
                or (expected == 3 and not re.fullmatch(r"(?:[0-9a-fA-F]{2})*", str(row[2])))):
            raise ValueError(f"数据库第 {index} 项检查失败，请核对行数、唯一键和样本列。")
        digest = hashlib.sha256(salt + bytes.fromhex(row[2])).hexdigest() if expected == 3 else None
        result.append([int(row[0]), digest])
    return result


class Database:
    """Keep backup receipts local to this package, policy, version and upgrade attempt."""

    def __init__(self, state, package, version, spec):
        self.package = package
        self.version = version
        self.spec = spec
        self.folder = state / ".sspks-databases"
        self.receipt = self.folder / "current"
        self.state = state
        if os.geteuid() == 0 or state.stat().st_uid != os.geteuid():
            raise ValueError("请使用拥有数据目录的非 root 套件账号执行数据库操作。")
        if os.path.lexists(self.folder):
            self.check_folder()

    def check_folder(self):
        if (self.folder.is_symlink() or self.folder.is_mount() or not self.folder.is_dir()
                or self.folder.stat().st_mode & 0o077 or self.folder.stat().st_uid != os.geteuid()):
            raise ValueError("数据库备份目录不安全。")

    def source(self):
        if self.spec["engine"] != "SQLITE":
            return DatabaseClient(self.spec, self.package, "profile", self.state)
        path = self.state
        for part in Path(self.spec["file"]).parts:
            path /= part
            if path.is_symlink() or path.is_mount():
                raise ValueError("SQLite 路径含有链接或挂载点。")
        if db_regular(path, False)[2] == 0:
            raise ValueError("SQLite 数据库为空。")
        for suffix in ("-wal", "-shm", "-journal"):
            journal = path.with_name(path.name + suffix)
            if os.path.lexists(journal):
                db_regular(journal, False)
        return path

    def backup(self, detached=False):
        self.folder.mkdir(mode=0o700, exist_ok=True)
        self.check_folder()
        source = self.source()
        name = self.spec.get("name")
        token = os.urandom(12)
        item = self.folder / (self.package + "-" + token.hex() + ".db")
        # A partial file never becomes the current backup.
        with tempfile.TemporaryDirectory(dir=self.folder) as stage:
            temporary = Path(stage) / "copy"
            if not name:
                db_sqlite_copy(source, temporary)
                samples = db_samples(self.spec, temporary, token)
            else:
                samples = db_samples(self.spec, source, token, name)
                with temporary.open("xb") as output:
                    source.dump(name, output)
                if temporary.stat().st_size == 0 or db_samples(self.spec, source, token, name) != samples:
                    raise ValueError("数据库备份为空或检查数据在备份期间发生变化。")
            temporary.chmod(0o600)
            with temporary.open("rb") as data:
                os.fsync(data.fileno())
            os.link(temporary, item)
        record = {"package": self.package, "version": self.version, "file": item.name,
                  "spec": self.spec, "samples": samples, "sha256": db_digest(item),
                  "identity": db_regular(item), "detached": detached}
        manifest = item.with_suffix(".json")
        with manifest.open("x") as output:
            json.dump(record, output)
            output.flush()
            os.fsync(output.fileno())
        if not detached:
            with tempfile.NamedTemporaryFile(dir=self.folder, mode="w", delete=False) as output:
                output.write(item.name + "\n" + db_digest(manifest))
                output.flush()
                os.fsync(output.fileno())
            os.replace(output.name, self.receipt)
        db_sync(self.folder)
        return item.name

    def read(self, filename=None):
        current = filename is None
        if current:
            if db_regular(self.receipt)[2] > 256:
                raise ValueError("数据库备份凭据无效。")
            filename, _, checksum = self.receipt.read_text().partition("\n")
        found = re.fullmatch(re.escape(self.package) + r"-([0-9a-f]{24})\.db", filename)
        if not found:
            raise ValueError("请指定本套件数据库备份文件名。")
        item = self.folder / filename
        manifest = item.with_suffix(".json")
        if db_regular(manifest)[2] > 32768 or (current and db_digest(manifest) != checksum):
            raise ValueError("数据库备份清单已变化。")
        record = json.loads(manifest.read_text())
        if (not isinstance(record, dict) or record.get("package") != self.package
                or record.get("version") != self.version or record.get("file") != filename
                or record.get("spec") != self.spec or record.get("identity") != db_regular(item)
                or record.get("sha256") != db_digest(item) or (current and record.get("detached") is not False)):
            raise ValueError("数据库副本归属、策略或摘要不匹配，保留副本。")
        return item, record.get("samples"), bytes.fromhex(found[1])

    def check(self, upgrading):
        if not upgrading:
            db_samples(self.spec, self.source(), os.urandom(12), self.spec.get("name"))
            return None
        item, baseline, salt = self.read()
        samples = db_samples(self.spec, self.source(), salt, self.spec.get("name"))
        if (not isinstance(baseline, list) or len(baseline) != len(samples)
                or any(not isinstance(old, list) or len(old) != 2 or type(old[0]) is not int
                       or old[0] > row[0] or old[1] != row[1] for old, row in zip(baseline, samples))):
            raise ValueError("升级后行数减少或指定记录已变化，保留升级副本。")
        return item

    def retire(self, checked_item):
        item, _, _ = self.read()
        if item != checked_item:
            raise ValueError("本次数据库检查与备份凭据不匹配。")
        item.unlink()
        item.with_suffix(".json").unlink()
        self.receipt.unlink()
        db_sync(self.folder)

    def restore(self, filename):
        item, baseline, salt = self.read(filename)
        if self.spec["engine"] == "SQLITE":
            output = Path(tempfile.mkdtemp(dir=self.folder, prefix="restore-")) / "copy.sqlite"
            db_sqlite_copy(item, output, restoring=True)
            result = db_samples(self.spec, output, salt)
        else:
            source = self.source()
            target = DatabaseClient(self.spec, self.package, "restoreProfile", self.state)
            if source.port == target.port:
                raise ValueError("隔离恢复必须指定独立数据库服务端口。")
            output = "sspks_restore_" + os.urandom(12).hex()
            try:
                with item.open("rb") as data:
                    target.restore(output, data)
                result = db_samples(self.spec, target, salt, output)
            except subprocess.CalledProcessError as error:
                phase = "回放" if "--binary-mode" in error.cmd or "pg_restore" in error.cmd else "检查"
                raise ValueError("隔离恢复失败，" + phase + "命令未完成，请复核 " + output) from None
            except (ValueError, OSError, subprocess.SubprocessError):
                # Never drop a schema on failure, even if CREATE failed due to a collision.
                raise ValueError("隔离恢复失败，请检查隔离库 " + output) from None
        if result != baseline:
            raise ValueError("恢复后的数据与快照样本不一致，请复核隔离目标 " + str(output))
        return output
