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
    images: BuildImage[];
    offlineEnabled: boolean;
    maxArchiveBytes: number;
}

const path = "/api/admin/build-images";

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
