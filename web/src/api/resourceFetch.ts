import { request } from "./request";

export type Strategy =
    "local-cache" | "git-fetch" | "git-batch-fetch" | "source-archive";
export type PolicyScope = "global" | "project" | "node";
export type PolicyOrigin = PolicyScope | "default";
export interface ResourceFetchSettings {
    timeoutSeconds: number;
    lowSpeedSeconds: number;
    maxAttempts: number;
    archiveFallback: boolean;
    archiveTimeoutSeconds: number;
    cacheEnabled: boolean;
    cacheMaxMiB: number;
    incremental: boolean;
    batchEnabled: boolean;
    batchSize: number;
    concurrency: number;
    adaptive: boolean;
    resume: boolean;
    backoff: "exponential" | "fixed";
    strategies: Strategy[];
}

export interface ResourceFetchPolicy {
    overrides: Partial<ResourceFetchSettings>;
    effective: ResourceFetchSettings;
    inherited: ResourceFetchSettings;
    sources: Record<keyof ResourceFetchSettings, PolicyOrigin>;
    inheritedSources: Record<keyof ResourceFetchSettings, PolicyOrigin>;
}

export interface PolicyTarget {
    projectId?: string;
    nodeId?: string;
}

export async function resourceFetchPolicy(
    target: PolicyTarget,
    overrides?: Partial<ResourceFetchSettings>,
) {
    const params = new URLSearchParams();
    if (target.projectId) params.set("projectId", target.projectId);
    if (target.nodeId) params.set("nodeId", target.nodeId);
    const path =
        "/api/admin/platform/settings/resource-fetch" +
        (params.size ? "?" + params : "");
    const result = await request<ResourceFetchPolicy>(
        path,
        overrides
            ? {
                  method: "PUT",
                  headers: { "Content-Type": "application/json" },
                  body: JSON.stringify(overrides),
              }
            : {},
    );
    if (!result) throw new Error("平台没有返回资源获取策略。");
    return result;
}
