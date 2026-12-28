"""Best-effort, aggregate-only Worker telemetry. Never run probes in the lease renewal loop."""
from __future__ import annotations

import ctypes
import fcntl
import hashlib
import json
import os
import platform
import re
import shutil
import subprocess
import tempfile
import time
from collections import deque
from contextlib import suppress
from decimal import Decimal
from functools import lru_cache
from pathlib import Path

from sspks.runtime.sspks_core import CONTAINER_SCOPE_LABEL
from sspks.sources.sspks_resources import private_directory


INTERVAL = 10
MAX_AGE = 30
SCOPE = re.compile("[a-f0-9]{24}")
CONTAINER = re.compile("[a-f0-9]{64}")
PROBE_ERRORS = (OSError, ValueError, subprocess.SubprocessError)


def command(*args, timeout=1):
    env = {key: value for key, value in os.environ.items()
           if key in ("PATH", "HOME", "XDG_RUNTIME_DIR", "TMPDIR") or key.startswith("DOCKER_")}
    result = subprocess.run(args, env={**env, "LC_ALL": "C"}, stdin=subprocess.DEVNULL,
                            stdout=subprocess.PIPE, stderr=subprocess.DEVNULL, timeout=timeout, check=True)
    return result.stdout.decode("utf-8").strip("\n")


def system_name():
    return {"Darwin": "macos", "Linux": "linux"}.get(platform.system())


def process_rss(system):
    """Read the current Python process's resident bytes, never the lifetime peak."""
    if system == "linux":
        status = Path("/proc/self/status").read_text(encoding="ascii")
        size = re.search(r"(?m)^VmRSS:[ \t]+(\d+)[ \t]+kB$", status)
        return int(size[1]) * 1024 if size else None
    if system == "macos":
        # MACH_TASK_BASIC_INFO (20) spans 12 natural_t words. Its first three
        # uint64 fields are virtual_size, resident_size and resident_size_max.
        lib = ctypes.CDLL("/usr/lib/libSystem.B.dylib")
        task = ctypes.c_uint.in_dll(lib, "mach_task_self_")
        data = (ctypes.c_uint64 * 6)()
        count = ctypes.c_uint(12)
        if lib.task_info(task, 20, data, ctypes.byref(count)) == 0 and count.value == 12:
            return data[1]
    return None


def process_clocks():
    with suppress(OSError, ValueError):
        return time.monotonic_ns(), time.process_time_ns()
    return None


class ProcessSampler:
    """Keep CPU deltas in this interpreter only, including the first one-shot poll."""

    def __init__(self):
        self.previous = process_clocks()

    def sample(self):
        previous, self.previous = self.previous, process_clocks()
        cpu = rss = None
        if previous and self.previous:
            elapsed = self.previous[0] - previous[0]
            used = self.previous[1] - previous[1]
            if elapsed > 0 and used >= 0:
                cpu = round(100 * used / elapsed, 2)
        with suppress(OSError, ValueError, AttributeError):
            rss = process_rss(system_name())
        if cpu is None and rss is None:
            return None
        return {"cpuPercent": cpu, "rssBytes": rss}


PROCESS = ProcessSampler()


def publish_process(exchange, reading):
    """Publish independently of host and Docker probes for the local executor."""
    if reading is not None:
        with suppress(OSError):
            temporary = exchange / ".process"
            temporary.write_text(json.dumps(reading), encoding="ascii")
            temporary.replace(exchange / "process.json")


@lru_cache(maxsize=1)
def host_id():
    """Only the hash leaves the host. Pool account, working path and Docker ID are not host IDs."""
    identity = os.getenv("SPK_WORKER_HOST_ID", "").strip()
    if not identity and system_name() == "macos":
        with suppress(*PROBE_ERRORS):
            text = command("/usr/sbin/ioreg", "-rd1", "-c", "IOPlatformExpertDevice")
            match = re.search(r'"IOPlatformUUID"\s*=\s*"([a-fA-F0-9-]{36})"', text)
            if match:
                identity = match[1].lower()
    if not identity and system_name() == "linux":
        for name in ("/etc/machine-id", "/var/lib/dbus/machine-id"):
            with suppress(OSError, ValueError):
                value = Path(name).read_text(encoding="ascii").strip()
                if re.fullmatch(r"[a-f0-9]{32}", value):
                    identity = value
                    break
    return hashlib.sha256((identity or platform.node()).encode()).hexdigest()


def memory(system):
    if system == "linux":
        content = Path("/proc/meminfo").read_text(encoding="ascii")
        data = {key: int(count) * 1024 for key, count in re.findall(
            r"(?m)^(MemTotal|MemAvailable):[ \t]+([0-9]+)[ \t]+kB$", content)}
        return data.get("MemTotal"), data.get("MemAvailable")
    total = available = None
    if system == "macos":
        with suppress(*PROBE_ERRORS):
            pages, page_size = os.sysconf("SC_PHYS_PAGES"), os.sysconf("SC_PAGE_SIZE")
            if pages > 0 and page_size > 0:
                total = pages * page_size
        if total is None:
            with suppress(*PROBE_ERRORS):
                total = int(command("/usr/sbin/sysctl", "-n", "hw.memsize"))
        with suppress(*PROBE_ERRORS):
            output = command("/usr/bin/vm_stat")
            page = re.search(r"page size of (\d+) bytes", output)
            pages = {key: int(count) for key, count in re.findall(
                r"(?m)^Pages (free|inactive|speculative):\s+(\d+)\.", output)}
            if page and "free" in pages and "inactive" in pages:
                # vm_stat prints free_count minus speculative_count and lists the latter separately.
                available = int(page[1]) * (pages["free"] + pages["inactive"] + pages.get("speculative", 0))
    return total, available


def ticks(system):
    """Return host busy and total counters. Exclude guest ticks already counted as user time."""
    if system == "linux":
        with Path("/proc/stat").open(encoding="ascii") as counters:
            fields = counters.readline().split()
        if not fields or fields[0] != "cpu" or len(fields) < 5:
            raise ValueError("Missing CPU counters")
        values = [int(n) for n in fields[1:9]]
        total = sum(values)
        return total - sum(values[3:5]), total
    # HOST_CPU_LOAD_INFO: user, system, idle, nice. Release the acquired Mach port.
    lib = ctypes.CDLL("/usr/lib/libSystem.B.dylib")
    host = lib.mach_host_self()
    try:
        values = (ctypes.c_uint * 4)()
        count = ctypes.c_uint(4)
        if lib.host_statistics(host, 3, values, ctypes.byref(count)) or count.value != 4:
            raise ValueError("Missing CPU counters")
        return sum(values) - values[2], sum(values)
    finally:
        lib.mach_port_deallocate(ctypes.c_uint.in_dll(lib, "mach_task_self_"), host)


def cpu_percent(system):
    busy, total = ticks(system)
    time.sleep(0.12)
    new_busy, new_total = ticks(system)
    if new_total > total and 0 <= new_busy - busy <= new_total - total:
        return round(100 * (new_busy - busy) / (new_total - total))
    return None


def usage(value):
    match = re.fullmatch(r"([0-9]+(?:\.[0-9]+)?)\s*([KMGTPE]?)i?B", value.strip(), re.I)
    if not match:
        raise ValueError("Invalid container usage")
    unit = ("", "K", "M", "G", "T", "P", "E").index(match[2].upper())
    scale = 1024 if "i" in match[0] else 1000
    return int(Decimal(match[1]) * scale ** unit)


def container_usage(listing, stats, cores):
    """Keep only totals and Worker scope aggregates. Reject mismatched or partial stats."""
    scopes = {}
    for line in listing.splitlines():
        identifier, _, scope = line.partition("\t")
        if not CONTAINER.fullmatch(identifier) or identifier in scopes:
            raise ValueError("Unexpected container identity")
        scopes[identifier] = scope
    running = {}
    for line in stats.splitlines():
        identifier, percent, size = line.split("\t")
        if (identifier not in scopes or identifier in running
                or not re.fullmatch(r"[0-9]+(?:\.[0-9]+)?%", percent)):
            raise ValueError("Incomplete CPU sample")
        used, capacity = size.split("/")
        if not usage(capacity):
            # Docker may emit "0B / 0B" when a container disappears or cgroups are unavailable.
            raise ValueError("Missing container memory limit")
        running[identifier] = Decimal(percent[:-1]), usage(used)
    if scopes.keys() != running.keys():
        raise ValueError("Containers changed while sampling")
    tasks = {}
    for identifier, (percent, size) in running.items():
        scope = scopes[identifier]
        if SCOPE.fullmatch(scope):
            counters = tasks.setdefault(scope, {"taskMemoryBytes": 0, "taskCpuMillis": 0})
            counters["taskMemoryBytes"] += size
            counters["taskCpuMillis"] += round(percent * 10)
    return {"dockerUsedBytes": sum(value[1] for value in running.values()),
            "dockerCpuPercent": min(100, round(sum(value[0] for value in running.values()) / cores))}, tasks


def sample(docker=True):
    system = system_name()
    values = {"os": system, "hostId": host_id(), "cpuCores": os.cpu_count(), "cpuPercent": None,
              "memoryBytes": None, "availableBytes": None, "diskBytes": None, "dockerCores": None,
              "dockerMemoryBytes": None, "dockerCpuPercent": None, "dockerUsedBytes": None,
              "taskMemoryBytes": None, "taskCpuMillis": None}
    tasks = {}
    if system:
        with suppress(*PROBE_ERRORS, AttributeError):
            values["cpuPercent"] = cpu_percent(system)
        with suppress(*PROBE_ERRORS):
            values["memoryBytes"], values["availableBytes"] = memory(system)
    with suppress(OSError):
        values["diskBytes"] = shutil.disk_usage(tempfile.gettempdir()).total
    if docker:
        with suppress(*PROBE_ERRORS):
            cores, capacity = map(int, command("docker", "info", "--format", "{{.NCPU}}\t{{.MemTotal}}",
                                               timeout=3).split())
            if cores > 0 and capacity > 0:
                values.update(dockerCores=cores, dockerMemoryBytes=capacity)
                listing = command("docker", "ps", "--no-trunc", "--format",
                                  '{{.ID}}\t{{.Label "' + CONTAINER_SCOPE_LABEL + '"}}', timeout=3)
                stats = command("docker", "stats", "--no-stream", "--no-trunc", "--format",
                                "{{.ID}}\t{{.CPUPerc}}\t{{.MemUsage}}", timeout=6) if listing else ""
                totals, tasks = container_usage(listing, stats, cores)
                values.update(totals)
    return values, tasks


def metrics_directory():
    endpoint = [os.getenv(key) for key in ("DOCKER_HOST", "DOCKER_CONTEXT", "DOCKER_CONFIG", "HOME")]
    key = hashlib.sha256(json.dumps(endpoint).encode()).hexdigest()[:16]
    return private_directory(Path(tempfile.gettempdir()).resolve() / f"sspks-metrics-{os.getuid()}-{key}")


def snapshot():
    """Coalesce expensive Docker sampling across local one-shot pollers and active leases."""
    try:
        folder = metrics_directory()
    except (OSError, ValueError):
        started = time.monotonic()
        values, tasks = sample()
        return {"at": started, "values": values, "tasks": tasks}
    with os.fdopen(os.open(folder / "lock", os.O_CREAT | os.O_RDWR | os.O_NOFOLLOW, 0o600), "r+b") as lock:
        fcntl.flock(lock, fcntl.LOCK_EX)
        path = folder / "sample.json"
        if not path.is_symlink() and path.is_file():
            with suppress(OSError, ValueError, TypeError, KeyError):
                previous = json.loads(path.read_bytes())
                if 0 <= time.monotonic() - previous["at"] < INTERVAL:
                    return previous
        started = time.monotonic()
        values, tasks = sample()
        result = {"at": started, "values": values, "tasks": tasks}
        temp = folder / ".sample"
        temp.unlink(missing_ok=True)
        temp.write_text(json.dumps(result), encoding="ascii")
        temp.replace(path)
        return result


def preflight(check):
    """A monitoring failure never changes the health result or initiates a Docker connection as root."""
    try:
        values = (snapshot()["values"] if check["state"] in {"READY", "MEMORY_LOW", "DISK_LOW"}
                  else sample(docker=False)[0])
        return {**check, "resources": {**values, "hostId": host_id()}}
    except (*PROBE_ERRORS, TypeError, KeyError):
        return check


class LiveResources:
    """Sampling may take seconds. Heartbeats only read an already prepared observation."""

    def __init__(self, workspace):
        self.scope = workspace.parent.name.removeprefix("sspks-worker-")
        self.started = time.monotonic()
        self.current = None
        self.process = deque(maxlen=1)

    def collect(self, shutdown, exchange=None):
        while not shutdown.is_set():
            reading = PROCESS.sample()
            if exchange is not None:
                publish_process(exchange, reading)
            elif reading is not None:
                self.process.append((time.monotonic(), reading))
            try:
                data = snapshot()
                resources = {**data["values"], "hostId": host_id()}
                if data["at"] >= self.started:
                    resources.update(data["tasks"].get(self.scope, {}))
                self.current = data["at"], resources
                if exchange is not None and not shutdown.is_set():
                    temporary = exchange / ".resources"
                    temporary.write_text(json.dumps(resources, separators=(",", ":")), encoding="ascii")
                    temporary.replace(exchange / "resources.json")
            except (*PROBE_ERRORS, TypeError, KeyError):
                pass
            shutdown.wait(INTERVAL)

    def latest(self):
        reading = self.current
        if reading and time.monotonic() - reading[0] <= MAX_AGE:
            return reading[1]
        return None

    def take_process(self):
        """Do not re-date an old reading on a phase or log-only heartbeat."""
        with suppress(IndexError):
            at, reading = self.process.pop()
            if time.monotonic() - at <= MAX_AGE:
                return reading
        return None
