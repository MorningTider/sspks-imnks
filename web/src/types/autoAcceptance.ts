export type AcceptancePhase =
    "SEED" | "VERIFY" | "AFTER" | "RESTART" | "RESTORE";
export type AcceptanceService = "postgres" | "mysql" | "redis" | "rabbitmq";
export type AcceptanceModule =
    | "install"
    | "uninstall"
    | "process"
    | "http"
    | "tcp"
    | "files"
    | "sqlite"
    | "api"
    | "business"
    | "upgrade"
    | "backup"
    | "restart"
    | "services"
    | "archive";

export interface AcceptanceScenario {
    id: string;
    phase: AcceptancePhase;
    method?: "GET" | "POST" | "PUT" | "PATCH" | "DELETE";
    path: string;
    media?: "png" | "jpeg" | "mp4" | "wav";
    body?: unknown;
    status?: number;
    expect?: Record<string, unknown>;
    capture?: Record<string, string>;
    headers?: Record<string, string>;
}

export interface AcceptancePolicy {
    modules?: TemplateReference[];
    mode?: "AUTO" | "REQUIRED";
    ai?: boolean;
    aiProvider?: string;
    requireBaseline?: boolean;
    required?: AcceptanceModule[];
    port?: number;
    healthPath?: string;
    dataPaths?: string[];
    sqlitePaths?: string[];
    startupSeconds?: number;
    retries?: number;
    services?: { kind: AcceptanceService; version: string }[];
    entrypoint?: string[];
    checks?: AcceptanceScenario[];
}

export type AcceptanceResult = "PASSED" | "FAILED" | "UNCOVERED" | "PREVIEW";
export type CheckStatus = Exclude<AcceptanceResult, "PREVIEW"> | "SKIPPED";

export interface AcceptanceEvidence {
    schemaVersion: number;
    packageId: string;
    version: string;
    sha256: string;
    previousVersion?: string | null;
    scope: "CROSS" | "REPLAY" | "STATIC";
    status: AcceptanceResult;
    fingerprint: string;
    capabilities: string[];
    evidence: { kind: string; source: string; value: string }[];
    checks: { id: string; status: CheckStatus; detail: string }[];
    diagnostics: string[];
    plan: AcceptancePolicy;
}

export interface AcceptanceReport {
    id: string;
    artifactId: string | null;
    revision: number;
    createdAt: number;
    runId: string | null;
    status: AcceptanceResult | "RUNNING";
    message: string;
    aiStatus: "OFF" | "GENERATED" | "REUSED" | "UNAVAILABLE" | "REJECTED";
    report: AcceptanceEvidence | null;
}

export interface AcceptanceOverview {
    history?: PolicyRevision[];
    revision: number;
    policy: AcceptancePolicy;
    artifact: null | {
        id: string;
        packageId: string;
        version: string;
        sha256: string;
    };
    providers: string[];
    reports: AcceptanceReport[];
    available: boolean;
}

export interface TemplateReference {
    id: string;
    revision: number;
}
export interface PolicyRevision {
    revision: number;
    actor: string;
    createdAt: number;
    templateId?: string;
    templateRevision?: number;
    templateName?: string;
}
export interface TemplateSummary extends TemplateReference {
    name: string;
    actor: string;
    createdAt: number;
    approvedBy: string | null;
    approvedAt: number | null;
    composite: boolean;
}
export interface TemplateContent {
    name: string;
    policy: AcceptancePolicy;
}
export interface AcceptanceTemplate extends TemplateSummary, TemplateContent {}
