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
    ecosystem?: string | null;
    origin: string;
    requests: number;
    successes: number;
    transient: number;
    bytes: number;
    elapsedMillis: number;
    cooling: boolean;
}

export interface DependencyEndpoint {
    id: string;
    ecosystem: string;
    kind: "PRIVATE" | "DOMESTIC" | "OFFICIAL";
    base: string;
    credential: boolean;
}

export interface DependencyDirectory {
    activity?:
        | {
              reportedAt: number;
              workerName?: string | null;
              transfers: DependencyTransfer[];
          }[]
        | null;
    revision: number;
    catalog: string;
    groups: DependencyGroup[];
    ecosystems: { id: string; label: string; origin: string; prefix: string }[];
    repositories: DependencyEndpoint[];
    /** 仅旧版服务省略此字段。空数组表示没有可用默认源。 */
    defaults?: DependencyEndpoint[];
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
    format?: 2;
    policyRevision?: number;
    groups?: DependencyGroup[];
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

interface VerificationJob {
    id: string;
    report: DependencyVerification | null;
}

export interface RecentVerification extends DependencyRoute, VerificationJob {
    ecosystem: string;
    worker: string | null;
    startedAt: number;
    waiting: boolean;
    resolvedProxy: string | null;
}

export function readDependencyVerifications(signal: AbortSignal) {
    return request<{ workers: string[]; jobs: RecentVerification[] }>(
        path + "/verifications",
        { signal },
    );
}

export function queueDependencyProbe(
    worker: string,
    catalog: string,
    ecosystem: string,
    route: DependencyRoute,
) {
    return request<VerificationJob>(
        path + "/verifications/workers/" + encodeURIComponent(worker),
        {
            method: "POST",
            headers: { "Content-Type": "application/json" },
            body: JSON.stringify({
                catalog,
                ecosystem,
                source: route.source,
                proxy: route.proxy,
            }),
        },
    );
}

// 长文件验证使用短轮询。切换生态、修改草稿或离页时停止读取，不重新提交下载。
function pause(ms: number, signal: AbortSignal) {
    return new Promise<void>((resolve, reject) => {
        if (signal.aborted) {
            reject(signal.reason);
            return;
        }
        const timer = setTimeout(() => {
            signal.removeEventListener("abort", cancel);
            resolve();
        }, ms);
        function cancel() {
            clearTimeout(timer);
            reject(signal.reason);
        }
        signal.addEventListener("abort", cancel, { once: true });
    });
}

export async function verifyDependencySource(
    catalog: string,
    ecosystem: string,
    { source, proxy }: DependencyRoute,
    signal: AbortSignal,
): Promise<DependencyVerification | null> {
    const endpoint = path + "/verifications";
    const started = await request<VerificationJob>(endpoint, {
        method: "POST",
        headers: { "Content-Type": "application/json" },
        body: JSON.stringify({ catalog, ecosystem, source, proxy }),
        signal,
    });
    if (!started?.id) throw new Error("未收到文件验证任务标识。");
    if (started.report) return started.report;
    const until = Date.now() + 315000;
    let delay = 500;
    while (Date.now() < until) {
        await pause(delay, signal);
        const current = await request<VerificationJob>(
            endpoint + "/" + encodeURIComponent(started.id),
            { signal },
        );
        if (!current || current.id !== started.id)
            throw new Error("验证结果未对应本次任务。");
        if (current.report) return current.report;
        delay = Math.min(3000, delay + 500);
    }
    throw new Error("验证结果等待超时，请检查平台服务。");
}

export type DependencyTimeout = {
    revision: number;
    connectSeconds: number;
    fileSeconds: number;
};

export function readDependencyTimeout(ecosystem: string) {
    return request<DependencyTimeout>(
        path + "/timeouts/" + encodeURIComponent(ecosystem),
    );
}

export function saveDependencyTimeout(
    ecosystem: string,
    timeout: DependencyTimeout,
) {
    return request<DependencyTimeout>(
        path + "/timeouts/" + encodeURIComponent(ecosystem),
        {
            method: "PUT",
            headers: { "Content-Type": "application/json" },
            body: JSON.stringify(timeout),
        },
    );
}
