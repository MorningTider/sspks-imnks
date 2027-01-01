import type { StepExecutor, StageLimits } from "./buildTasks";
import { request } from "./request";

export interface Environment extends StageLimits {
    name: string;
    executor: StepExecutor;
    image: string;
    dependency: string | null;
    tools?: Record<string, string> | null;
    platform?: string | null;
}

export interface MirrorRegistration {
    origin: string;
    version: string;
    authenticated: boolean;
}

export interface OperationLimits {
    toolchainCacheMinutes: number;
    toolchainOfflineHours: number;
    toolchainPublicEnabled: boolean;
    synologyDependenciesEnabled: boolean;
    imageArchiveBytes: number;
    dependencyUploadBytes: number;
    warningPollMs: number;
    webhookPollMs: number;
}
export type OperationsPolicy = {
    [K in keyof OperationLimits]: OperationLimits[K] | null;
};

export interface Limits {
    operations: OperationLimits;
    buildSeconds: number;
    registries: string[];
    mirrors: { origin: string; authenticated: boolean }[];
    managed: MirrorRegistration[];
    allowManaged: boolean;
    canEncrypt: boolean;
    proxy: boolean;
}

interface Runtime {
    acceptanceFirmware: string | null;
    buildSeconds: number | null;
    clientGiB: number | null;
    builderGiB: number | null;
    builderCpus: number | null;
    builderPids: number | null;
    containerPids: number | null;
    recoveryDays: number | null;
    logDays: number | null;
    publisher: string | null;
    connectSeconds: number;
    readSeconds: number;
    fileSeconds: number;
    batchSeconds: number;
    warnings: {
        overdueMinutes: number;
        consecutiveFailures: number;
        cacheFreeGiB: number;
    };
    routes: {
        name: string;
        source: string;
        destination: string;
        enabled: boolean;
    }[];
}

interface Price {
    provider: string;
    model: string;
    currency: string;
    inputPerMillion: number;
    outputPerMillion: number;
}
interface Budget {
    projectId: string;
    currency: string;
    amount: number;
}
export type NetworkKind =
    "git" | "github" | "toolchain" | "docker" | "dependency" | "external";
export interface NetworkCheck {
    kind: NetworkKind;
    selection: string | null;
    target: string;
    result: string;
    status: number | null;
    elapsedMillis: number;
    attempts: number;
    at: string;
}
export interface ServiceInfo {
    imageMirrors: string[];
    networkChecks: NetworkCheck[];
    rates: Price[];
    budgets: Budget[];
    proxies: string[];
    connections: { id: string; allowPath: boolean }[];
    schedules: {
        name: string;
        cron: string;
        zone: string;
        inherited: boolean;
        last: string | null;
        next: string | null;
    }[];
}
export interface ServicePolicy {
    githubCredentialId: string | null;
    smtpConnect: number;
    smtpIo: number;
    webhookSeconds: number;
    maxDeliveries: number;
    firstDelay: number;
    laterDelay: number;
    httpSeconds: number;
    mcpSeconds: number;
    catalogSeconds: number;
    packageSeconds: number;
    upstreamCron: string | null;
    catalogCron: string | null;
    zone: string | null;
    disabledHttp: string[];
    gitProxy: string | null;
    githubProxy: string | null;
    githubTimeoutSeconds: number;
    githubFallbackProxies: string[];
    toolchainProxy: string | null;
    imageMirror: string | null;
    dependencyProxy: string | null;
    externalProxy: string | null;
    rates: Price[] | null;
    budgets: Budget[] | null;
}
export interface ResourceScheduling {
    resourceScheduling: boolean;
    maxBuildsPerHost: number;
    cpuPressurePercent: number;
    memoryHeadroomMiB: number;
    dockerHeadroomMiB: number;
}
export interface Automation extends ResourceScheduling {
    revision: number;
    maxConcurrentBuilds: number;
    queueMinutes: number;
    scheduleRetries: number;
    retryMinutes: number;
    transferAttempts: number;
    transferDelaySeconds: number;
    protectedIds: string[];
    environments: Environment[];
    runtime: Runtime;
    services: ServicePolicy;
    operations: OperationsPolicy;
}

export const automationUrl = "/api/admin/platform/settings/automation";
export function readAutomation(revision?: number) {
    return request<Automation>(
        revision ? automationUrl + "/" + revision : automationUrl,
    );
}
