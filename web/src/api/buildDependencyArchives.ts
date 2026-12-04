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
