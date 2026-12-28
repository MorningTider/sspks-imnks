import type { MetricPoint } from "./workerMetrics";
import type {
    BuildEnvironmentState,
    WorkerPool,
    WorkerStatus,
} from "../api/buildEnvironment";

export const states: Record<BuildEnvironmentState, string> = {
    READY: "预检通过",
    DISK_LOW: "工作目录剩余磁盘空间不足",
    MEMORY_LOW: "构建节点可用内存不足",
    MEMORY_UNAVAILABLE: "无法读取构建节点可用内存",
    DOCKER_UNAVAILABLE: "Docker 不可用",
    BUILD_TOOLS_UNAVAILABLE: "构建工具缺失或不可执行",
    DEPENDENCY_CACHE_UNAVAILABLE: "构建依赖缓存目录不可用",
    WORKSPACE_UNAVAILABLE: "构建工作目录或锁不可用",
    INVALID_CONFIGURATION: "资源预检配置无效",
    ROOT_ACCOUNT: "构建工具须由非 root 服务账号运行",
    NO_RESPONSE: "未收到构建工具预检结果",
};
const freshnessMs = 90000;
export function shortWorkerName(name: string) {
    return /^wi-[a-f0-9]{20}$/.test(name) ? name.slice(0, 11) : name;
}

export function poolOffline(pool: WorkerPool, now: number) {
    return !pool.lastSeen || now - pool.lastSeen > 45000;
}

export function isStale(worker: WorkerStatus, now: number) {
    return !worker.lastSeen || now - worker.lastSeen > freshnessMs;
}

export function outdatedCheck(worker: WorkerStatus, now: number) {
    return !worker.checkedAt || now - worker.checkedAt > freshnessMs;
}

export function groupHosts(workers: WorkerStatus[], now: number) {
    const groups = new Map<string, WorkerStatus[]>();
    for (const worker of workers) {
        // Never infer co-location from OS, CPU or worker account names.
        const id = worker.check?.resources?.hostId;
        const key = id ? "host-" + id : "worker-" + worker.name;
        if (!groups.has(key)) groups.set(key, []);
        groups.get(key)!.push(worker);
    }
    return [...groups.entries()].map(([key, members]) => {
        const sample = members.reduce((best, worker) =>
            (worker.checkedAt ?? 0) > (best.checkedAt ?? 0) ? worker : best,
        );
        const online = members.filter((worker) => !isStale(worker, now));
        return {
            key,
            members,
            sample,
            hostId: sample.check?.resources?.hostId,
            online: online.length,
            running: online.filter((worker) => worker.taskId).length,
            outdated: outdatedCheck(sample, now) || online.length === 0,
        };
    });
}
const number = new Intl.NumberFormat("zh-CN", { maximumFractionDigits: 1 });
type Measurement = number | null | undefined;
export function capacity(value: Measurement) {
    if (value == null || value < 0) return "未上报";
    if (value === 0) return "0 B";
    const units = ["B", "KiB", "MiB", "GiB", "TiB"];
    let unit = 0;
    while (value >= 1024 && unit < units.length - 1) {
        value /= 1024;
        unit++;
    }
    return number.format(value) + " " + units[unit];
}
export function cpu(value: Measurement) {
    return value == null || value < 0
        ? "未上报"
        : number.format(value) + " mCPU";
}
export function percent(value: Measurement) {
    return value == null || value < 0 ? "未上报" : number.format(value) + "%";
}
export function pressure(used: Measurement, total: Measurement) {
    if (used == null || total == null || total <= 0 || used < 0 || used > total)
        return undefined;
    return (used / total) * 100;
}
function usedSpace(free: Measurement, total: Measurement) {
    const freePercent = pressure(free, total);
    return freePercent == null ? undefined : 100 - freePercent;
}
export function availableMemory(worker: WorkerStatus) {
    const check = worker.check;
    return check?.resources
        ? check.resources.availableBytes
        : check?.availableMemoryBytes;
}
export function metrics(worker: WorkerStatus) {
    const stats = worker.check?.resources;
    const memory = availableMemory(worker);
    const disk = worker.check?.freeBytes;
    return [
        {
            label: "主机 CPU",
            value: percent(stats?.cpuPercent),
            detail: stats?.cpuCores ? stats.cpuCores + " 核" : "核数未上报",
            load: stats?.cpuPercent,
        },
        {
            label: stats ? "主机内存可用" : "预检内存可用",
            value: capacity(memory),
            detail: "总量 " + capacity(stats?.memoryBytes),
            load: usedSpace(memory, stats?.memoryBytes),
        },
        {
            label: "磁盘可用",
            value: capacity(disk),
            detail: "总量 " + capacity(stats?.diskBytes),
            load: usedSpace(disk, stats?.diskBytes),
        },
        {
            label: "Docker CPU",
            value: percent(stats?.dockerCpuPercent),
            detail: stats?.dockerCores
                ? stats.dockerCores + " 核"
                : "核数未上报",
            load: stats?.dockerCpuPercent,
        },
        {
            label: "Docker 内存占用",
            value: capacity(stats?.dockerUsedBytes),
            detail: "总量 " + capacity(stats?.dockerMemoryBytes),
            load: pressure(stats?.dockerUsedBytes, stats?.dockerMemoryBytes),
        },
    ];
}

/** 没有尝试时不显示成功率，未上报与测得的零值分开处理。 */
export function poolRate(success: Measurement, failure: Measurement) {
    if (success == null || failure == null) return "未上报";
    if (success + failure === 0) return "暂无样本";
    return percent(pressure(success, success + failure));
}

export function poolTrend(
    samples: MetricPoint[],
    metric: string,
    selected: number,
    axisMaximum = 0,
) {
    const values = samples.flatMap((sample) =>
        sample[metric] == null ? [] : [sample[metric]],
    );
    if (!values.length) return null;
    const start = samples[0].at;
    const span = samples[samples.length - 1].at - start;
    const peak = Math.max(...values);
    const ceiling = Math.max(
        axisMaximum,
        metric === "cpuPercent" ? 100 : 1,
        peak,
    );
    // 横轴按真实采样时间定位。缺测或断联超过两分钟时断开线段。
    let path = "";
    let marker;
    for (let i = 0; i < samples.length; i++) {
        const point = samples[i];
        const previous = samples[i - 1];
        const value = point[metric];
        if (value == null) continue;
        const x = span ? 3 + ((point.at - start) * 234) / span : 120;
        const y = 45 - (value * 42) / ceiling;
        const line =
            previous?.[metric] != null && point.at - previous.at <= 120000;
        path += (line ? "L" : "M") + x.toFixed(1) + "," + y.toFixed(1);
        if (!line) path += "h0.01"; // 单点使用圆头线帽，缺口不连线。
        if (point.at === selected) marker = { x, y };
    }
    return { path, marker, peak };
}
