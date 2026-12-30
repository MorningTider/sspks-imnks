import { request } from "./request";

export interface BuildImage {
    id: string;
    targetPlatform: string;
    image: string;
    state: "QUEUED" | "RUNNING" | "SUCCEEDED" | "FAILED";
    actualImageId: string | null;
    failure: string | null;
    updatedAt: number;
}

export interface BuildImageSettings {
    registries: string[];
    mirrorRoutes?: { registry: string; hosts: string[] }[];
    images: BuildImage[];
    offlineEnabled: boolean;
    maxArchiveBytes: number;
}

const path = "/api/admin/build-images";

export interface ReclaimTarget {
    image: string;
    actualImageId: string;
    preparedAt: number;
}
export interface LifecycleImage {
    image: string;
    actualImageId: string | null;
    projects: number;
    locks: number;
    currentLocks: number;
    activeTasks: number;
    preparedAt: number | null;
    protectedBy: string[];
    eligible: boolean;
    bytes: number | null;
    backupBytes: number | null;
    state:
        | "QUEUED"
        | "DISPATCHED"
        | "SUCCEEDED"
        | "BLOCKED"
        | "FAILED"
        | "EXPIRED"
        | null;
}

export interface DockerLifecycle {
    retentionDays: number;
    images: LifecycleImage[];
    pools: {
        pool: string;
        hostId: string;
        sampledAt: number | null;
        status: "READY" | "UNAVAILABLE" | "PARTIAL" | "STALE";
        containers: number | null;
        cacheBytes: number | null;
    }[];
    projects: {
        projectId: string;
        projectName: string | null;
        images: string[];
        observedImages: string[];
        tasks: number;
        activeTasks: number;
        locks: number;
        currentLocks: number;
        containers: number | null;
        runningContainers: number | null;
        residualContainers: number | null;
        containerDetails?:
            | {
                  id: string;
                  imageId: string;
                  state: string;
                  role: string;
                  taskId: string | null;
              }[]
            | null;
        cacheHits?: number | null;
        cacheMisses?: number | null;
        imageBytes: number | null;
        backupBytes: number | null;
    }[];
}

export function readDockerLifecycle() {
    return request<DockerLifecycle>(path + "/lifecycle");
}
export function reclaimImage(target: ReclaimTarget) {
    return request<{ state: string; message: string }>(
        path + "/lifecycle/reclaim",
        {
            method: "POST",
            headers: { "Content-Type": "application/json" },
            body: JSON.stringify(target),
        },
    );
}

export function listBuildImages() {
    return request<BuildImageSettings>(path);
}

export function prepareBuildImage(image: string, targetPlatform: string) {
    return request<BuildImage>(path, {
        method: "POST",
        headers: { "Content-Type": "application/json" },
        body: JSON.stringify({ image, targetPlatform }),
    });
}

export function importBuildImage(
    file: File,
    imageId: string,
    targetPlatform: string,
) {
    return request<BuildImage>(path + "/offline", {
        method: "POST",
        headers: {
            "Content-Type": "application/x-tar",
            "X-Build-Platform": targetPlatform,
            "X-Build-Image-Id": imageId,
        },
        body: file,
    });
}
