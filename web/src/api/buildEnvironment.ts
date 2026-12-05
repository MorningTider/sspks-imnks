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
