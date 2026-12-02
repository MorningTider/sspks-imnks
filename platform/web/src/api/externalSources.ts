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
