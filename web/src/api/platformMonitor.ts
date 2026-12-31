import { request } from "./request";
import type { NetworkCheck } from "./automation";

export type PlatformSample = {
    sampledAt: string;
    cpuPercent: number | null;
    cpuCores: number | null;
    memoryUsedBytes: number | null;
    memoryTotalBytes: number | null;
    memory?: {
        source: "MACOS" | "LINUX" | "CGROUP" | null;
        availableBytes: number | null;
        fileCacheBytes: number | null;
        compressedBytes: number | null;
        pressureLevel: 1 | 2 | 4 | null;
        stallPercent: number | null;
        swapUsedBytes: number | null;
        swapTotalBytes: number | null;
        workerReserveBytes: number | null;
    } | null;
    diskAvailableBytes: number | null;
    diskTotalBytes: number | null;
    processCpuPercent: number | null;
    heapUsedBytes: number | null;
    heapMaxBytes: number | null;
    threadCount: number | null;
    uptimeSeconds: number | null;
};

export function readPlatformMonitor() {
    return request<{
        intervalSeconds: number;
        samples: PlatformSample[];
        proxyChecks?: NetworkCheck[];
    }>("/api/admin/platform/monitor");
}
