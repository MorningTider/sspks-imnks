import { request } from "./request";
import type { RuntimeCheck } from "./runtimeChecks";

const path = "/api/admin/packages";

export interface AdminArtifact {
    id: string;
    package_id: string;
    display_name: string;
    version: string;
    arch: string;
    category: string | null;
    sha256: string;
    state: string;
    created_at: string;
    maintainer: string | null;
    description: string | null;
    sources?: string[];
    public_release_blocked: boolean;
}

interface AdminPackagePage {
    items: AdminArtifact[];
    total: number;
    page: number;
    pageSize: number;
    awaitingReview: number;
    awaitingPublication: number;
    runtimeFirmware: string | null;
    runtimeResults: Partial<Record<string, RuntimeCheck["result"]>>;
}

export function getAdminPackagePage(page: number, queue: string) {
    const query = new URLSearchParams({ page: String(page), queue });
    return request<AdminPackagePage>(path + "/page?" + query);
}

export function getAdminArtifact(id: string) {
    return request<AdminArtifact>(path + "/" + encodeURIComponent(id));
}

export function getAdminPackageVersions(packageId: string) {
    const query = new URLSearchParams({ packageId });
    return request<AdminArtifact[]>(path + "/versions?" + query);
}
