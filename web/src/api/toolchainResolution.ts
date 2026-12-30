import type { Environment } from "./automation";
import { fixedImage } from "../utils/toolVersions";
import { request } from "./request";

export interface ToolRequirement {
    tool: string;
    constraint: string;
    evidence: string;
}
export type ToolchainPlatform = "linux/amd64" | "linux/arm64";
export interface ToolchainResolution {
    template: string;
    platform: ToolchainPlatform;
    image: string;
    lock: string | null;
    tag: string;
    versions: Record<string, string>;
    source: string;
    cache?: {
        state: "FRESH" | "STALE" | "LIVE";
        verifiedAt: number;
        expiresAt: number;
        offlineUntil: number;
        route: string;
        origin: string;
        warning: string | null;
    } | null;
    environment: Environment | null;
}

export interface ToolchainOptions {
    presets: string[];
    cache:
        ToolchainResolution["cache"] | { state: "EXPIRED"; verifiedAt: number };
    directories: { label: string; host: string; route: string }[];
}

export function toolchainOptions(
    template: string,
    platform: string,
    tools: ToolRequirement[],
) {
    return request<ToolchainOptions>("/api/admin/toolchains/options", {
        method: "POST",
        headers: { "Content-Type": "application/json" },
        body: JSON.stringify({ template, platform, tools }),
    });
}

export async function resolveToolchain(
    template: string,
    platform: string,
    tools: ToolRequirement[],
    refresh = false,
) {
    const result = await request<ToolchainResolution>(
        "/api/admin/toolchains/resolve" + (refresh ? "?refresh=true" : ""),
        {
            method: "POST",
            headers: { "Content-Type": "application/json" },
            body: JSON.stringify({ template, platform, tools }),
        },
    );
    if (
        !result ||
        result.template !== template ||
        !["linux/amd64", "linux/arm64"].includes(result.platform) ||
        (platform.startsWith("linux/") && result.platform !== platform) ||
        !fixedImage.test(result.image) ||
        (result.environment &&
            (result.environment.image !== result.image ||
                (result.environment.platform &&
                    result.environment.platform !== result.platform))) ||
        (!result.environment && !result.lock?.startsWith(result.platform + ";"))
    ) {
        throw new Error("工具链解析结果与当前构建目标不符，请重新分析。");
    }
    return result;
}

export interface ToolchainPin {
    status?: "CURRENT" | "HISTORY" | "PROJECT_DELETED" | "WORKFLOW_DELETED";
    projectId?: string;
    projectName?: string;
    workDirectory?: string;
    revisionId: string;
    position: number;
    name: string;
    image: string;
    template: string;
    lock: string;
}

export interface ToolchainOverview {
    templates: string[];
    automaticTemplates: string[];
    registries: string[];
    locks: ToolchainPin[];
}

export function readToolchains() {
    return request<ToolchainOverview>("/api/admin/toolchains");
}

export interface CatalogStatus {
    entries: number;
    fresh: number;
    stale: number;
    offlineHours: number;
    ttlMinutes: number;
    route: string;
    lastVerifiedAt: number | null;
    syncing: boolean;
    lastSyncAt: number | null;
    lastFailures: number;
}
export interface ManagedMirror {
    id: string;
    host: string;
    cdn: string | null;
    revision: number;
}
export interface CatalogSources {
    selected: string;
    mirrors: Record<string, string>;
    managed: ManagedMirror[];
}
export interface SourceReport {
    tags: boolean;
    architecture: boolean;
    digest: boolean;
    download: boolean;
    version: string | null;
    failure: string | null;
}
const directory = "/api/admin/toolchains";
export interface ProjectEnvironment {
    environmentEvents?: string[];
    taskId: string;
    commitSha: string;
    revisionId: string | null;
    attemptId: string | null;
    finishedAt: string | null;
    analysisAvailable: boolean;
    analysisTruncated: boolean;
    locations: {
        directory: string;
        templates: string[];
        tools: ToolRequirement[];
    }[];
    steps: {
        name: string;
        directory: string;
        executor: string;
        template: string | null;
        lock: string | null;
        image: string;
        actualImageId: string | null;
        actualPlatform: string | null;
        versions: Record<string, string>;
    }[];
    bases: string[];
    dynamicBase: boolean;
    packageOnly: boolean;
}

export function readProjectEnvironment(id: string) {
    return request<ProjectEnvironment>(
        directory + "/tasks/" + encodeURIComponent(id),
    );
}

export interface EnvironmentPolicy {
    revision: number;
    enabled: boolean;
    baseImage: string;
    candidates: string[];
    generate: boolean;
    catalog?: {
        sources: Record<string, string>;
        requirements: Record<string, string>;
        allowUpgrade: boolean;
        autoResolve?: boolean;
        adaptDockerfile?: boolean;
        trialBuild?: boolean;
    } | null;
}

function policyPath(projectId: string) {
    return (
        directory +
        "/projects/" +
        encodeURIComponent(projectId) +
        "/environment"
    );
}
export interface EnvironmentDirectoryStatus {
    entries: number;
    platforms: string[];
    convertedAt?: number | null;
    syncing: boolean;
    failures: number;
    sources?: Array<{
        template: string;
        origin: string;
        proxied: boolean;
        versions: Record<string, string[]>;
        failure?: string | null;
    }>;
}
export function environmentDirectory(projectId: string, sync = false) {
    return request<EnvironmentDirectoryStatus>(
        policyPath(projectId) + "/directory",
        sync ? { method: "POST" } : {},
    );
}
export function readEnvironmentPolicy(projectId: string) {
    return request<EnvironmentPolicy>(policyPath(projectId));
}
export function saveEnvironmentPolicy(
    projectId: string,
    policy: EnvironmentPolicy,
) {
    return request<EnvironmentPolicy>(policyPath(projectId), {
        method: "PUT",
        headers: { "Content-Type": "application/json" },
        body: JSON.stringify(policy),
    });
}

export function cacheStatus(sync = false) {
    return request<CatalogStatus>(
        directory + (sync ? "/cache/sync" : "/cache"),
        sync ? { method: "POST" } : {},
    );
}
export function catalogSources() {
    return request<CatalogSources>(directory + "/mirrors");
}
export function saveMirrorEntry(entry: {
    id: string;
    url: string;
    cdn: string | null;
    revision: number;
}) {
    return request<void>(directory + "/mirrors/entries", {
        method: "PUT",
        headers: { "Content-Type": "application/json" },
        body: JSON.stringify(entry),
    });
}
export function removeMirrorEntry(id: string, revision: number) {
    return request<void>(directory + "/mirrors/entries/remove", {
        method: "POST",
        headers: { "Content-Type": "application/json" },
        body: JSON.stringify({ id, revision }),
    });
}
export function checkSource(
    id: string,
    template: string,
    platform: ToolchainPlatform,
    apply: boolean,
    revision: number,
) {
    return request<SourceReport>(
        directory + (apply ? "/mirrors" : "/mirrors/test"),
        {
            method: apply ? "PUT" : "POST",
            headers: { "Content-Type": "application/json" },
            body: JSON.stringify({ id, template, platform, revision }),
        },
    );
}
export function routeLabel(route: string) {
    if (route === "direct") return "直连";
    if (route === "deployment") return "部署代理";
    return route.replace(/^proxy:/, "代理 ");
}
