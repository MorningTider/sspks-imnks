import type { Allocation, DockerUsage, Report, Usage } from "../api/storage";

export function dockerStatus(sample?: DockerUsage | null) {
    if (!sample) return "未上报";
    const state = {
        READY: "已采集",
        TIMEOUT: "采集超时",
        UNAVAILABLE: "采集失败",
        UNSUPPORTED: "无法识别返回格式",
        DEFERRED: "等待采集",
    }[sample.status];
    return sample.stale ? state + " · 已过期" : state;
}

/** 多个 Worker 可能指向同一 Docker 引擎，展示该引擎最近的样本。 */
export function dockerEngines(nodes: Report["nodes"]) {
    const groups = new Map<
        string,
        { id: string; names: string[]; sample?: DockerUsage | null }
    >();
    for (const node of nodes) {
        const sample = node.docker;
        const id = sample?.engine
            ? "engine:" + sample.engine
            : "node:" + node.name;
        const group = groups.get(id) ?? { id, names: [] as string[], sample };
        group.names.push(node.name);
        if ((sample?.checkedAt ?? 0) > (group.sample?.checkedAt ?? 0)) {
            group.sample = sample;
        }
        groups.set(id, group);
    }
    return [...groups.values()];
}

export function formatStorage(bytes: number | null | undefined) {
    if (bytes == null) return "未测量";
    const units = ["B", "KiB", "MiB", "GiB", "TiB", "PiB"];
    let index = 0;
    while (bytes >= 1024 && index < units.length - 1) {
        bytes /= 1024;
        index++;
    }
    return Number(bytes.toFixed(2)) + " " + units[index];
}
export function storageTotal(usage: Usage[]) {
    return usage
        .filter((item) => item.kind !== "LOG")
        .reduce((sum, item) => sum + (item.bytes ?? 0), 0);
}
export function summarizeStorage(
    allocations: Allocation[],
    by: "project" | "worker",
) {
    const groups = new Map<
        string,
        {
            id: string;
            name: string;
            bytes: number;
            types: Record<string, number>;
        }
    >();
    for (const item of allocations) {
        if (item.kind === "DATABASE" || item.kind === "BACKUP") continue;
        const name =
            by === "worker"
                ? item.worker || "未归属节点"
                : item.project || item.projectId || "未归属项目";
        const id =
            by === "project" && item.projectId
                ? "id:" + item.projectId
                : "name:" + name;
        const row = groups.get(id) ?? {
            id,
            name,
            bytes: 0,
            types: {} as Record<string, number>,
        };
        row.bytes += item.bytes;
        row.types[item.kind] = (row.types[item.kind] ?? 0) + item.bytes;
        groups.set(id, row);
    }
    return [...groups.values()].sort((a, b) => b.bytes - a.bytes);
}
