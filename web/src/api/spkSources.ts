import { request } from "./request";

export const sourceLabels = {
    MANUAL: "手动上传",
    BUILD: "平台构建",
    UPSTREAM: "上游成品",
    EXTERNAL: "第三方套件源",
    UNKNOWN: "历史来源不明",
};

export type WorkflowProduct = "BUILD" | "UPSTREAM" | "EXTERNAL";

export interface SourceRule {
    packageId: string | null;
    projectId: string | null;
    revision: string | null;
    kinds: WorkflowProduct[];
}

export interface SourcePolicy {
    version: number;
    allowManualUpload: boolean;
    requireWorkflowBuild: boolean;
    rules: SourceRule[];
}

export interface OriginRecord {
    initial: boolean;
    kind: keyof typeof sourceLabels;
    trigger: string;
    projectId: string | null;
    revision: string | null;
    runId: string | null;
    taskId: string | null;
    reference: string | null;
    recordedAt: number;
}

export interface OriginHistory {
    known: boolean;
    events: OriginRecord[];
}

const packages = "/api/admin/packages/";
const policyPath = packages + "source-policy";

export function readSourcePolicy() {
    return request<SourcePolicy>(policyPath);
}

export function saveSourcePolicy(value: SourcePolicy) {
    return request<SourcePolicy>(policyPath, {
        method: "PUT",
        headers: { "Content-Type": "application/json" },
        body: JSON.stringify(value),
    });
}

export function getOrigins(id: string) {
    return request<OriginHistory>(
        packages + encodeURIComponent(id) + "/origins",
    );
}
