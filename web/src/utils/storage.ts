import type { Allocation, Usage } from "../api/storage";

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
