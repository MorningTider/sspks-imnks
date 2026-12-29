"""Disposable dependency services sharing only the networkless application's loopback."""
from contextlib import contextmanager, ExitStack
import hashlib
import json
import re
import secrets
import tempfile
from threading import Event, Thread
import time


# Only official images. No repository, arbitrary flags, mounts or commands come from the project.
SERVICES = {
    "postgres": ("PostgreSQL", "postgres", 5432),
    "mysql": ("MySQL", "mysql", 3306),
    "redis": ("Redis", "redis", 6379),
    "rabbitmq": ("RabbitMQ", "rabbitmq", 5672),
}
CONTAINER = re.compile(r"[a-f0-9]{64}")
SHA = re.compile(r"sha256:[a-f0-9]{64}")
VERSION = re.compile(r"[1-9][0-9]?(?:\.[0-9]{1,3}){0,2}")
HOST = "127.0.0.1"
USER = "acceptance"
DB = "fixture"


def image(gate, kind, version):
    tag = version + ("-management" if kind == "rabbitmq" else "")
    name = f"docker.io/library/{kind}:{tag}"

    def inspect():
        raw = gate.docker("image", "inspect", "--format",
                          "{{.Id}} {{.Os}}/{{.Architecture}} {{json .RepoDigests}}", name)
        digest, platform, sources = raw.split(maxsplit=2)
        if not SHA.fullmatch(digest) or platform not in {"linux/amd64", "linux/arm64"}:
            raise ValueError("service-image")
        for ref in json.loads(sources) or []:
            repo, _, source = ref.partition("@")
            if repo in {kind, "library/" + kind, "docker.io/library/" + kind} and SHA.fullmatch(source):
                return digest, platform
        raise ValueError("service-image")

    try:
        return inspect()
    except (gate.Refused, ValueError):
        gate.docker("pull", name, timeout=120)
        return inspect()


def settings(kind, version, password):
    _, user, port = SERVICES[kind]
    address = f"{HOST}:{port}"
    account = f"{USER}:{password}@{address}"
    if kind == "postgres":
        major = int(version.split(".")[0])
        base = "/var/lib/postgresql" + ("" if major >= 18 else "/data")
        env = dict(POSTGRES_DB=DB, POSTGRES_USER=USER, POSTGRES_PASSWORD=password,
                   PGDATA=base + "/cluster", PGPASSWORD=password)
        urls = dict(POSTGRES_URL="postgresql://" + account + "/" + DB, PGHOST=HOST, PGPORT=str(port),
                    PGDATABASE=DB, PGUSER=USER, PGPASSWORD=password, POSTGRES_HOST=HOST, POSTGRES_PORT=str(port),
                    POSTGRES_DB=DB, POSTGRES_USER=USER, POSTGRES_PASSWORD=password)
        return env, urls, [base, "/var/run/postgresql"], ["-c", "listen_addresses=" + HOST]
    if kind == "mysql":
        env = dict(MYSQL_DATABASE=DB, MYSQL_USER=USER, MYSQL_PASSWORD=password,
                   MYSQL_ROOT_PASSWORD=secrets.token_hex(24))
        urls = dict(MYSQL_URL="mysql://" + account + "/" + DB, MYSQL_HOST=HOST, MYSQL_PORT=str(port),
                    MYSQL_DATABASE=DB, MYSQL_USER=USER, MYSQL_PASSWORD=password)
        volumes = ["/var/lib/mysql", "/var/run/mysqld", "/var/lib/mysql-files"]
        return env, urls, volumes, ["--bind-address=" + HOST, "--mysqlx=0"]
    if kind == "redis":
        urls = dict(REDIS_URL=f"redis://:{password}@{address}/0", REDIS_HOST=HOST, REDIS_PORT=str(port),
                    REDIS_PASSWORD=password)
        args = ["sh", "-ec", """printf 'requirepass %s\\n' "$REDISCLI_AUTH" | exec redis-server - --bind 127.0.0.1"""]
        return dict(REDISCLI_AUTH=password), urls, ["/data"], args
    env = dict(RABBITMQ_DEFAULT_USER=USER, RABBITMQ_DEFAULT_PASS=password, RABBITMQ_NODENAME="rabbit@localhost",
               RABBITMQ_SERVER_ADDITIONAL_ERL_ARGS="+S 2:2 +A 4")
    urls = dict(AMQP_URL="amqp://" + account + "/%2F", RABBITMQ_URL="amqp://" + account + "/%2F",
                RABBITMQ_HOST=HOST, RABBITMQ_PORT=str(port), RABBITMQ_USER=USER, RABBITMQ_PASSWORD=password)
    return env, urls, ["/var/lib/rabbitmq", "/var/log/rabbitmq"], []


@contextmanager
def service(gate, container, kind, digest, platform, env, volumes, command):
    # Secrets are generated locally. Pass them via a private, short-lived file, never in argv.
    options = ["--network", "container:" + container, "--user", SERVICES[kind][1],
               "--platform", platform, "--pull=never", "--read-only", "--cap-drop=ALL",
               "--security-opt=no-new-privileges", "--pids-limit=256", "--memory=1g", "--log-driver=none"]
    for directory in ["/tmp", *volumes]:
        options += ["--tmpfs", directory + ":rw,nosuid,nodev,noexec,mode=1777,size=512m"]
    identifier = None
    try:
        with gate.defer_term(), tempfile.NamedTemporaryFile(mode="w", encoding="ascii") as file:
            for key, value in env.items():
                file.write(f"{key}={value}\n")
            file.flush()
            result = gate.docker("create", *options, "--env-file", file.name, digest, *command)
            if not CONTAINER.fullmatch(result):
                raise ValueError("service-start")
            identifier = result
        gate.docker("start", identifier)
        yield identifier
    finally:
        if identifier:
            with gate.defer_term():
                try:
                    gate.docker("rm", "--force", "--volumes", identifier)
                except gate.Refused:
                    raise ValueError("service-start") from None


# The pinned Python runner and the broker share one private loopback. Check actual queue delivery.
BROKER_CLIENT = """
import base64, http.client, json, sys
credentials, sample = json.load(sys.stdin)
headers = {"Authorization":"Basic " + base64.b64encode(credentials.encode()).decode(),
           "Content-Type":"application/json"}

def call(method, path, body=None):
    conn = http.client.HTTPConnection("127.0.0.1", 15672, timeout=4)
    try:
        conn.request(method, "/api/" + path, None if body is None else json.dumps(body), headers)
        response = conn.getresponse()
        if not 200 <= response.status < 300:
            sys.exit(1)
        raw = response.read(1048576)
        return json.loads(raw) if raw else None
    finally:
        conn.close()

if sample is None:
    print(call("GET", "overview")["rabbitmq_version"])
else:
    queue = "queues/%2F/" + sample
    call("PUT", queue, {"durable":True, "auto_delete":False, "arguments":{}})
    message = {"properties":{}, "routing_key": sample, "payload":sample, "payload_encoding":"string"}
    if not call("POST", "exchanges/%2F/amq.default/publish", message)["routed"]:
        sys.exit(1)
    data = call("POST", queue + "/get", {"count":1, "ackmode":"ack_requeue_false", "encoding":"auto"})
    call("DELETE", queue)
    print(data[0]["payload"])
"""


def database_client(kind):
    if kind == "postgres":
        return ["psql", "-XqAt", "-h", HOST, "-U", USER, "-d", DB, "-v", "ON_ERROR_STOP=1"]
    return ["sh", "-ec", 'export MYSQL_PWD="$MYSQL_PASSWORD"; exec mysql --batch --skip-column-names '
            '--connect-timeout=3 -h 127.0.0.1 -u "$MYSQL_USER" "$MYSQL_DATABASE"']


def probe(gate, kind, service_id, runner, password, sample=None):
    command = ["exec", "-i", service_id]
    if kind in {"mysql", "postgres"}:
        command += database_client(kind)
        sql = ("CREATE TEMPORARY TABLE probe (value_text VARCHAR(64));"
               f"INSERT INTO probe VALUES ('{sample}'); SELECT value_text FROM probe;"
               if sample else "SELECT VERSION();")
        output = gate.docker(*command, data=sql, timeout=8)
        return output if sample else output.removeprefix("PostgreSQL ")
    if kind == "redis":
        command += ["redis-cli", "--raw", "-h", HOST]
        if sample:
            output = gate.docker(*command, data=f"SET probe {sample}\nGET probe\nDEL probe\n", timeout=8)
            if output.splitlines() == ["OK", sample, "1"]:
                return sample
            raise ValueError("service-data")
        output = gate.docker(*command, "INFO", "server", timeout=8)
        return next((line.split(":", 1)[1] for line in output.splitlines() if line.startswith("redis_version:")), "")
    return gate.docker("exec", "-i", runner, "/usr/local/bin/python3", "-IBS", "-c", BROKER_CLIENT,
                       data=json.dumps([f"{USER}:{password}", sample]), timeout=15)


def await_ready(gate, kind, identifier, runner, password, version):
    deadline = time.monotonic() + 90
    while True:
        try:
            actual = probe(gate, kind, identifier, runner, password)
        except gate.Refused:
            if time.monotonic() >= deadline or gate.docker(
                "inspect", "--format", "{{.State.Running}}", identifier) != "true":
                raise ValueError("service-start") from None
            time.sleep(1)
            continue
        if not re.match(re.escape(version) + r"(?=\D|$)", actual):
            raise ValueError("service-start")
        return


# These run only in the disposable service container. No SQL or dump crosses into the host.
DATABASE_COMMANDS = {
    "postgres": {
        "backup": 'pg_dump -Fc -h 127.0.0.1 -U "$POSTGRES_USER" -f /tmp/fixture.dump fixture',
        "restore": ('pg_restore -h 127.0.0.1 -U "$POSTGRES_USER" --exit-on-error '
                    '--clean --if-exists --create -d postgres /tmp/fixture.dump'),
    },
    "mysql": {
        "backup": ('export MYSQL_PWD="$MYSQL_ROOT_PASSWORD"; '
                   'mysqldump -u root --single-transaction --routines --events --hex-blob --set-gtid-purged=OFF '
                   '--add-drop-database --databases fixture > /tmp/fixture.sql'),
        "restore": 'export MYSQL_PWD="$MYSQL_ROOT_PASSWORD"; mysql --binary-mode -u root < /tmp/fixture.sql',
    },
}


def snapshot_database(gate, kind, identifier, operation, marker):
    # A temporary probe is present only in the dump. Restoration must actually bring it back.
    client = database_client(kind)
    table = "accept_" + marker
    if operation == "backup":
        gate.docker("exec", "-i", identifier, *client, timeout=10,
                    data=f"CREATE TABLE {table} (value_text VARCHAR(64)); INSERT INTO {table} VALUES ('{marker}');")
    gate.docker("exec", identifier, "sh", "-ec", DATABASE_COMMANDS[kind][operation], timeout=60)
    result = gate.docker("exec", "-i", identifier, *client, timeout=10,
                         data=f"SELECT value_text FROM {table}; DROP TABLE {table};")
    if result != marker:
        raise ValueError("service-data")


@contextmanager
def checkpoints(gate, runner, active, env, records):
    """Allow exactly two fixed operations in order, with no commands or paths supplied by the app."""
    if not active:
        yield
        return
    secret = env["SSPKS_CHECKPOINT"] = secrets.token_hex(24)
    stopped = Event()
    failed = Event()

    def serve():
        marker = secrets.token_hex(16)
        for operation in ("backup", "restore"):
            # Derive independent markers. Observing a request must not reveal its acknowledgement.
            def signal_path(action):
                return "/tmp/.accept-" + hashlib.sha256((secret + operation + action).encode()).hexdigest()

            try:
                while not stopped.wait(0.4):
                    result = gate.docker("exec", "-i", runner, "sh", "-ec",
                                         'read -r marker; if test -d "$marker"; then echo ready; fi',
                                         data=signal_path("request") + "\n", timeout=5)
                    if result == "ready":
                        break
                else:
                    return
                for kind, (identifier, password, version) in active.items():
                    if kind in DATABASE_COMMANDS:
                        snapshot_database(gate, kind, identifier, operation, marker)
                        info = "临时库快照已创建" if operation == "backup" else "临时库已恢复并读回备份探针"
                    elif operation == "restore":
                        # Recreate empty cache/queue state. Never reuse post-upgrade data as evidence.
                        gate.docker("restart", "--time=5", identifier, timeout=15)
                        await_ready(gate, kind, identifier, runner, password, version)
                        info = "已重启为空实例，未验证缓存或队列持久化"
                    else:
                        continue
                    label = operation if kind in DATABASE_COMMANDS else "reset"
                    records.append({"id": f"services.{kind}.{label}", "status": "PASSED",
                                    "detail": f"{SERVICES[kind][0]} {info}"})
                gate.docker("exec", runner, "mkdir", signal_path("done"), timeout=5)
            except Exception:
                failed.set()
                try:
                    gate.docker("exec", runner, "mkdir", signal_path("failed"), timeout=5)
                except Exception:
                    pass
                return

    thread = Thread(target=serve, name="acceptance-checkpoints")
    thread.start()
    try:
        yield
    finally:
        stopped.set()
        thread.join()
    if failed.is_set():
        raise ValueError("service-data")


@contextmanager
def dependencies(gate, container: str, services: list[dict], *, snapshots=True):
    """Start verified dependencies and expose ephemeral connection details only to the isolated app."""
    result, records, active = {}, [], {}
    with ExitStack() as stack:
        stage = "service-start"
        try:
            if services and (not CONTAINER.fullmatch(container) or gate.docker(
                    "inspect", "--format", "{{.HostConfig.NetworkMode}} {{.State.Running}}", container) != "none true"):
                raise ValueError(stage)
            for item in services:
                stage = "service-image"
                kind, version = item["kind"], item["version"]
                if set(item) != {"kind", "version"} or kind not in SERVICES or kind in active or not VERSION.fullmatch(version):
                    raise ValueError(stage)
                digest, platform = image(gate, kind, version)
                stage = "service-start"
                password = secrets.token_hex(24)
                env, urls, volumes, args = settings(kind, version, password)
                identifier = stack.enter_context(service(gate, container, kind, digest, platform, env, volumes, args))
                await_ready(gate, kind, identifier, container, password, version)
                stage = "service-data"
                sample = secrets.token_hex(16)
                if probe(gate, kind, identifier, container, password, sample) != sample:
                    raise ValueError(stage)
                result.update(urls)
                active[kind] = (identifier, password, version)
                records.append({"id": "services." + kind, "status": "PASSED",
                                "detail": f"{SERVICES[kind][0]} {version} 临时实例读写通过，镜像 {digest}"})
        except Exception:
            raise ValueError(stage) from None
        if "POSTGRES_URL" in result or "MYSQL_URL" in result:
            result["DATABASE_URL"] = result.get("POSTGRES_URL") or result["MYSQL_URL"]
        with checkpoints(gate, container, active if snapshots else {}, result, records):
            yield result, records
