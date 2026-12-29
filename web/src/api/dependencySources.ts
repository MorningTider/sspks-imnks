import { request } from "./request";

export interface DependencyRoute {
    source: string;
    proxy: string;
}

export interface DependencyGroup {
    ecosystem: string;
    routes: DependencyRoute[];
}

export interface DependencyDirectory {
    revision: number;
    catalog: string;
    groups: DependencyGroup[];
    ecosystems: { id: string; label: string; origin: string; prefix: string }[];
    repositories: {
        id: string;
        ecosystem: string;
        kind: "PRIVATE" | "DOMESTIC";
        base: string;
        credential: boolean;
    }[];
    proxies: string[];
    requiresReview: boolean;
}

const path = "/api/admin/platform/settings/dependency-sources";

export function readDependencySources() {
    return request<DependencyDirectory>(path);
}

export function saveDependencySources(
    current: DependencyDirectory,
    groups: DependencyGroup[],
) {
    const { revision, catalog } = current;
    return request<DependencyDirectory>(path, {
        method: "PUT",
        headers: { "Content-Type": "application/json" },
        body: JSON.stringify({ revision, catalog, groups }),
    });
}
