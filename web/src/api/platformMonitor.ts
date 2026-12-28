import { request } from "./request";

export type PlatformSample = {
    sampledAt: string;
    cpuPercent: number | null;
    cpuCores: number | null;
    memoryUsedBytes: number | null;
    memoryTotalBytes: number | null;
    diskAvailableBytes: number | null;
    diskTotalBytes: number | null;
    processCpuPercent: number | null;
    heapUsedBytes: number | null;
    heapMaxBytes: number | null;
    threadCount: number | null;
    uptimeSeconds: number | null;
};

export function readPlatformMonitor() {
    return request<{ intervalSeconds: number; samples: PlatformSample[] }>(
        "/api/admin/platform/monitor",
    );
}
