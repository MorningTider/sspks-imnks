import { request } from "./request";

export interface BuildDependencyArchive {
    sha256: string;
    size: number;
    importedAt: string;
}

export interface BuildDependencyArchiveSettings {
    enabled: boolean;
    maxUploadBytes: number;
    archives: BuildDependencyArchive[];
    mirrors: { origin: string; authenticated: boolean }[];
    proxyEnabled: boolean;
}

const path = "/api/admin/build-dependencies";

export function listBuildDependencyArchives() {
    return request<BuildDependencyArchiveSettings>(path);
}

export function importBuildDependencyArchive(file: File, sha256: string) {
    const headers = new Headers({ "Content-Type": "application/gzip" });
    if (sha256) headers.set("X-Dependency-SHA256", sha256);
    return request<BuildDependencyArchive>(path, {
        method: "POST",
        headers,
        body: file,
    });
}

export function fetchBuildDependencyArchive(url: string, sha256: string) {
    return request<BuildDependencyArchive>(path + "/fetch", {
        method: "POST",
        headers: { "Content-Type": "application/json" },
        body: JSON.stringify({ url, sha256 }),
    });
}
