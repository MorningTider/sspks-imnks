"""Host counters, scope ownership, local exchange and pool orchestration without Docker."""
import hashlib
import json
import os
from pathlib import Path
import signal
import subprocess
import tempfile
import threading
import time
import unittest
from unittest.mock import Mock, patch

from sspks.runtime import sspks_monitor as monitor
from sspks.runtime import sspks_pool as pool
from sspks.runtime import sspks_transport as transport
from sspks.runtime import sspks_workspace as workspace
from tests.test_build_worker import worker


class MonitorTest(unittest.TestCase):
    def setUp(self):
        monitor.host_id.cache_clear()
        self.addCleanup(monitor.host_id.cache_clear)

    def test_linux_counters_exclude_guest_and_io_wait(self):
        with tempfile.TemporaryDirectory() as folder:
            counters = Path(folder) / "stat"
            counters.write_text("cpu 30 10 5 80 10 2 1 0 25 5\ncpu0 30 10 5 80 10 2 1 0 25 5")
            with patch.object(monitor, "Path", return_value=counters):
                self.assertEqual(monitor.ticks("linux"), (48, 138))
            counters.write_text("MemTotal: 2048 kB\nMemFree: 24 kB\nMemAvailable: 128 kB\n")
            with patch.object(monitor, "Path", return_value=counters):
                self.assertEqual(monitor.memory("linux"), (2048 * 1024, 128 * 1024))
        with patch.object(monitor, "ticks", side_effect=[(40, 80), (70, 120), (44, 88), (44, 88)]), \
                patch.object(time, "sleep"):
            self.assertEqual(monitor.cpu_percent("linux"), 75)
            self.assertIsNone(monitor.cpu_percent("linux"))

    def test_darwin_uses_reported_page_size_and_counts_speculation_once(self):
        vm = ("Mach Virtual Memory Statistics: (page size of 16384 bytes)\n"
              "Pages free:                        32.\nPages inactive: 11.\nPages speculative: 9.\n")
        with patch.object(os, "sysconf", side_effect=[1024, 16384] * 2), \
                patch.object(workspace, "system_name", return_value="macos"), \
                patch.object(monitor, "command", return_value=vm):
            self.assertEqual(monitor.memory("macos"), (1024 * 16384, 52 * 16384))
            self.assertEqual(workspace.available_memory_bytes(), 52 * 16384)

    def test_rss_is_current_process_resident_size_in_bytes(self):
        with tempfile.TemporaryDirectory() as folder:
            status = Path(folder) / "status"
            status.write_text("VmHWM:\t6144 kB\nVmRSS:\t 2048 kB\nRssAnon:\t1024 kB\n")
            with patch.object(monitor, "Path", return_value=status) as path:
                self.assertEqual(monitor.process_rss("linux"), 2048 * 1024)
                path.assert_called_once_with("/proc/self/status")
                status.write_text("VmHWM:\t6144 kB\n")
                self.assertIsNone(monitor.process_rss("linux"))
        if monitor.system_name() in {"linux", "macos"}:
            self.assertGreater(monitor.process_rss(monitor.system_name()), 0)

    def test_process_cpu_uses_own_clock_deltas_and_each_probe_can_fail(self):
        clocks = [(100, 10), (300, 260), (500, 260), None, None]
        with patch.object(monitor, "process_clocks", side_effect=clocks), \
                patch.object(monitor, "process_rss", side_effect=[4096, OSError(), 1024, OSError()]):
            sampler = monitor.ProcessSampler()
            self.assertEqual(sampler.sample(), {"cpuPercent": 125.0, "rssBytes": 4096})
            self.assertEqual(sampler.sample(), {"cpuPercent": 0.0, "rssBytes": None})
            self.assertEqual(sampler.sample(), {"cpuPercent": None, "rssBytes": 1024})
            self.assertIsNone(sampler.sample())

    def test_process_readings_are_sent_once_even_when_host_sampling_fails(self):
        sample = {"cpuPercent": 0.0, "rssBytes": 7168}
        with tempfile.TemporaryDirectory() as root, \
                patch.object(monitor.PROCESS, "sample", return_value=sample), \
                patch.object(monitor, "snapshot", side_effect=OSError()):
            live = monitor.LiveResources(Path(root) / "attempt")
            shutdown = Mock()
            shutdown.is_set.side_effect = [False, True] * 2
            live.collect(shutdown)
            self.assertIsNone(live.latest())
            self.assertEqual(live.take_process(), sample)
            self.assertIsNone(live.take_process())
            live.collect(shutdown)
            with patch.object(time, "monotonic", return_value=live.started + 32):
                self.assertIsNone(live.take_process())

    def test_process_is_separate_from_host_cache_and_preflight_retries_without_metrics(self):
        sample = {"cpuPercent": 10.5, "rssBytes": 8192}
        with tempfile.TemporaryDirectory() as root, patch.dict(os.environ, CREDENTIALS_DIRECTORY=root), \
                patch.object(monitor.PROCESS, "sample", return_value=sample), \
                patch.object(worker, "in_worker_workspace", side_effect=lambda run, report: report({"state": "READY"})), \
                patch.object(monitor, "snapshot", side_effect=OSError()), \
                patch.object(worker, "request", side_effect=[transport.WorkerApiError(400, "old"), None]) as send:
            (Path(root) / "worker-password").write_text("c" * 64)
            worker.main()
            self.assertIn('processSample={"cpuPercent":10.5,"rssBytes":8192}', send.call_args_list[0].args[2])
            self.assertEqual(send.call_args.args[2], ["state=READY"])
            worker.report_local_preflight(Path(root), {"state": "READY"})
            self.assertEqual(json.loads((Path(root) / "process.json").read_text()), sample)
            self.assertFalse((Path(root) / ".process").exists())

    def test_machine_identity_ignores_instance_name_and_never_leaves_in_clear(self):
        with patch.dict(os.environ, SPK_WORKER_HOST_ID="private-id", SPK_WORKER_NAME="west-1"):
            one = monitor.host_id()
            os.environ["SPK_WORKER_NAME"] = "west-2"
            monitor.host_id.cache_clear()
            self.assertEqual(monitor.host_id(), one)
            self.assertEqual(one, hashlib.sha256(b"private-id").hexdigest())
        monitor.host_id.cache_clear()
        with patch.dict(os.environ, SPK_WORKER_HOST_ID=""), patch.object(monitor, "system_name", return_value="macos"), \
                patch.object(monitor, "command", return_value='"IOPlatformUUID" = "' + "A" * 36 + '"'):
            self.assertEqual(monitor.host_id(), hashlib.sha256(b"a" * 36).hexdigest())

    def test_docker_normalizes_cpu_and_only_attributes_matching_containers(self):
        one, two, three = "a" * 64, "b" * 64, "c" * 64
        scope = "e" * 24
        listing = f"{one}\t{scope}\n{two}\t{scope}\n{three}\t"
        stats = (f"{one}\t102.1%\t100MiB / 1GiB\n{two}\t17.9%\t32.5MiB / 4GiB\n"
                 f"{three}\t40.00%\t42MB / 8GB")
        totals, tasks = monitor.container_usage(listing, stats, 8)
        used = int(132.5 * 1024**2)
        self.assertEqual(totals, {"dockerUsedBytes": used + 42_000_000, "dockerCpuPercent": 20})
        self.assertEqual(tasks, {scope: {"taskMemoryBytes": used, "taskCpuMillis": 1200}})
        for bad in (stats.replace("102.1%", "--"), stats.splitlines()[0], stats.replace(three, two),
                    stats.replace("100MiB / 1GiB", "0B / 0B")):
            with self.assertRaises(ValueError):
                monitor.container_usage(listing, bad, 8)

    def test_probe_failed_is_unknown_and_confirmed_empty_is_zero(self):
        with patch.dict(os.environ, SPK_WORKER_HOST_ID="fixture"), \
                patch.object(monitor, "system_name", return_value="linux"), \
                patch.object(monitor, "cpu_percent", side_effect=OSError()), \
                patch.object(monitor, "memory", side_effect=OSError()), \
                patch.object(monitor, "command", side_effect=[subprocess.TimeoutExpired("docker", 1),
                                                             "4\t1200000000", ""]):
            missing, tasks = monitor.sample()
            self.assertEqual(tasks, {})
            self.assertIsNone(missing["cpuPercent"])
            self.assertIsNone(missing["dockerUsedBytes"])
            self.assertIsNone(missing["availableBytes"])
            empty, _ = monitor.sample()
            self.assertEqual(empty["dockerCpuPercent"], 0)
            self.assertEqual(empty["dockerUsedBytes"], 0)
            self.assertEqual(empty["dockerCores"], 4)
            self.assertIsNone(empty["taskCpuMillis"])

    def test_docker_commands_are_bounded_and_do_not_send_container_details(self):
        identifier, scope = "a" * 64, "b" * 24
        with patch.dict(os.environ, SPK_WORKER_HOST_ID="fixture"), \
                patch.object(monitor, "system_name", return_value="linux"), \
                patch.object(monitor, "cpu_percent", return_value=54), \
                patch.object(monitor, "memory", return_value=(32000, 16000)), \
                patch.object(monitor, "command", side_effect=[
                    "4\t1200000000", identifier + "\t" + scope,
                    identifier + "\t132.1%\t256MiB / 1GiB"]) as probe:
            data, tasks = monitor.sample()
            self.assertEqual([call.kwargs["timeout"] for call in probe.call_args_list], [3, 3, 6])
            self.assertEqual(data["dockerCpuPercent"], 33)
            self.assertEqual(tasks[scope]["taskCpuMillis"], 1321)
            self.assertNotIn(identifier, json.dumps(data))
            self.assertNotIn(scope, json.dumps(data))

    def test_one_sample_is_shared_and_expires(self):
        with tempfile.TemporaryDirectory() as folder, patch.object(tempfile, "gettempdir", return_value=folder), \
                patch.object(time, "monotonic", side_effect=(100, 101, 112, 112)), \
                patch.object(monitor, "sample", return_value=({"cpuPercent": 82}, {})) as probe:
            first = monitor.snapshot()
            self.assertEqual(monitor.snapshot(), first)
            self.assertNotEqual(monitor.snapshot()["at"], first["at"])
            self.assertEqual(probe.call_count, 2)

    def test_local_metrics_are_atomic_and_skip_a_previous_lease(self):
        with tempfile.TemporaryDirectory() as root, patch.dict(os.environ, SPK_WORKER_HOST_ID="fixture"):
            exchange = Path(root)
            scope = "e" * 24
            sampler = monitor.LiveResources(exchange / ("sspks-worker-" + scope) / "attempt-fresh")
            data = {"at": sampler.started - 1, "values": {"taskCpuMillis": None},
                    "tasks": {scope: {"taskCpuMillis": 1750}, "f" * 24: {"taskCpuMillis": 3500}}}
            with patch.object(monitor, "snapshot", return_value=data):
                for delta, expected in ((-1, None), (0, 1750)):
                    data["at"] = sampler.started + delta
                    shutdown = Mock()
                    shutdown.is_set.side_effect = (False, False, True)
                    sampler.collect(shutdown, exchange)
                    self.assertFalse((exchange / ".resources").exists())
                    self.assertEqual(json.loads((exchange / "resources.json").read_bytes())["taskCpuMillis"], expected)
                    self.assertEqual(sampler.latest()["taskCpuMillis"], expected)
                    self.assertFalse((exchange / ".process").exists())
                    self.assertTrue((exchange / "process.json").exists())
                    self.assertNotIn("rssBytes", json.loads((exchange / "resources.json").read_bytes()))
            with patch.object(time, "monotonic", return_value=sampler.started + 31):
                self.assertIsNone(sampler.latest())

    def test_reports_include_json_for_both_modes_and_retry_old_transport(self):
        with tempfile.TemporaryDirectory() as folder, patch.dict(os.environ, SPK_WORKER_HOST_ID="fixture"):
            values = {"hostId": monitor.host_id(), "os": "macos", "cpuPercent": 37, "taskCpuMillis": None}
            with patch.object(monitor, "snapshot", return_value={"values": values}):
                check = monitor.preflight({"state": "READY"})
            worker.report_local_preflight(Path(folder), check)
            self.assertEqual(json.loads((Path(folder) / "preflight.json").read_text())["resources"], values)
            field = "resources=" + json.dumps(values, separators=(",", ":"))
            failure = transport.WorkerApiError(400, "bad-contract")
            with patch.object(worker, "request", side_effect=[failure, None]) as send:
                worker.report_http_preflight("fixture", check)
                self.assertIn(field, send.call_args_list[0].args[2])
                self.assertEqual(send.call_args.args[2], ["state=READY"])
            shutdown, cancelled = Mock(), threading.Event()
            shutdown.wait.side_effect = [False, True]
            sampler = Mock()
            sampler.latest.return_value = values
            sampler.take_process.return_value = {"cpuPercent": 12.5, "rssBytes": 4096}
            with patch.object(transport, "request", side_effect=[failure, None]) as send:
                transport.send_heartbeats("fixture", "task", "lease", shutdown, cancelled, ["build", b""], sampler)
                self.assertIn(field, send.call_args_list[0].args[2])
                self.assertIn('processSample={"cpuPercent":12.5,"rssBytes":4096}', send.call_args_list[0].args[2])
                self.assertFalse(any(item.startswith("processSample=") for item in send.call_args.args[2]))
                self.assertNotIn(field, send.call_args.args[2])
                self.assertFalse(cancelled.is_set())
                sampler.collect.assert_not_called()


class PoolNamesTest(unittest.TestCase):
    def test_usr1_drains_without_scheduling_another_poll_and_restores_handlers(self):
        previous = {sig: signal.getsignal(sig) for sig in (signal.SIGTERM, signal.SIGINT, signal.SIGUSR1)}
        process = Mock()
        process.poll.side_effect = [None, 0]

        def start(name, directory):
            signal.raise_signal(signal.SIGUSR1)
            return process

        with patch.object(pool, "spawn", side_effect=start) as spawn:
            self.assertEqual(pool.supervise({"mac-1": "one", "mac-2": "two"}, False), 0)
            spawn.assert_called_once_with("mac-1", "one")
        self.assertEqual(process.poll.call_count, 2)
        process.terminate.assert_not_called()
        process.kill.assert_not_called()
        for sig, handler in previous.items():
            self.assertEqual(signal.getsignal(sig), handler)

    def test_term_while_draining_still_stops_live_worker(self):
        process = Mock()
        def start(name, directory):
            signal.raise_signal(signal.SIGUSR1)
            signal.raise_signal(signal.SIGTERM)
            return process
        process.poll.return_value = None
        with patch.object(pool, "spawn", side_effect=start):
            self.assertEqual(pool.supervise({"mac-1": "one"}, False), 0)
        process.terminate.assert_called_once()
        process.wait.assert_called_once_with(timeout=8)

    def test_distinct_host_prefixes_one_to_sixteen(self):
        with tempfile.TemporaryDirectory() as folder:
            root = Path(folder)
            pool.init_pool(root / "west", 1, "mac-west")
            pool.init_pool(root / "east", 16, "mac-east")
            self.assertEqual(set(pool.pool_members(root / "west")), {"mac-west-1"})
            self.assertEqual(set(pool.pool_members(root / "east")), {f"mac-east-{i + 1}" for i in range(16)})
            for bad in ("-unsafe", "1", "x\ny", "", "../west", "UPPER", "a" * 30, "test-"):
                with self.assertRaises(ValueError):
                    pool.init_pool(root / "invalid", 1, bad)
            for bad in (0, 17):
                with self.assertRaises(ValueError):
                    pool.init_pool(root / "invalid", bad, "mac-east")

    def test_second_supervisor_for_same_pool_does_not_poll(self):
        with tempfile.TemporaryDirectory() as folder:
            root = Path(folder) / "workers"
            pool.init_pool(root, 1)
            with patch.object(pool, "supervise", side_effect=lambda *args: pool.run_pool(root, True)) as supervise:
                self.assertEqual(pool.run_pool(root, True), 0)
                self.assertEqual(supervise.call_count, 1)


if __name__ == "__main__":
    unittest.main()
