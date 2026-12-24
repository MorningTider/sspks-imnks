"""Agent 客户端离线测试，不连接网络或执行 DSM 脚本。"""
import hashlib
import json
from pathlib import Path
import ssl
import tempfile
import unittest
from unittest.mock import patch

import sspks_agent as agent


class AgentTest(unittest.TestCase):
    def setUp(self):
        self.temp = tempfile.TemporaryDirectory()
        self.addCleanup(self.temp.cleanup)
        self.root = Path(self.temp.name)
        self.config = {"url": "https://nas.example:8443", "device": "04dc788e-1973-4ec9-bcd9-6486453fb6c9"}
        self.code = "pair_" + "a"*43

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


if __name__ == "__main__":
    unittest.main()
