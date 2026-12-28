"""Agent 客户端离线测试，不连接网络或执行 DSM 脚本。"""
import hashlib
import json
from pathlib import Path
import ssl
import sys
import tempfile
import unittest
from unittest.mock import patch

sys.path.insert(0, str(Path(__file__).resolve().parents[1] / "tools"))
import sspks_agent as agent


class AgentTest(unittest.TestCase):
    def setUp(self):
        self.temp = tempfile.TemporaryDirectory()
        self.addCleanup(self.temp.cleanup)
        self.root = Path(self.temp.name)
        self.config = {"url": "https://nas.example:8443", "device": "04dc788e-1973-4ec9-bcd9-6486453fb6c9"}
        self.code = "pair_" + "a"*43

    @patch("sspks_agent.os.access", return_value=True)
    @patch("sspks_agent.Path.is_file", return_value=True)
    @patch("sspks_agent.Path.exists", return_value=False)
    def test_dsm_transport_only_for_literal_tailnet_ip_without_interface(self, exists, is_file, access):
        for host in ("localhost", "127.0.0.1", "100.63.255.255", "100.128.0.0", "nas.example", "::1"):
            self.assertFalse(agent.userspace_available(host))
        self.assertTrue(agent.userspace_available("100.100.1.2"))
        access.return_value = False
        self.assertFalse(agent.userspace_available("100.100.1.2"))
        access.return_value = True
        exists.return_value = True
        self.assertFalse(agent.userspace_available("100.100.1.2"))

    @patch("sspks_agent.subprocess.Popen")
    @patch("sspks_agent.socket.create_connection")
    def test_no_retry_after_tcp_connect_or_certificate_failure(self, direct, client):
        with self.assertRaises(ssl.SSLCertVerificationError):
            with agent.platform_socket("100.100.1.2", 443):
                raise ssl.SSLCertVerificationError()
        direct.assert_called_once()
        client.assert_not_called()

    @patch("sspks_agent.http.client.HTTPSConnection")
    def test_verifies_certificate_and_never_follows_redirects(self, connect):
        response = connect.return_value.getresponse.return_value
        response.status = 302
        with self.assertRaises(agent.Invalid):
            agent.send(self.config, "pair", {}, self.code)
        self.assertEqual(connect.call_count, 1)
        context = connect.call_args.kwargs["context"]
        self.assertEqual(context.verify_mode, ssl.CERT_REQUIRED)
        self.assertTrue(context.check_hostname)
        self.assertGreaterEqual(context.minimum_version, ssl.TLSVersion.TLSv1_2)
        method, url, body, headers = connect.return_value.request.call_args.args
        self.assertEqual(method, "POST")
        self.assertNotIn(self.code, url)
        self.assertNotIn(self.code.encode(), body)
        self.assertEqual(headers["Authorization"], "Bearer " + self.code)
        for invalid in ("http://example.invalid", "https://admin@host", "https://host/?key=1", "https://host/path"):
            with self.assertRaises(agent.Invalid):
                agent.endpoint(dict(self.config, url=invalid))

    @patch("sspks_agent.send")
    def test_local_only_new_token_and_atomic_recovery(self, send):
        current = self.root / "agent.json"
        pending = self.root / "pending.json"
        with agent.locked(self.root):
            agent.exchange(self.root, self.config, "pair", self.code)
            stored = agent.read_state(current)
            self.assertEqual(current.stat().st_mode & 0o777, 0o600)
            self.assertNotIn(self.code, current.read_text())
            self.assertEqual(send.call_args.args[2], {"nextDigest": hashlib.sha256(stored["token"].encode()).hexdigest()})
            send.side_effect = TimeoutError()
            with self.assertRaises(TimeoutError):
                agent.exchange(self.root, stored, "rotate", stored["token"])
            self.assertEqual(stored, agent.read_state(current))
            candidate = agent.read_state(pending)
            self.assertNotEqual(stored["token"], candidate["token"])
            send.side_effect = None
            agent.recover(self.root)
            self.assertEqual(agent.read_state(current), candidate)
            self.assertFalse(pending.exists())
            current.chmod(0o644)
            with self.assertRaises(agent.Invalid):
                agent.read_state(current)

    @patch("sspks_agent.send")
    @patch("sspks_agent.collect", side_effect=agent.Invalid("cannot read"))
    def test_only_heartbeat_when_collection_fails(self, _, send):
        agent.save_pending(self.root / "agent.json", dict(self.config, token="agent_" + "e"*43))
        with self.assertRaises(agent.Invalid):
            agent.report(self.root)
        self.assertEqual(send.call_args.args[2], {"capabilities": ["heartbeat"]})

    @patch("sspks_agent.http.client.HTTPSConnection")
    def test_server_cannot_supply_a_command(self, connect):
        response = connect.return_value.getresponse.return_value
        response.status = 200
        response.read.return_value = json.dumps({"code": "0", "command": "ignored"}).encode()
        with patch("sspks_agent.subprocess.run") as execute:
            agent.send(self.config, "report", agent.HEARTBEAT, "agent_" + "b"*43)
            execute.assert_not_called()


class AcceptanceTransportTest(unittest.TestCase):
    def test_flow_streams_only_permitted_file(self):
        import contextlib
        import io
        responses = [b'{"deviceId":"test","bytes":5}\n', b'OK\nhello', b'OK\n', b'']
        calls = []

        @contextlib.contextmanager
        def exchange(config, operation, payload, token):
            calls.append((operation, payload["sequence"], payload["lines"]))
            yield io.BytesIO(responses.pop(0))

        wire = io.BytesIO(b'HELLO hash\nPASS BASELINE\nALLOW UPLOAD\nPASS SHA\nALLOW INSTALL\nPASS INSTALL\nEND\n')
        output = io.BytesIO()
        with patch.object(agent, "request", exchange):
            agent.relay({"device": "test", "token": "fixture"}, "ticket", wire, output)
        self.assertEqual(output.getvalue(), b'{"deviceId":"test","bytes":5}\nOK\nhelloOK\n')
        self.assertEqual([c[1] for c in calls], [1, 2, 3, 4])
        self.assertEqual(calls[-1][-1], "PASS INSTALL\nEND\n")

    def test_invalid_paths_and_cross_device_job_never_reach_helper(self):
        import io
        for path in ("../admin", "/data", "-q", "data|sh", "a/../b", "a;echo"):
            with self.assertRaises(agent.Invalid):
                agent.path_states("App", [path])
        output = io.BytesIO()
        with self.assertRaises(agent.Invalid):
            agent.forward(io.BytesIO(b'{"deviceId":"other","bytes":5}\n'), "HELLO", output, 0, "test")
        self.assertFalse(output.getvalue())
        with self.assertRaises(agent.Invalid):
            agent.forward(io.BytesIO(b"OK\nshort"), "ALLOW UPLOAD", output, 10, "test")
        with self.assertRaises(agent.Invalid):
            agent.forward(io.BytesIO(b"ERR\n"), "ALLOW INSTALL", output, 0, "test")


    def test_incomplete_response_cannot_grant_permission(self):
        import io
        for data in (b"OK", b"OK\nextra"):
            sink = io.BytesIO()
            with self.assertRaises(agent.Invalid):
                agent.forward(io.BytesIO(data), "ALLOW CLEANUP", sink, 0, "test")
            self.assertEqual(sink.getvalue(), b"")

    def test_disconnect_drops_ticket_and_polls_again(self):
        with patch.object(agent.sys, "argv", ["agent", "accept-test", "--device", "lab"]), \
                patch.object(agent, "read_state", return_value={"device":"lab"}), \
                patch.object(agent, "accept_once", side_effect=[TimeoutError(), agent.Unauthorized()]) as accept, \
                patch.object(agent.time, "sleep") as delay, patch.object(agent.sys, "stderr"):
            with self.assertRaises(agent.Unauthorized):
                agent.main()
            delay.assert_called_once_with(10)
            self.assertEqual(accept.call_count, 2)


if __name__ == "__main__":
    unittest.main()
