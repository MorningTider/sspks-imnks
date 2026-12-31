import { request } from "./request";

export const sourceLabels = {
    MANUAL: "手动上传",
    BUILD: "平台构建",
    UPSTREAM: "上游成品",
    EXTERNAL: "第三方套件源",
    UNKNOWN: "未记录来源",
};

export interface LegacyEvidence {
    manualUpload: boolean;
    taskId: string | null;
    commitSha: string | null;
}

export function sourceLabel(kind?: string, evidence?: LegacyEvidence) {
    if (kind && kind !== "UNKNOWN")
        return (
            sourceLabels[kind as keyof typeof sourceLabels] ??
            sourceLabels.UNKNOWN
        );
    if (evidence?.manualUpload) return "历史手动上传记录";
    if (evidence?.taskId) return "历史构建关联";
    return sourceLabels.UNKNOWN;
}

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
    allowManualDraftUpload?: boolean;
    allowTrustedImports?: boolean;
    requireWorkflowBuild: boolean;
    rules: SourceRule[];
    releaseRules?: ReleaseRule[];
}

export interface ReleaseRule {
    packageId: string;
    mode: "FIRST_OR_CROSS" | "CROSS" | "REPLAY_OR_CROSS";
    device: boolean;
    business: boolean;
    backup: boolean;
}

export interface StableEvidence {
    mode: ReleaseRule["mode"] | null;
    baseline: string | null;
    scope: string | null;
    previousVersion: string | null;
    status: string;
    passed: string[];
    missing: string[];
    devicePassed: boolean;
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
    legacyEvidence?: LegacyEvidence;
    releaseEvidence?: StableEvidence;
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
