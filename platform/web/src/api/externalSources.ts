import { request } from "./request";

export interface ExternalPackage {
    packageId: string;
    displayName: string;
    version: string;
    downloadUrl: string;
    size: number | null;
    md5: string | null;
}

export function previewExternalCatalog(catalog: File) {
    const form = new FormData();
    form.append("catalog", catalog);
    return request<ExternalPackage[]>("/api/admin/sources/preview", {
        method: "POST",
        body: form,
    });
}

export function importExternalPackage(
    catalog: File,
    index: number,
    file: File,
) {
    const form = new FormData();
    form.append("catalog", catalog);
    form.append("index", String(index));
    form.append("file", file);
    return request("/api/admin/sources/import", {
        method: "POST",
        body: form,
    });
}

interface ExternalImport {
    sourceUrl: string;
    md5: string;
    sha256: string;
    importedAt: number;
}

export function getExternalImportSources(artifactId: string) {
    return request<ExternalImport[]>(
        "/api/admin/sources/artifacts/" + encodeURIComponent(artifactId),
    );
}

export function fetchExternalCatalog(url: string, firmware: string) {
    return request<string>("/api/admin/sources/fetch", {
        method: "POST",
        body: new URLSearchParams({ url, firmware }),
    });
}

export function importRemoteExternalPackage(catalog: File, index: number) {
    const form = new FormData();
    form.append("catalog", catalog);
    form.append("index", String(index));
    form.append("redistributionConfirmed", "true");
    return request("/api/admin/sources/import-remote", {
        method: "POST",
        body: form,
    });
}
