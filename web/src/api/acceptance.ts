import { request } from "./request";
import type { PreflightReport } from "./devices";

export interface AcceptancePolicy {
    deviceId?: string;
    groupName?: string;
    mode: "INSTALL" | "UPGRADE";
    baseline?: string;
    timeoutSeconds: number;
    restart: boolean;
    healthPort?: number;
    healthPath?: string;
    dataPaths: string[];
    checkMenu: boolean;
    checkBackup: boolean;
}

export type AcceptanceState =
    | "AWAITING_AUTH"
    | "QUEUED"
    | "PREFLIGHT"
    | "INSTALLING"
    | "RECONCILING"
    | "PASSED"
    | "FAILED"
    | "CANCELLED"
    | "REVIEW";

export interface AcceptanceTask {
    id: string;
    projectId: string;
    runId: string;
    nodeId: string;
    artifactId: string;
    packageId: string;
    version: string;
    sha256: string;
    deviceId: string;
    deviceName: string;
    host: string;
    model: string | null;
    architecture: string | null;
    dsmVersion: string | null;
    installedVersion: string | null;
    state: AcceptanceState;
    message: string | null;
    actor: string | null;
    createdAt: number;
    authorizedAt: number | null;
    startedAt: number | null;
    completedAt: number | null;
    deadline: number | null;
    revision: number;
    policy: AcceptancePolicy;
    checks: PreflightReport["checks"];
}

const base = "/api/admin/acceptance";

async function read<T>(url: string, options?: RequestInit) {
    const result = await request<T>(url, options);
    if (result == null) throw new Error("未收到实机验收结果，请刷新");
    return result;
}

export function listAcceptanceTasks(runId?: string) {
    return read<AcceptanceTask[]>(
        base + (runId ? "?runId=" + encodeURIComponent(runId) : ""),
    );
}

export function authorizeTask(task: AcceptanceTask, password: string) {
    const { revision, host, sha256 } = task;
    return read<AcceptanceTask>(
        base + "/" + encodeURIComponent(task.id) + "/authorize",
        {
            method: "POST",
            headers: { "Content-Type": "application/json" },
            body: JSON.stringify({ password, revision, host, sha256 }),
        },
    );
}

export function cancelTask(id: string) {
    return read<AcceptanceTask>(
        base + "/" + encodeURIComponent(id) + "/cancel",
        { method: "POST" },
    );
}
