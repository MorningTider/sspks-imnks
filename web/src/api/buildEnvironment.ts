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
    check: Pick<
        BuildEnvironment,
        "state" | "freeBytes" | "availableMemoryBytes"
    > | null;
    checkedAt: number | null;
    taskId: string | null;
}
export function listWorkers() {
    return request<WorkerStatus[]>("/api/admin/builds/workers");
}
