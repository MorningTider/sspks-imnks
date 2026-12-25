import { requestPage } from "../utils/adminPage";
import { request } from "./request";
import type { RuntimeCheck } from "./runtimeChecks";
import type { LegacyEvidence } from "./spkSources";

const path = "/api/admin/packages";

export interface DsmCategory {
    id: string;
    name: string;
    selected: boolean;
}

function dsmCategoryPath(artifactId: string) {
    return path + "/" + encodeURIComponent(artifactId) + "/dsm-categories";
}

export async function getDsmCategories(artifactId: string) {
    const options = await request<DsmCategory[]>(dsmCategoryPath(artifactId));
    if (!options?.length) throw new Error("未取得 DSM 分类选项");
    return options;
}

export function saveDsmCategories(artifactId: string, ids: string[]) {
    return request<void>(dsmCategoryPath(artifactId), {
        method: "PUT",
        headers: { "Content-Type": "application/json" },
        body: JSON.stringify(ids),
    });
}

export interface AdminArtifact {
    id: string;
    package_id: string;
    display_name: string;
    version: string;
    arch: string;
    category: string | null;
    sha256: string;
    size_bytes: number;
    state: string;
    created_at: string;
    maintainer: string | null;
    description: string | null;
    sources?: string[];
    legacy_evidence?: LegacyEvidence;
    public_release_blocked: boolean;
}

export interface AdminPackagePage {
    items: AdminArtifact[];
    total: number;
    page: number;
    pageSize: number;
    awaitingReview: number;
    awaitingPublication: number;
    runtimeFirmware: string | null;
    versionCounts: Record<string, number>;
    runtimeResults: Partial<Record<string, RuntimeCheck["result"]>>;
}

export function getAdminPackagePage(
    page: number,
    queue: string,
    packageId?: string,
    filters: { keyword?: string; state?: string; manual?: boolean } = {},
) {
    const query = new URLSearchParams({ page: String(page), queue });
    if (packageId) query.set("packageId", packageId);
    else if (!filters.manual) query.set("grouped", "true");
    if (filters.keyword) query.set("keyword", filters.keyword);
    if (filters.state) query.set("state", filters.state);
    if (filters.manual) query.set("manual", "true");
    return request<AdminPackagePage>(path + "/page?" + query);
}

export function listAdminPackageIds() {
    return request<string[]>(path + "/package-ids");
}

export function getAdminArtifact(id: string) {
    return request<AdminArtifact>(path + "/" + encodeURIComponent(id));
}

export interface SpkUploadFailure {
    id: string;
    fileName: string;
    sizeBytes: number;
    errorCode: string;
    reason: string;
    actor: string;
    occurredAt: number;
}

export function listSpkUploadFailures(
    page: number,
    filters: Record<string, string>,
) {
    return requestPage<SpkUploadFailure>(
        path + "/upload-failures",
        page,
        filters,
    );
}

export function uploadSpk(file: File) {
    const body = new FormData();
    body.append("file", file);
    return request<AdminArtifact>(path, { method: "POST", body });
}

export function getAdminPackageVersions(packageId: string) {
    const query = new URLSearchParams({ packageId });
    return request<AdminArtifact[]>(path + "/versions?" + query);
}
