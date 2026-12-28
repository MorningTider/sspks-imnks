import { request } from "./request";

export type BuildEnvironmentState =
    | "READY"
    | "DISK_LOW"
    | "MEMORY_LOW"
    | "MEMORY_UNAVAILABLE"
    | "DOCKER_UNAVAILABLE"
    | "BUILD_TOOLS_UNAVAILABLE"
    | "DEPENDENCY_CACHE_UNAVAILABLE"
    | "WORKSPACE_UNAVAILABLE"
    | "INVALID_CONFIGURATION"
    | "ROOT_ACCOUNT"
    | "NO_RESPONSE";

export interface BuildEnvironment {
    executor: "JAVA_LOCAL" | "HTTP_WORKER";
    state: BuildEnvironmentState | null;
    checkedAt: number | null;
    stale: boolean;
    freeBytes: number | null;
    minimumFreeBytes: number | null;
    availableMemoryBytes: number | null;
    minimumAvailableMemoryBytes: number | null;
}

export function getBuildEnvironment() {
    return request<BuildEnvironment>("/api/admin/builds/environment");
}

export interface WorkerResources {
    hostId: string | null;
    os: "macos" | "linux" | null;
    cpuCores: number | null;
    cpuPercent: number | null;
    memoryBytes: number | null;
    availableBytes: number | null;
    diskBytes: number | null;
    dockerCores: number | null;
    dockerMemoryBytes: number | null;
    dockerUsedBytes: number | null;
    dockerCpuPercent: number | null;
    taskMemoryBytes: number | null;
    taskCpuMillis: number | null;
}

// Recorded at claim time, independently of live host samples.
export interface WorkerScheduling {
    reason: string;
    hostRunning: number;
    hostLimit: number;
    globalRunning: number;
    globalLimit: number;
    reservedMemoryBytes: number;
    reservedCpuMillis: number;
    taskMemoryBytes: number;
    taskCpuMillis: number;
    basis: string;
}

export type ProcessSample = {
    at: number;
    cpuPercent: number | null;
    rssBytes: number | null;
};
export interface WorkerStatus {
    processTrend?: ProcessSample[];
    hostArchitecture: string | null;
    targetPlatform: string;
    name: string;
    schema: number;
    executionVersion: number;
    buildSeconds: number;
    clientGiB: number;
    builderGiB: number;
    lastSeen: number;
    activity: string;
    snapshotter: string | null;
    controlledNetwork: boolean;
    check:
        | (Pick<
              BuildEnvironment,
              "state" | "freeBytes" | "availableMemoryBytes"
          > & { resources?: WorkerResources | null })
        | null;
    scheduling?: WorkerScheduling | null;
    checkedAt: number | null;
    taskId: string | null;
}
export function listWorkers() {
    return request<WorkerStatus[]>("/api/admin/builds/workers");
}

export interface WorkerPoolPolicy {
    revision: number;
    mode: "FIXED" | "AUTO" | "DRAIN";
    fixed: number;
    minimum: number;
    maximum: number;
    scaleUpSeconds: number;
    idleSeconds: number;
    cooldownSeconds: number;
    scaleUpCooldownSeconds?: number;
    startupTimeoutSeconds?: number;
    startupRetries?: number;
    cacheLimitMiB?: number;
    cacheRetentionDays?: number;
}

export interface PoolMember {
    name: string;
    pid: number | null;
    busy: boolean;
    failures?: number;
    retryAt?: number;
}

export interface PoolStatistics {
    starts: number;
    startupFailures: number;
    averageStartupMillis: number | null;
    averageQueueMillis: number | null;
    recoveries: number;
    destroyed: number;
    cleanupPending: number | null;
    containersRemoved: number | null;
    directoriesRemoved: number | null;
    cacheBytesRemoved: number | null;
    cacheHits: number | null;
    cacheMisses: number | null;
    cleanupErrors: number | null;
}

export type PoolSample = {
    at: number;
    cpuPercent: number | null;
    availableBytes: number | null;
    freeBytes: number | null;
    dockerUsedBytes: number | null;
    running: number;
    busy: number;
};

export interface WorkerPool {
    pool: string;
    hostId: string;
    targetPlatform: string | null;
    resources: WorkerResources | null;
    lastSeen: number;
    capacity: number;
    enabled: string[];
    members: PoolMember[];
    events: { at: number; action: string; detail: string }[];
    reason: string;
    policy: WorkerPoolPolicy;
    stats?: PoolStatistics;
    trend?: PoolSample[];
}

const poolsPath = "/api/admin/builds/worker-pools";
export async function listWorkerPools() {
    try {
        return await request<WorkerPool[]>(poolsPath);
    } catch (error) {
        // 旧版工作台仅有 Worker 心跳接口。
        if (error instanceof Error && "status" in error && error.status === 404)
            return [];
        throw error;
    }
}

export function saveWorkerPool(pool: string, policy: WorkerPoolPolicy) {
    return request<WorkerPoolPolicy>(
        poolsPath + "/" + encodeURIComponent(pool),
        {
            method: "PUT",
            headers: { "Content-Type": "application/json" },
            body: JSON.stringify(policy),
        },
    );
}
