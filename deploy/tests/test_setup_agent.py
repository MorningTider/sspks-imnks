"""使用隔离 HOME、临时证书和回环 HTTPS 验证通过 SSH 标准输入发送的安装程序。"""
import base64
import fcntl
import hashlib
from http.server import BaseHTTPRequestHandler, HTTPServer
import json
import os
from pathlib import Path
import ssl
import subprocess
import sys
import tempfile
import threading
import time
import unittest
import uuid


HERE = Path(__file__).resolve().parents[1]
DEVICE = HERE.parent / "server/src/main/resources/device"
INSTALLER = (DEVICE / "setup_agent.py").read_text(encoding="utf-8")
# 仅将探测目录指向模拟的 DSM 文件树，真实系统的 python3 不能掩盖查找失败。
BOOTSTRAP = (DEVICE / "agent_python.sh").read_text(encoding="utf-8").replace(" /", ' "$HOME"/')
AGENT = (HERE / "tools/sspks_agent.py").read_text(encoding="utf-8")
INVENTORY = "DSM|synology_example|7.2-64570\nSPACE|1000\nPORTS|1\nPKG|example|Example|1.0-1|RUNNING|80\nEND\n"
UPDATED = INVENTORY.replace("END\n", "RESOURCES|0.00|1024|0|0.53|78\nEND\n")
NEW_SCRIPT = "# 监控\ncat <<'TEST'\n" + UPDATED + "TEST\n"
CODE = "pair_" + "q" * 43

# 仅替换测试子进程的轮询等待。用私有目录的标志文件退出，不扫描进程或按名称发信号。
# 即使测试进程意外中止，独立子进程也会在 15 秒后退出。
TEST_CLOCK = """
if __name__ == "__main__":
    from pathlib import Path
    import os, signal, time
    signal.alarm(15)
    _sleep = time.sleep
    def wait_for_stop(seconds):
        Path("test-ready").write_text(str(os.getpid()))
        while not Path("test-stop").exists():
            if Path("test-tick").exists():
                Path("test-tick").unlink()
                return
            _sleep(0.02)
        raise SystemExit(0)
    time.sleep = wait_for_stop
"""


def digest(value):
    return hashlib.sha256(value.encode("ascii")).hexdigest()


def add_interpreter(home, relative, script=None):
    path = home / relative
    path.parent.mkdir(parents=True, exist_ok=True)
    if script is None:
        path.symlink_to(sys.executable)
    else:
        path.write_text("#!/bin/sh\n" + script + "\n")
        path.chmod(0o700)
    return path


def run_installer(home, script):
    return subprocess.run(["/bin/sh", "-c", BOOTSTRAP], cwd=home, input=script.encode("utf-8"),
                          env={"HOME": str(home), "PATH": str(home / "untrusted")},
                          capture_output=True, timeout=12)


class InterpreterProbeTest(unittest.TestCase):
    def setUp(self):
        temp = tempfile.TemporaryDirectory()
        self.addCleanup(temp.cleanup)
        self.home = Path(temp.name).resolve()

    def test_missing_permission_version_and_runtime_are_distinct(self):
        add_interpreter(self.home, "untrusted/python3")
        add_interpreter(self.home, "usr/local/bin/python3.12-config.1")
        add_interpreter(self.home, "var/packages/Python3Helper/target/bin/python3")
        self.assertEqual(run_installer(self.home, "").returncode, 10)
        old = add_interpreter(self.home, "usr/bin/python3", "exit 19")
        old.chmod(0o600)
        self.assertEqual(run_installer(self.home, "").returncode, 21)
        old.chmod(0o700)
        self.assertEqual(run_installer(self.home, "").returncode, 19)
        add_interpreter(self.home, "usr/local/bin/python3.11", "exit 1")
        self.assertEqual(run_installer(self.home, "").returncode, 20)

    def test_fallback_preserves_stdin_and_isolates_user_environment(self):
        add_interpreter(self.home, "usr/bin/python3", "read -r line\nexit 19")
        add_interpreter(self.home, "usr/local/bin/python3.10", "exit 1")
        add_interpreter(self.home, "var/packages/Python3.12/target/bin/python3.12")
        result = run_installer(self.home, "import sys\nprint(sys.flags.isolated, sys.flags.no_site, sys.dont_write_bytecode)\n")
        self.assertEqual(result.returncode, 0)
        self.assertEqual(result.stdout, b"1 1 True\n")


class Platform(BaseHTTPRequestHandler):
    def log_message(self, *args):
        pass

    def do_POST(self):
        service = self.server
        body = json.loads(self.rfile.read(int(self.headers["Content-Length"])))
        token = self.headers.get("Authorization", "").removeprefix("Bearer ")
        route = "/api/device-agent/" + service.device + "/"
        operation = self.path.removeprefix(route)
        service.requests.append((operation, body))
        allowed = False
        if operation == "pair" and token == CODE and service.digest is None and not service.reject_pair:
            service.digest = body["nextDigest"]
            allowed = True
        elif operation == "report" and token.startswith("agent_") and digest(token) == service.digest:
            allowed = not service.reject_report
        payload = b'{"code":"0"}' if allowed else b'{"msg":"private-test-detail"}'
        self.send_response(200 if allowed else 403)
        self.send_header("Content-Type", "application/json")
        self.send_header("Content-Length", str(len(payload)))
        self.end_headers()
        self.wfile.write(payload)


class SetupAgentTest(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        temp = tempfile.TemporaryDirectory()
        cls.addClassCleanup(temp.cleanup)
        root = Path(temp.name)
        config = root / "openssl.cnf"
        config.write_text("[req]\nprompt=no\ndistinguished_name=name\nx509_extensions=ext\n"
                          "[name]\nCN=localhost\n[ext]\nsubjectAltName=IP:127.0.0.1,IP:100.100.1.2\n"
                          "basicConstraints=critical,CA:TRUE\n")
        cert = root / "public.pem"
        key = root / "key.pem"
        subprocess.run(["openssl", "req", "-x509", "-newkey", "rsa:2048", "-nodes", "-days", "1",
                        "-sha256", "-config", str(config), "-keyout", str(key), "-out", str(cert)],
                       env={"HOME": str(root), "PATH": os.environ.get("PATH", os.defpath)},
                       check=True, capture_output=True, timeout=15)
        cls.ca = cert.read_text(encoding="ascii")
        cls.tls = ssl.SSLContext(ssl.PROTOCOL_TLS_SERVER)
        cls.tls.load_cert_chain(str(cert), str(key))

    def setUp(self):
        home = tempfile.TemporaryDirectory()
        self.addCleanup(home.cleanup)
        self.home = Path(home.name).resolve()
        add_interpreter(self.home, "var/packages/Python3.14/target/usr/local/bin/python3.14")
        self.device = str(uuid.uuid4())
        self.state = self.home / ".sspks-agent" / self.device
        self.server = HTTPServer(("127.0.0.1", 0), Platform)
        self.addCleanup(self.server.server_close)
        self.server.socket = self.tls.wrap_socket(self.server.socket, server_side=True)
        self.server.device = self.device
        self.server.digest = None
        self.server.requests = []
        self.server.reject_pair = self.server.reject_report = False
        worker = threading.Thread(target=self.server.serve_forever, args=(0.05,), daemon=True)
        worker.start()
        self.addCleanup(worker.join, 2)
        self.addCleanup(self.server.shutdown)
        self.addCleanup(self.stop_runner)

    def invoke(self, call, expected, prelude):
        script = INSTALLER + "\n" + prelude + "\n" + call + "\n"
        result = run_installer(self.home, script)
        # 避免断言失败时将潜在敏感内容写入测试日志。
        self.assertEqual(result.returncode, expected)
        self.assertEqual((len(result.stdout), len(result.stderr)), (0, 0))

    def check(self, expected=0, prelude="", device=None):
        self.invoke("check(" + json.dumps(device or self.device) + ")", expected, prelude)

    def install(self, expected=0, prelude="", **options):
        data = dict(device=self.device, url="https://127.0.0.1:" + str(self.server.server_port),
                    ca=self.ca, code=CODE, agent=TEST_CLOCK + AGENT,
                    inventory="cat <<'TEST'\n" + INVENTORY + "TEST\n")
        data.update(options)
        encoded = base64.b64encode(json.dumps(data).encode("utf-8")).decode("ascii")
        self.invoke("install('" + encoded + "')", expected, prelude)
        if expected == 0:
            self.wait_for((self.state / "test-ready").is_file, "后台进程未进入轮询")
            self.assertTrue(self.running())

    def collector(self, expected, upgrade=False, inventory=NEW_SCRIPT, prelude="", **options):
        data = dict(device=self.device, url="https://127.0.0.1:" + str(self.server.server_port),
                    sha256=hashlib.sha256(inventory.encode("utf-8")).hexdigest(), upgrade=upgrade)
        if upgrade:
            data.update(agent=AGENT, inventory=inventory)
        data.update(options)
        encoded = base64.b64encode(json.dumps(data).encode("utf-8")).decode("ascii")
        self.invoke("collector('" + encoded + "')", expected, prelude)

    def state_snapshot(self):
        # Preserve inode and modification time in the assertion without logging credentials.
        return {p.name: (p.stat().st_ino, p.stat().st_mode, p.stat().st_mtime_ns,
                         hashlib.sha256(p.read_bytes()).hexdigest()) for p in self.state.iterdir()}

    def wait_for(self, condition, message):
        deadline = time.monotonic() + 3
        while not condition():
            if time.monotonic() >= deadline:
                self.fail(message)
            time.sleep(0.02)

    def running(self):
        runner = self.state / ".runner"
        if not runner.is_file():
            return False
        with runner.open("rb") as lock:
            try:
                fcntl.flock(lock, fcntl.LOCK_EX | fcntl.LOCK_NB)
            except BlockingIOError:
                return True
        return False

    def stop_runner(self):
        if not self.running():
            return
        stop = self.state / "test-stop"
        stop.touch()
        self.wait_for(lambda: not self.running(), "测试子进程未释放独占锁")
        stop.unlink()
        (self.state / "test-ready").unlink(missing_ok=True)

    def test_collector_check_is_read_only_and_upgrade_is_idempotent_without_restarting(self):
        self.collector(34)
        self.assertFalse(self.state.parent.exists())
        self.install()
        script = self.state / "inventory.sh"
        script.chmod(0o700)
        before = self.state_snapshot()
        self.collector(32, prelude="os.access = lambda path, mode: not (mode & os.W_OK)")
        self.collector(0, inventory=script.read_text())
        self.assertEqual(self.state_snapshot(), before)
        self.assertEqual(len(self.server.requests), 2)
        self.collector(33, upgrade=True)
        self.assertEqual(script.read_text(), NEW_SCRIPT)
        self.assertEqual(script.stat().st_mode & 0o7777, 0o700)
        self.assertNotEqual(script.stat().st_ino, before["inventory.sh"][0])
        before.pop("inventory.sh")
        after = self.state_snapshot()
        self.assertEqual({k: v for k, v in after.items() if k != "inventory.sh"}, before)
        self.collector(0)
        self.collector(0, upgrade=True)
        self.assertEqual(self.state_snapshot(), after)
        self.assertEqual([op for op, _ in self.server.requests], ["pair", "report", "report"])
        self.assertEqual(self.server.requests[-1][1]["inventory"], UPDATED)
        (self.state / "test-tick").touch()
        self.wait_for(lambda: len(self.server.requests) > 3, "后台进程没有继续上报")
        self.assertEqual(self.server.requests[3][1]["inventory"], UPDATED)
        self.assertTrue(self.running())

    def test_collector_rejects_unmanaged_offline_pending_and_concurrent_updates(self):
        self.install()
        before = self.state_snapshot()
        self.collector(12, upgrade=True, url="https://127.0.0.1:1")
        self.collector(34, upgrade=True, device=str(uuid.uuid4()))
        with (self.state / ".lock").open("rb") as lock:
            fcntl.flock(lock, fcntl.LOCK_EX)
            self.collector(37)
            self.collector(37, upgrade=True)
        pending = self.state / "pending.json"
        pending.touch()
        self.collector(34, upgrade=True)
        pending.unlink()
        self.assertEqual(self.state_snapshot(), before)
        self.stop_runner()
        self.collector(34, upgrade=True)
        (self.state / ".runner").unlink()
        self.collector(34)
        self.assertFalse((self.state / ".runner").exists())
        self.assertEqual(len(self.server.requests), 2)

    def test_collector_checks_file_identity_and_existing_pairing(self):
        self.install()
        for name in ("inventory.sh", "sspks_agent.py", "agent.json", ".lock", ".runner", "ca.pem"):
            with self.subTest(name=name):
                path = self.state / name
                moved = path.rename(self.home / "saved")
                try:
                    path.symlink_to(moved)
                    self.collector(29, upgrade=True)
                finally:
                    path.unlink(missing_ok=True)
                    moved.rename(path)
        script = self.state / "inventory.sh"
        os.link(script, self.home / "other")
        self.collector(23, upgrade=True)
        (self.home / "other").unlink()
        script.chmod(0o666)
        self.collector(11, upgrade=True)
        script.chmod(0o600)
        state = self.state / "agent.json"
        original = json.loads(state.read_text())
        for change in ({"device": str(uuid.uuid4())}, {"token": "invalid"}, {"ca": str(self.home / "outside")}):
            state.write_text(json.dumps({**original, **change}))
            self.collector(12, upgrade=True)
        self.assertEqual(len(self.server.requests), 2)

    def test_collector_uses_only_bundled_client_and_accepts_unavailable_counters(self):
        self.install()
        program = self.state / "sspks_agent.py"
        program.write_text('raise SystemExit(91)\n')
        (self.state / "inventory.sh").write_text("touch old-script-ran\nexit 1\n")
        sparse = NEW_SCRIPT.replace("0.00|1024|0|0.53|78", "||||")
        self.collector(33, upgrade=True, inventory=sparse)
        self.assertFalse((self.state / "old-script-ran").exists())
        self.assertEqual(program.read_text(), 'raise SystemExit(91)\n')
        self.assertIn("RESOURCES|||||\nEND\n", self.server.requests[-1][1]["inventory"])

    def test_collector_never_publishes_invalid_timed_out_or_unacknowledged_script(self):
        self.install()
        before = self.state_snapshot()
        for invalid in ("echo private-test-detail >&2\nexit 1\n", NEW_SCRIPT.replace(UPDATED, INVENTORY),
                        NEW_SCRIPT.replace("0.00|1024", "1"), NEW_SCRIPT.replace("0.00", "unknown"),
                        NEW_SCRIPT.replace("END\n", "RESOURCES|||||\nEND\n")):
            self.collector(35, upgrade=True, inventory=invalid)
        self.collector(35, upgrade=True, sha256="0" * 64, inventory="touch bad-digest\n")
        self.collector(35, upgrade=True, prelude="""
def interrupt(*args, **kwargs):
    signal.raise_signal(signal.SIGALRM)
socket.create_connection = interrupt
""")
        self.assertEqual(len(self.server.requests), 2)
        self.server.reject_report = True
        self.collector(35, upgrade=True)
        self.assertEqual(len(self.server.requests), 3)
        self.assertEqual(self.state_snapshot(), before)
        self.assertTrue(self.running())

    def test_collector_rechecks_the_live_lock_and_preserves_intervening_edits_after_report(self):
        self.install()
        before = self.state_snapshot()
        race = """
_load = load_agent
def race_after_report(program):
    agent = _load(program)
    send = agent.send
    def send_and_swap(*args):
        send(*args)
        swap()
    agent.send = send_and_swap
    return agent
load_agent = race_after_report
"""
        try:
            self.collector(35, upgrade=True, prelude=race + """
def swap():
    Path(".runner").rename("active")
    Path(".runner").touch()
""")
        finally:
            (self.state / "active").replace(self.state / ".runner")
        self.assertEqual(self.state_snapshot(), before)
        self.collector(35, upgrade=True, prelude=race + """
def swap():
    Path("inventory.sh").write_text("# concurrent change")
""")
        self.assertEqual((self.state / "inventory.sh").read_text(), "# concurrent change")
        self.assertFalse((self.state / ".inventory.sh.previous").exists())
        self.assertEqual(len(self.server.requests), 4)
        self.assertTrue(self.running())

    def test_collector_atomic_commit_rollback_and_recovery_evidence(self):
        self.install()
        before = self.state_snapshot()
        broken = """
_replace = os.replace
def fail_after_rename(source, target):
    if Path(target) == Path('inventory.sh'):
        if Path(source) == Path('.inventory.sh.previous'):
            if fail_restore:
                raise OSError(errno.EIO, 'private-test-detail')
        else:
            _replace(source, target)
            raise OSError(errno.EIO, 'private-test-detail')
    _replace(source, target)
os.replace = fail_after_rename
"""
        self.collector(35, upgrade=True, prelude=broken + "fail_restore = False")
        self.assertEqual(self.state_snapshot(), before)
        self.collector(36, upgrade=True, prelude=broken + "fail_restore = True")
        self.assertEqual(self.state_snapshot()[".inventory.sh.previous"], before["inventory.sh"])
        self.collector(36, upgrade=True)
        self.assertEqual(self.state_snapshot()[".inventory.sh.previous"], before["inventory.sh"])
        self.assertTrue(self.running())

    def test_dsm_userspace_transport_pairs_and_reports_without_exposing_token(self):
        # Only relay opaque TLS records. This fixture must never receive a token on argv.
        cli = self.home / "tailscale"
        cli.write_text(f"""#!{sys.executable}
import os, select, socket, sys
if sys.argv[1:] != ["nc", "100.100.1.2", "{self.server.server_port}"]:
    raise SystemExit(1)
with socket.socket(fileno=0) as client, socket.create_connection(("127.0.0.1", {self.server.server_port})) as upstream:
    while True:
        ready, _, _ = select.select([client, upstream], [], [], 3)
        if not ready:
            break
        for side in ready:
            block = side.recv(65536)
            if not block:
                # Preserve the return path for the client's TLS close after upstream EOF.
                if side is upstream:
                    client.shutdown(socket.SHUT_WR)
                    client.settimeout(2)
                    while client.recv(65536):
                        pass
                raise SystemExit(0)
            (upstream if side is client else client).sendall(block)
""")
        cli.chmod(0o700)
        simulated = AGENT.replace('Path("/var/packages/Tailscale/target/bin/tailscale")', f'Path({str(cli)!r})')
        simulated = simulated.replace('Path("/sys/class/net/tailscale0")', f'Path({str(self.home / "no-tun")!r})')
        simulated = simulated.replace('direct = socket.create_connection((host, port), timeout=3)', 'raise socket.timeout()')
        self.install(agent=TEST_CLOCK + simulated, url=f"https://100.100.1.2:{self.server.server_port}")
        self.assertEqual([op for op, _ in self.server.requests], ["pair", "report"])
        (self.state / "test-tick").touch()
        self.wait_for(lambda: len(self.server.requests) > 2, "后续上报失败")
        self.assertEqual([op for op, _ in self.server.requests], ["pair", "report", "report"])

    def test_python38_socket_timeout_is_network_failure(self):
        # Up through Python 3.9 socket.timeout was a separate OSError.
        self.install(14, prelude="""
class LegacyTimeout(OSError):
    pass
socket.timeout = LegacyTimeout
def fail(*args, **kwargs):
    raise socket.timeout("timed out")
socket.create_connection = fail
""")
        self.assertTrue((self.state / "pending.json").exists())
        self.assertFalse((self.state / "agent.json").exists())
        self.assertEqual(self.server.requests, [])

    def test_pair_first_report_singleton_and_offline_restart(self):
        self.install()
        self.assertEqual([op for op, _ in self.server.requests], ["pair", "report"])
        first = self.server.requests[1][1]
        self.assertEqual(first["inventory"], INVENTORY)
        self.assertIn("inventory-v1", first["capabilities"])
        self.assertGreater(first["capturedAt"], 0)
        stored = (self.state / "agent.json").read_text()
        self.assertTrue(CODE not in stored)
        self.assertEqual(digest(json.loads(stored)["token"]), self.server.digest)
        self.assertEqual((self.state / "ca.pem").read_text(), self.ca)
        self.assertFalse((self.state / "pending.json").exists())
        for path in [self.state.parent, self.state, *self.state.iterdir()]:
            self.assertEqual(path.stat().st_mode & 0o077, 0)
        self.install(18, code="")
        self.assertEqual(len(self.server.requests), 2)
        self.stop_runner()
        self.install(code="")
        self.assertEqual([op for op, _ in self.server.requests], ["pair", "report", "report"])
        self.assertEqual(self.server.requests[-1][1]["inventory"], INVENTORY)
        self.assertTrue((self.state / "agent.json").read_text() == stored)
        (self.state / "test-tick").touch()
        self.wait_for(lambda: len(self.server.requests) >= 4, "后台进程未继续上报")
        self.assertEqual(self.server.requests[3][0], "report")
        self.assertEqual(self.server.requests[3][1]["inventory"], INVENTORY)

    def test_untrusted_certificate_and_bad_inventory_do_not_pair(self):
        self.install(13, ca="")
        self.install(16, inventory="echo private-test-detail >&2\nexit 1\n")
        self.assertEqual(self.server.requests, [])
        self.assertFalse((self.state / "agent.json").exists())
        self.assertFalse(self.running())

    def test_no_credential_or_rejected_pair_cannot_start_runner(self):
        self.install(12, code="")
        self.server.reject_pair = True
        self.install(15)
        self.assertFalse((self.state / "pending.json").exists())
        self.assertFalse((self.state / "agent.json").exists())
        self.assertFalse(self.running())

    def test_failure_after_pair_preserves_credential_and_allows_retry(self):
        self.server.reject_report = True
        self.install(16)
        self.assertFalse(self.running())
        self.assertTrue((self.state / "agent.json").is_file())
        self.server.reject_report = False
        self.install(code="")
        self.assertEqual([op for op, _ in self.server.requests], ["pair", "report", "report"])

    def test_early_exit_is_not_success_and_different_origin_cannot_reuse_identity(self):
        disabled = 'if __name__ == "__main__": raise SystemExit(1)\n' + AGENT
        self.install(17, agent=disabled)
        self.assertFalse(self.running())
        stored = (self.state / "agent.json").read_bytes()
        self.install(12, code="", url="https://127.0.0.1:1")
        self.assertTrue((self.state / "agent.json").read_bytes() == stored)
        self.assertEqual([op for op, _ in self.server.requests], ["pair", "report"])

    def test_repair_parent_requires_explicit_consent_and_first_pairing(self):
        base = self.state.parent
        base.mkdir()
        base.chmod(0o755)
        self.home.chmod(0o755)
        self.check(30)
        self.install(30)
        self.install(30, repairEmpty="true")
        self.install(30, repairEmpty=1)
        self.install(30, repairEmpty=True, code="")
        self.install(15, repairEmpty=True, code="invalid")
        self.assertEqual(base.stat().st_mode & 0o7777, 0o755)
        self.assertEqual(list(base.iterdir()), [])
        self.assertEqual(self.server.requests, [])
        self.install(repairEmpty=True)
        self.assertEqual(self.home.stat().st_mode & 0o7777, 0o755)
        self.assertEqual(base.stat().st_mode & 0o7777, 0o700)
        self.assertEqual([op for op, _ in self.server.requests], ["pair", "report"])

    def test_repair_empty_device_directory_only(self):
        self.state.parent.mkdir(mode=0o700)
        self.state.mkdir()
        self.state.chmod(0o777)
        self.check(31)
        self.install(31, repairEmpty=False)
        self.assertEqual(self.state.stat().st_mode & 0o7777, 0o777)
        self.assertEqual(list(self.state.iterdir()), [])
        self.install(repairEmpty=True)
        self.assertEqual(self.state.stat().st_mode & 0o7777, 0o700)
        self.assertEqual([op for op, _ in self.server.requests], ["pair", "report"])

    def test_fresh_directories_inheriting_broad_permissions_are_secured_before_use(self):
        self.install(prelude="""
_mkdir = Path.mkdir
def inherit_permissions(path, *args, **kwargs):
    existed = path.exists()
    _mkdir(path, *args, **kwargs)
    if not existed:
        path.chmod(0o755)
Path.mkdir = inherit_permissions
""")
        for path in (self.state.parent, self.state):
            self.assertEqual(path.stat().st_mode & 0o7777, 0o700)
        self.assertEqual([op for op, _ in self.server.requests], ["pair", "report"])

    def test_repair_refuses_nonempty_directories_and_symlinks_at_both_levels(self):
        other = self.home / "elsewhere"
        other.mkdir()
        other.chmod(0o755)
        for path in (self.state.parent, self.state):
            path.symlink_to(other)
            self.check(29)
            self.install(29, repairEmpty=True)
            self.assertTrue(path.is_symlink())
            self.assertEqual(other.stat().st_mode & 0o7777, 0o755)
            self.assertEqual(list(other.iterdir()), [])
            path.unlink()
            path.mkdir()
            path.chmod(0o755)
            marker = path / ".existing"
            marker.write_text("preserve")
            self.check(11)
            self.install(11, repairEmpty=True)
            self.assertEqual(path.stat().st_mode & 0o7777, 0o755)
            self.assertEqual(list(path.iterdir()), [marker])
            self.assertEqual(marker.read_text(), "preserve")
            path.chmod(0o700)
        self.assertEqual(self.server.requests, [])

    def test_repair_rejects_special_bits_missing_owner_access_wrong_owner_and_failed_chmod(self):
        base = self.state.parent
        base.mkdir()
        for mode in (0o1755, 0o555):
            base.chmod(mode)
            self.check(11)
            self.install(11, repairEmpty=True)
            self.assertEqual(base.stat().st_mode & 0o7777, mode)
        base.chmod(0o755)
        self.install(24, "os.getuid = lambda: -1", repairEmpty=True)
        self.install(11, "os.fchmod = lambda fd, mode: None", repairEmpty=True)
        self.install(25, "def denied(fd, mode): raise PermissionError(errno.EACCES, 'private')\nos.fchmod = denied",
                     repairEmpty=True)
        self.assertEqual(base.stat().st_mode & 0o7777, 0o755)
        self.assertEqual(list(base.iterdir()), [])
        self.assertEqual(self.server.requests, [])

    def test_concurrent_creation_does_not_count_as_new_and_open_rechecks_identity(self):
        base = self.state.parent
        self.install(23, """
def race(path, *args, **kwargs):
    os.mkdir(path)
    path.chmod(0o755)
    os.mkdir(path)
Path.mkdir = race
""")
        self.assertEqual(base.stat().st_mode & 0o7777, 0o755)
        self.install(11, """
_open = os.open
def swap(path, flags, *args, **kwargs):
    assert flags & os.O_NOFOLLOW and flags & os.O_DIRECTORY
    path.rename(path.with_name("original"))
    path.mkdir()
    path.chmod(0o755)
    return _open(path, flags, *args, **kwargs)
os.open = swap
""", repairEmpty=True)
        for path in (base, self.home / "original"):
            self.assertEqual(path.stat().st_mode & 0o7777, 0o755)
            self.assertEqual(list(path.iterdir()), [])
        self.assertEqual(self.server.requests, [])

    def test_rechecks_emptiness_after_chmod_before_writing_any_files(self):
        base = self.state.parent
        base.mkdir()
        base.chmod(0o755)
        self.install(11, """
_chmod = os.fchmod
def insert(fd, mode):
    (Path.home() / ".sspks-agent" / "intruder").touch()
    _chmod(fd, mode)
os.fchmod = insert
""", repairEmpty=True)
        self.assertEqual(list(base.iterdir()), [base / "intruder"])
        self.assertEqual(self.server.requests, [])

    def test_repair_rejects_parent_replaced_by_link_to_same_directory(self):
        self.state.parent.mkdir(mode=0o700)
        self.state.mkdir()
        self.state.chmod(0o755)
        self.install(29, """
_open = os.open
def swap_parent(path, flags, *args, **kwargs):
    fd = _open(path, flags, *args, **kwargs)
    moved = path.parent.with_name("moved")
    path.parent.rename(moved)
    path.parent.symlink_to(moved)
    return fd
os.open = swap_parent
""", repairEmpty=True)
        self.assertEqual(self.state.stat().st_mode & 0o7777, 0o755)
        self.assertEqual(list(self.state.iterdir()), [])
        self.assertEqual(self.server.requests, [])

    def test_preflight_never_creates_directories_or_opens_credentials(self):
        self.check(12, device="../invalid")
        self.check()
        self.assertFalse(self.state.parent.exists())
        self.state.parent.mkdir(mode=0o700)
        self.check()
        self.assertEqual(list(self.state.parent.iterdir()), [])
        self.state.mkdir(mode=0o700)
        state_file = self.state / "agent.json"
        state_file.write_text("private-test-detail")
        state_file.chmod(0o000)
        self.check()
        self.assertEqual(list(self.state.iterdir()), [state_file])
        self.assertEqual(state_file.stat().st_mode & 0o777, 0)
        self.assertEqual(self.server.requests, [])

    def test_follows_home_link_but_rejects_invalid_or_missing_home(self):
        link = self.home / "homes"
        volume = self.home / "volume"
        link.symlink_to(volume)
        redirect = 'os.environ["HOME"] = ' + repr(str(link))
        for prelude in ('del os.environ["HOME"]', 'os.environ["HOME"] = "."', redirect):
            self.check(22, prelude)
            self.install(22, prelude)
        self.assertEqual(self.server.requests, [])
        volume.mkdir()
        self.state = volume / ".sspks-agent" / self.device
        self.check(prelude=redirect)
        self.assertFalse(self.state.parent.exists())
        self.install(prelude=redirect)
        self.assertTrue(link.is_symlink())

    def test_existing_path_conflicts_and_access_denials_are_distinct(self):
        base = self.state.parent
        base.touch()
        self.check(23)
        self.install(23)
        self.assertTrue(base.is_file())
        base.unlink()
        base.mkdir(mode=0o700)
        for status, prelude in (
            (24, "os.getuid = lambda: -1"),
            (25, "os.access = lambda path, mode: not (mode & os.W_OK)"),
            (25, "os.access = lambda path, mode: not (mode & os.X_OK)"),
            (26, "import types\nos.statvfs = lambda path: types.SimpleNamespace(f_flag=os.ST_RDONLY)"),
            (27, "import types\nos.statvfs = lambda path: types.SimpleNamespace(f_flag=0, f_blocks=1, f_bavail=0)"),
        ):
            with self.subTest(status=status):
                self.check(status, prelude)
                self.install(status, prelude)
                self.assertEqual(list(base.iterdir()), [])
        self.assertEqual(self.server.requests, [])

    def test_storage_failures_during_install_do_not_become_network_or_pairing_errors(self):
        for error, status in (("EROFS", 26), ("ENOSPC", 27), ("EDQUOT", 27), ("EACCES", 25), ("EIO", 28)):
            # 模拟只读检查通过后，写入或文件锁仍因存储状态变化而失败。异常不带 filename。
            prelude = f"""
_open = os.open
def fail_lock(path, *args, **kwargs):
    if Path(path).name == ".lock":
        raise OSError(errno.{error}, "private-test-detail")
    return _open(path, *args, **kwargs)
os.open = fail_lock
"""
            with self.subTest(error=error):
                self.install(status, prelude)
        self.assertEqual(self.server.requests, [])


if __name__ == "__main__":
    unittest.main()
