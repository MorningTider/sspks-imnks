import type { NetworkCheck } from "./automation";
import { request } from "./request";

export interface DependencyRoute {
    source: string;
    proxy: string;
}

export interface DependencyGroup {
    ecosystem: string;
    routes: DependencyRoute[];
}

export interface DependencyTransfer extends DependencyRoute {
    origin: string;
    requests: number;
    successes: number;
    transient: number;
    bytes: number;
    elapsedMillis: number;
    cooling: boolean;
}

export interface DependencyDirectory {
    activity?:
        | {
              reportedAt: number;
              transfers: DependencyTransfer[];
          }[]
        | null;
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

export function checkDependencySource(
    catalog: string,
    ecosystem: string,
    { source, proxy }: DependencyRoute,
    signal: AbortSignal,
) {
    return request<NetworkCheck>(path + "/check", {
        method: "POST",
        headers: { "Content-Type": "application/json" },
        body: JSON.stringify({ catalog, ecosystem, source, proxy }),
        signal,
    });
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

export type DependencyRepository =
    DependencyDirectory["repositories"][number] & {
        builtin: boolean;
        enabled: boolean;
    };
export interface DependencyCatalog {
    revision: number;
    managed: boolean;
    catalog: string;
    repositories: DependencyRepository[];
}

export function readDependencyCatalog() {
    return request<DependencyCatalog>(path + "/catalog");
}

export function saveDependencyCatalog(value: DependencyCatalog) {
    return request<DependencyCatalog>(path + "/catalog", {
        method: "PUT",
        headers: { "Content-Type": "application/json" },
        body: JSON.stringify(value),
    });
}

export interface DependencyVerification {
    ok: boolean;
    result: string;
    status: number | null;
    bytes: number;
    elapsedMillis: number;
    sha256: string | null;
    sample: string;
}

export function verifyDependencySource(
    catalog: string,
    ecosystem: string,
    { source, proxy }: DependencyRoute,
    signal: AbortSignal,
) {
    return request<DependencyVerification>(path + "/verify", {
        method: "POST",
        headers: { "Content-Type": "application/json" },
        body: JSON.stringify({ catalog, ecosystem, source, proxy }),
        signal,
    });
}
