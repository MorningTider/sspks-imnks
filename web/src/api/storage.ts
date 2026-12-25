import { request } from "./request";

export interface Thresholds {
    volumeGib: number;
    workerGib: number;
    revision: number;
}
export interface Usage {
    kind: string;
    label: string;
    bytes: number | null;
    entries: number | null;
    freeBytes: number | null;
    totalBytes: number | null;
    minimumGib: number;
    low: boolean;
    note: string;
}
export interface Allocation {
    kind: string;
    projectId: string | null;
    project: string | null;
    worker: string | null;
    entries: number;
    bytes: number;
}
export interface Policy {
    packageId: string;
    displayName: string;
    enabled: boolean;
    keepHistory: number;
    minimumAgeDays: number;
    dailyTime: string;
    lastRunAt: string | null;
    lastDeleted: number;
    lastFailed: number;
    deletedBytes: number | null;
}
export interface DockerUsage {
    status: "READY" | "TIMEOUT" | "UNAVAILABLE" | "UNSUPPORTED" | "DEFERRED";
    engine: string | null;
    imageBytes: number | null;
    cacheBytes: number | null;
    reclaimableBytes: number | null;
    checkedAt: number | null;
    stale: boolean;
}
export interface Report {
    sampledAt: number;
    thresholds: Thresholds;
    usage: Usage[];
    allocations: Allocation[];
    nodes: {
        name: string;
        platform: string | null;
        checkedAt: number | null;
        freeBytes: number | null;
        availableMemoryBytes: number | null;
        minimumFreeBytes: number | null;
        stale: boolean;
        low: boolean;
        docker?: DockerUsage | null;
    }[];
    logDays: number;
    expiredLogs: number;
    expiredLogBytes: number;
    policies: Policy[];
}
export interface Preview {
    packageId: string;
    count: number;
    sizeBytes: number;
    items: {
        id: string;
        version: string;
        arch: string;
        sizeBytes: number;
        publishedAt: string;
    }[];
}
const base = "/api/admin/storage";
export const loadStorage = () => request<Report>(base);
export const previewCleanup = (id: string) =>
    request<Preview>(base + "/preview/" + encodeURIComponent(id));
export const saveStorageLimits = (limits: Thresholds) =>
    request<Thresholds>(base + "/thresholds", {
        method: "PUT",
        headers: { "Content-Type": "application/json" },
        body: JSON.stringify(limits),
    });
