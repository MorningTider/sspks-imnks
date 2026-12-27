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

export interface WorkerStatus {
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
