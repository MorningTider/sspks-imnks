import type { InventoryProfile } from "../utils/targetProfile";
import { requestPage } from "../utils/adminPage";
import { request } from "./request";
import type { BuildProject, PipelineDraft } from "./buildTasks";
import type { PublicationTarget } from "./deviceAcceptance";

export type WorkflowKind =
    | "RESOURCE"
    | "ENVIRONMENT"
    | "DETECT"
    | "DOWNLOAD_SPK"
    | "DISCOVER_SPK"
    | "USE_SPK"
    | "FETCH_SPK"
    | "CATALOG_SPK"
    | "RESOLVE_RELEASE"
    | "RELEASE_ARCHIVE"
    | "FETCH_ARCHIVE"
    | "READ_SOURCE_VALUE"
    | "PREPARE_NPM"
    | "PREPARE_UV"
    | "PREPARE_SOURCE"
    | "BUILD_SPK"
    | "BUILD_APPLICATION"
    | "PACKAGE_SPK"
    | "VERIFY_SPK"
    | "DEVICE_ACCEPTANCE"
    | "IMPORT_SPK"
    | "APPROVAL"
    | "PUBLISH"
    | "CHECK_PACKAGE"
    | "SCRIPT"
    | "IF"
    | "MERGE"
    | "FOR_EACH"
    | "REPEAT"
    | "CALL"
    | "GATE"
    | "HTTP"
    | "NOTIFY";

export interface WorkflowPosition {
    x: number;
    y: number;
}

export interface WorkflowScript {
    runtime?: "shell" | "python" | "npm";
    image: string;
    workDirectory: string;
    command: string;
}

export interface WorkflowNodeTemplate {
    id: string | null;
    name: string;
    script: WorkflowScript;
    contract?: WorkflowNodeContract | null;
}

export interface WorkflowNodeContract {
    inputs: WorkflowValuePort[];
    outputs: WorkflowValuePort[];
    defaults: Record<string, WorkflowValue>;
    fileInputs: string[];
    fileOutput: boolean;
    onboarding?: OnboardingRule | null;
}

export interface OnboardingRule {
    matchFiles: string[];
    architecture: "x86_64" | "armv8";
    artifactPath: string;
    startCommand: string;
    dataDirectory: string;
    readyCommand?: string | null;
    port?: number | null;
    dependencyArchiveSha256?: string | null;
}

export type WorkflowBranch = "TRUE" | "FALSE";
export type WorkflowOutcome =
    "SUCCEEDED" | "FAILED" | "FINISHED" | "WAITING_APPROVAL" | WorkflowBranch;
export type WorkflowComparison =
    "EQ" | "NE" | "GT" | "GE" | "LT" | "LE" | "CONTAINS";
export type WorkflowChangelogMode =
    "MANUAL" | "UPSTREAM" | "COMMIT" | "AI" | "AI_CUSTOM";
export const defaultChangelogMode: WorkflowChangelogMode = "UPSTREAM";

export interface WorkflowDecision {
    source: WorkflowValueBinding;
    comparison: WorkflowComparison;
    expected: string | number | boolean | null;
}

export interface WorkflowScriptFiles {
    output: boolean;
    inputs: { name: string; stepId: string }[];
}

export type WorkflowValueType =
    | "STRING"
    | "NUMBER"
    | "BOOLEAN"
    | "JSON"
    | "RELEASE"
    | "ARCHIVE"
    | "SOURCE_ARCHIVE";

export const workflowValueTypeLabels: Record<WorkflowValueType, string> = {
    STRING: "字符串",
    NUMBER: "数字",
    BOOLEAN: "布尔值",
    JSON: "JSON",
    RELEASE: "发行版",
    ARCHIVE: "归档",
    SOURCE_ARCHIVE: "源码归档",
};

export interface WorkflowNodePorts {
    kind: WorkflowKind;
    inputs: WorkflowValuePort[];
    outputs: WorkflowValuePort[];
}

export function listWorkflowNodePorts() {
    return request<WorkflowNodePorts[]>(
        "/api/admin/upstream/workflow-node-ports",
    );
}
export type WorkflowValue =
    string | number | boolean | null | unknown[] | { [key: string]: unknown };
export interface WorkflowValuePort {
    name: string;
    type: WorkflowValueType;
    optional?: boolean;
}
export interface WorkflowValueBinding {
    stepId: string;
    output: string;
}
export interface WorkflowScriptValues {
    inputs: (WorkflowValuePort & {
        literal?: WorkflowValue;
        binding?: WorkflowValueBinding;
    })[];
    outputs: WorkflowValuePort[];
}

export interface WorkflowCall {
    projectId: string | null;
    steps?: WorkflowStep[] | null;
    revision?: string | null;
    input?: WorkflowValueBinding | null;
    argument?: WorkflowValue;
    output?: WorkflowValueBinding | null;
    concurrency?: number | null;
    times?: number | null;
    untilTrue?: boolean;
}

export type WorkflowHttpMethod = "GET" | "POST" | "PUT" | "PATCH" | "DELETE";
export interface WorkflowAction {
    target: string;
    method: WorkflowHttpMethod;
    path?: string | null;
    body?: WorkflowValue;
    input?: WorkflowValueBinding | null;
}
export interface WorkflowConnection {
    id: string;
    allowPath: boolean;
}
export interface WorkflowDependency {
    name: string;
    kind: "NPM" | "PYTHON" | "RELEASE" | "ARCHIVE";
}
export interface WorkflowApproval {
    publishTarget?: PublicationTarget | null;
    rejectMissingEvidence?: boolean | null;
    mode: "MANUAL" | "AUTO" | "AI";
    packageId?: string | null;
    firmware?: string | null;
    provider?: string | null;
    model?: string | null;
    instructions?: string | null;
    approver?: string | null;
    notification?: WorkflowNotification | null;
}
export interface WorkflowNotification {
    target: string;
    recipient?: string;
    text: string;
}
export type WorkflowNotificationChannel =
    | "WEBHOOK"
    | "BOT"
    | "WECOM_APP"
    | "WECHAT"
    | "EMAIL"
    | "FEISHU"
    | "SYNOLOGY_CHAT"
    | "TELEGRAM"
    | "IYUU";
export interface WorkflowNotificationConnection {
    id: string;
    name: string;
    channel: WorkflowNotificationChannel;
    address?: string;
    corporation?: string;
    agentId?: number;
    credentialConfigured: boolean;
    recipient?: string | null;
}
const notificationConnections = "/api/admin/workflow-notifications/connections";

export function listWorkflowNotificationConnections() {
    return request<WorkflowNotificationConnection[]>(notificationConnections);
}
export function saveWorkflowNotificationConnection(
    id: string,
    body: Omit<
        WorkflowNotificationConnection,
        "id" | "credentialConfigured"
    > & { secret?: string; signingSecret?: string },
) {
    return request<WorkflowNotificationConnection>(
        notificationConnections + (id ? "/" + encodeURIComponent(id) : ""),
        {
            method: id ? "PUT" : "POST",
            headers: { "Content-Type": "application/json" },
            body: JSON.stringify(body),
        },
    );
}

export interface WorkflowNotificationDelivery {
    id: string;
    eventType: "FAILED" | "WAITING_APPROVAL";
    connection: string;
    state: "QUEUED" | "SENDING" | "SENT" | "FAILED" | "CANCELLED";
    attempts: number;
    updatedAt: number;
    diagnostic?: WorkflowNotificationResult | null;
}

export interface WorkflowNotificationResult {
    code: string;
    message: string;
}

export function testWorkflowNotificationConnection(
    id: string,
    recipient: string,
) {
    return request<WorkflowNotificationResult>(
        notificationConnections + "/" + encodeURIComponent(id) + "/test",
        {
            method: "POST",
            headers: { "Content-Type": "application/json" },
            body: JSON.stringify({ recipient }),
        },
    );
}

export function readWorkflowFailureNotifications(project: string) {
    return request<WorkflowNotification[]>(
        workflowPath(project) + "/notifications",
    );
}

export function saveWorkflowFailureNotifications(
    project: string,
    items: WorkflowNotification[],
) {
    return request<void>(workflowPath(project) + "/notifications", {
        method: "PUT",
        headers: { "Content-Type": "application/json" },
        body: JSON.stringify(items),
    });
}

export function listWorkflowNotificationDeliveries(
    project: string,
    run: string,
) {
    return request<WorkflowNotificationDelivery[]>(
        workflowPath(project) +
            "/runs/" +
            encodeURIComponent(run) +
            "/notifications",
    );
}

export interface AssignedApproval {
    project: string;
    node?: string | null;
    ref?: string | null;
    artifactId?: string | null;
    instructions?: string | null;
    status: "WAITING" | "APPROVED" | "REJECTED";
    reviewer?: string | null;
    reviewedAt?: number | null;
    note?: string | null;
    artifacts?: AssignedApprovalArtifact[];
}

interface AssignedApprovalArtifact {
    id: string;
    packageId?: string | null;
    displayName?: string | null;
    version?: string | null;
    architecture?: string | null;
    minimumDsm?: string | null;
    maximumDsm?: string | null;
    sha256?: string | null;
    available: boolean;
    staticChecks: {
        node?: string | null;
        targetDsm?: string | null;
        state: string;
        checkedAt?: number | null;
    }[];
    deviceChecks?: {
        nodeId: string;
        node: string;
        state: string;
        checkedAt: number | null;
        message: string | null;
    }[];
    runtimeChecks: {
        firmware: string;
        result: string;
        checkedAt: string;
        model?: string | null;
        architecture?: string | null;
    }[];
}

function approvalPath(project: string, run: string, node: string) {
    return (
        "/api/account/workflow-approvals/" +
        [project, run, node].map(encodeURIComponent).join("/")
    );
}

export function readAssignedApproval(
    project: string,
    run: string,
    node: string,
) {
    return request<AssignedApproval>(approvalPath(project, run, node));
}

export function submitAssignedApproval(
    project: string,
    run: string,
    node: string,
    approved: boolean,
    note: string,
) {
    return request<void>(approvalPath(project, run, node), {
        method: "POST",
        headers: { "Content-Type": "application/json" },
        body: JSON.stringify({ approved, note }),
    });
}

export interface WorkflowStep {
    id: string;
    name: string | null;
    after: string[];
    kind: WorkflowKind;
    value: string;
    versionFromTag?: boolean | null;
    input?: string | null;
    targetArchitecture?: string | null;
    script?: WorkflowScript | null;
    position?: WorkflowPosition | null;
    conditions?: Record<string, WorkflowOutcome>;
    routing?: {
        predicates?: Record<string, WorkflowDecision>;
        join?: "ALL" | "ANY" | null;
        waypoints?: Record<string, WorkflowPosition>;
    } | null;
    files?: WorkflowScriptFiles | null;
    values?: WorkflowScriptValues | null;
    decision?: WorkflowDecision | null;
    call?: WorkflowCall | null;
    action?: WorkflowAction | null;
    settings?: {
        resource?: {
            id: string;
            revisionId: string;
            revision: number;
            name: string;
            sha256?: string | null;
            followLatest?: boolean | null;
        } | null;
        useCatalogDownloadToken?: boolean;
        dependencies?: WorkflowDependency[];
        confirmed?: boolean;
        approval?: WorkflowApproval;
        checks?: {
            packageId?: string | null;
            sha256?: string | null;
            targetModel?: string | null;
        };
        notifications?: WorkflowNotification[];
        incrementRevision?: boolean | null;
        changelogMode?: WorkflowChangelogMode | null;
        fallbackRevision?: string | null;
        variants?: { architecture: string; revision: string }[];
    } | null;
    outputPorts?: WorkflowValuePort[];
}

export interface WorkflowCalendar {
    frequency:
        | "PLATFORM"
        | "HOURLY"
        | "DAILY"
        | "WEEKLY"
        | "MONTHLY"
        | "INTERVAL"
        | "CRON";
    intervalMinutes?: number | null;
    hour?: number | null;
    minute?: number | null;
    weekdays?: number[] | null;
    monthDay?: number | null;
    zone?: string | null;
    cron?: string | null;
    nextCheckAt?: number | null;
}

export interface WorkflowEntry {
    id: string;
    name: string;
    mode: "MANUAL" | "WEBHOOK" | "CRON";
    enabled: boolean;
    roots: string[];
    newVersionOnly: boolean;
    calendar?: WorkflowCalendar | null;
    nextAt?: number | null;
    lastCheckedAt?: number | null;
}

export interface WorkflowConfiguration {
    discovery?: DiscoveryReceipt;
    onboarding?: {
        id: string;
        submittedAt: number;
        state: "PENDING" | "ENABLED" | "FAILED";
        message?: string;
    };
    monitorOnly?: boolean;
    scheduled: boolean;
    tagOnly?: boolean | null;
    intervalMinutes?: number | null;
    calendar?: WorkflowCalendar | null;
    entries?: WorkflowEntry[] | null;
    revision: string | null;
    steps: WorkflowStep[];
}

export interface WorkflowNodeRun {
    id: string;
    state:
        | "PENDING"
        | "STALE"
        | "RUNNING"
        | "WAITING"
        | "FAILED"
        | "SUCCEEDED"
        | "SKIPPED";
    artifactId: string | null;
    buildId: string | null;
    message: string | null;
    attempts: number;
    completedAt: number | null;
    log: string[];
    children?: string[] | null;
    incoming?: string[] | null;
    outputs?: Record<string, WorkflowValue> | null;
    approver?: string | null;
}

export interface WorkflowRunTiming {
    startedAt?: number | null;
    completedAt?: number | null;
    queueMs?: number | null;
    executionMs?: number | null;
    approvalMs?: number | null;
}

export interface WorkflowRun {
    outcome?: {
        label: string;
        node: string;
        attempts: number;
        reason: string | null;
        notificationError: string | null;
    } | null;
    id: string;
    revision: string;
    steps: WorkflowStep[];
    ref: string;
    state:
        | "QUEUED"
        | "RUNNING"
        | "WAITING"
        | "CANCELLING"
        | "CANCELLED"
        | "FAILED"
        | "SUCCEEDED";
    nextStep: number;
    artifactId: string | null;
    buildId: string | null;
    message: string | null;
    createdAt: number;
    timing?: WorkflowRunTiming | null;
    nodes: WorkflowNodeRun[];
    entryName?: string | null;
    parentRunId?: string | null;
}

export interface WorkflowResourcePreview {
    version?: string | null;
    commit?: string | null;
    file?: string | null;
    sha256?: string | null;
    address?: string | null;
}

export function previewWorkflowResource(projectId: string, step: WorkflowStep) {
    return request<WorkflowResourcePreview>(
        workflowPath(projectId) + "/resource-preview",
        {
            method: "POST",
            headers: { "Content-Type": "application/json" },
            body: JSON.stringify({ scheduled: false, steps: [step] }),
        },
    );
}

function workflowPath(projectId: string) {
    return (
        "/api/admin/upstream/projects/" +
        encodeURIComponent(projectId) +
        "/workflow"
    );
}

const libraryPath = "/api/admin/upstream/workflow-node-types";

export function listWorkflowNodeTemplates() {
    return request<WorkflowNodeTemplate[]>(libraryPath);
}

export function saveWorkflowNodeTemplate(template: WorkflowNodeTemplate) {
    return request<WorkflowNodeTemplate>(
        template.id
            ? libraryPath + "/" + encodeURIComponent(template.id)
            : libraryPath,
        {
            method: template.id ? "PUT" : "POST",
            headers: { "Content-Type": "application/json" },
            body: JSON.stringify(template),
        },
    );
}

export function deleteWorkflowNodeTemplate(id: string) {
    return request<void>(libraryPath + "/" + encodeURIComponent(id), {
        method: "DELETE",
    });
}

export interface DiscoveryReceipt {
    id?: string;
    state: "IDLE" | "PENDING" | "READY" | "FAILED";
    commitSha?: string;
    message?: string;
    mode?: string;
    submittedAt: number;
}

export function workflowDiscovery(projectId: string, mode?: string) {
    return request<DiscoveryReceipt>(
        workflowPath(projectId) +
            "/discovery" +
            (mode ? "?" + new URLSearchParams({ mode }) : ""),
        mode ? { method: "POST" } : undefined,
    );
}

export function readWorkflow(projectId: string) {
    return request<WorkflowConfiguration>(workflowPath(projectId));
}

export function readWorkflowTemplate(projectId: string) {
    return request<WorkflowConfiguration>(
        workflowPath(projectId) + "/template",
    );
}

export interface ReleaseSetup {
    packageId: string;
    ref: string;
    assetName: string;
    digest: string;
    pattern: string;
}

type WorkflowSetup = {
    approvalMode?: "MANUAL" | "AUTO";
    target?: InventoryProfile;
    commitSha: string;
    startNow: boolean;
    expectedRevision?: string;
    minute?: number;
} & (
    | { recipe: PipelineDraft; fallback: PipelineDraft | null; release?: never }
    | { release: ReleaseSetup; recipe?: never; fallback?: never }
    | {
          reuse: { grantId: string; packageInfo: string };
          recipe?: never;
          fallback?: never;
          release?: never;
      }
);

export function initializeWorkflow(projectId: string, setup: WorkflowSetup) {
    return request<WorkflowConfiguration>(
        workflowPath(projectId) + "/initialize",
        {
            method: "POST",
            headers: {
                "Content-Type": "application/json",
                Prefer: "respond-async",
            },
            body: JSON.stringify(setup),
        },
    );
}

export interface AdaptationScope {
    stepId: string;
    revision: string;
    strategy:
        | "FIXED"
        | "AUTO_VERIFY"
        | "UNAVAILABLE"
        | "MATRIX"
        | "UNBOUND"
        | "CONTAINER"
        | "TOOLCHAIN";
    packages: string[];
}

export function previewAdaptation(
    projectId: string,
    draft: WorkflowConfiguration,
) {
    return request<AdaptationScope[]>(
        workflowPath(projectId) + "/adaptation-preview",
        {
            method: "POST",
            headers: { "Content-Type": "application/json" },
            body: JSON.stringify(draft),
        },
    );
}

export function saveWorkflow(
    projectId: string,
    workflow: WorkflowConfiguration,
) {
    return request<WorkflowConfiguration>(workflowPath(projectId), {
        method: "PUT",
        headers: { "Content-Type": "application/json" },
        body: JSON.stringify(workflow),
    });
}

export interface PlatformScheduleStatus {
    enabled: boolean;
    cron: string | null;
    zone: string;
    nextCheckAt: number | null;
}

export function platformScheduleStatus(signal?: AbortSignal) {
    return request<PlatformScheduleStatus>(
        "/api/admin/upstream/projects/schedule-status",
        { signal },
    );
}

export function previewSchedule(
    calendar: WorkflowCalendar,
    signal?: AbortSignal,
) {
    return request<number[]>("/api/admin/upstream/projects/schedule-preview", {
        method: "POST",
        headers: { "Content-Type": "application/json" },
        body: JSON.stringify(calendar),
        signal,
    });
}

export interface WorkflowScheduleCheck {
    projectId: string;
    projectName: string;
    retryAt?: number | null;
    retryAttempt?: number | null;
    retryOutcome?: WorkflowScheduleCheck["outcome"] | "RETRYING" | null;
    id: string;
    entryName?: string | null;
    scheduledAt?: number | null;
    checkedAt: number;
    outcome: "CHECKING" | "STARTED" | "SKIPPED" | "FAILED" | "LEGACY";
    detail?: string | null;
    ref?: string | null;
    runId?: string | null;
    runState?: WorkflowRun["state"] | null;
    retryable?: boolean;
}

export function listMonitoredChecks(
    page: number,
    filters: Record<string, string>,
) {
    return requestPage<WorkflowScheduleCheck>(
        "/api/admin/workflow-runs/checks",
        page,
        filters,
    );
}

export function listWorkflowScheduleChecks(
    project: string,
    page: number,
    filters: Record<string, string>,
) {
    return requestPage<WorkflowScheduleCheck>(
        workflowPath(project) + "/schedule-history",
        page,
        filters,
    );
}

export function retryWorkflowScheduleCheck(project: string, check: string) {
    return request<void>(
        workflowPath(project) +
            "/schedule-history/" +
            encodeURIComponent(check) +
            "/retry",
        { method: "POST" },
    );
}

export interface PendingApproval {
    projectId: string;
    projectName: string;
    runId: string;
    nodeId: string;
    nodeName: string;
    ref?: string | null;
    approver?: string | null;
    waitingSince?: number | null;
}

export interface MonitoredWorkflowRun {
    projectId: string;
    projectName: string;
    run: WorkflowRunSummary;
    approvals: PendingApproval[];
}

export interface MonitorGroup {
    day: string;
    result: string;
    reason?: string | null;
    amount: number;
    timed: number;
    executionMs: number;
}

interface MonitorSummary {
    metrics?: MonitorGroup[];
    cache?: { builds: number; total: number; hits: number };
}

export function listMonitoredWorkflowRuns(
    page: number,
    filters: Record<string, string>,
) {
    return requestPage<MonitoredWorkflowRun, MonitorSummary>(
        "/api/admin/workflow-runs",
        page,
        filters,
    );
}

export function listAssignedWorkflowApprovals(
    page: number,
    filters: Record<string, string>,
) {
    return requestPage<PendingApproval>(
        "/api/account/workflow-approvals",
        page,
        filters,
    );
}

export function retryWorkflowNotification(
    project: string,
    run: string,
    id: string,
    recipient: string,
) {
    return request<void>(
        workflowPath(project) +
            "/runs/" +
            encodeURIComponent(run) +
            "/notifications/" +
            encodeURIComponent(id) +
            "/retry",
        {
            method: "POST",
            headers: { "Content-Type": "application/json" },
            body: JSON.stringify({ recipient }),
        },
    );
}

export type WorkflowRunSummary = Omit<
    WorkflowRun,
    "steps" | "nodes" | "nextStep"
> & {
    completedAt?: number | null;
    trigger?: "CRON" | "MANUAL" | "WEBHOOK" | null;
    triggerReason?: string | null;
    commitSha?: string | null;
    previousCommitSha?: string | null;
    spkVersion?: string | null;
};

export function listWorkflowRunPage(
    projectId: string,
    page: number,
    filters: Record<string, string>,
) {
    return requestPage<WorkflowRunSummary>(
        workflowPath(projectId) + "/runs/page",
        page,
        filters,
    );
}

export function deleteWorkflowConfiguration(projectId: string) {
    return request<void>(workflowPath(projectId), { method: "DELETE" });
}

export interface WorkflowLogMatch {
    id: string;
    source: "WORKFLOW" | "BUILD";
    projectName: string | null;
    projectId: string | null;
    runId: string | null;
    nodeId: string | null;
    buildId: string | null;
    attemptId: string | null;
    occurredAt: number;
    archiveAvailable: boolean;
    snippet: string;
}

export function searchWorkflowLogs(
    page: number,
    filters: Record<string, string>,
) {
    return requestPage<WorkflowLogMatch>(
        "/api/admin/workflow-logs",
        page,
        filters,
    );
}

export function cancelWorkflowRun(projectId: string, runId: string) {
    return request<WorkflowRun>(
        workflowPath(projectId) +
            "/runs/" +
            encodeURIComponent(runId) +
            "/cancel",
        { method: "POST" },
    );
}

export function deleteWorkflowRun(projectId: string, runId: string) {
    return request<void>(
        workflowPath(projectId) + "/runs/" + encodeURIComponent(runId),
        { method: "DELETE" },
    );
}

export function startWorkflow(projectId: string, entryId?: string) {
    const query = entryId ? "?entryId=" + encodeURIComponent(entryId) : "";
    return request<WorkflowRun>(workflowPath(projectId) + "/runs" + query, {
        method: "POST",
    });
}

export function createProjectVerification(repository: string) {
    return request<{ projectId: string; run: WorkflowRun }>(
        "/api/admin/upstream/projects/auto-verify",
        {
            method: "POST",
            headers: { "Content-Type": "application/json" },
            body: JSON.stringify({ repository }),
        },
    );
}

export function startAutoVerification(projectId: string) {
    return request<WorkflowRun>(workflowPath(projectId) + "/auto-verify", {
        method: "POST",
    });
}

export function startWorkflowWithApplication(
    projectId: string,
    file: File,
    version: string,
    sha256: string,
) {
    const query = new URLSearchParams({ version });
    const headers = new Headers({ "Content-Type": "application/gzip" });
    if (sha256) headers.set("X-Dependency-SHA256", sha256);
    return request<WorkflowRun>(
        workflowPath(projectId) + "/runs/application?" + query,
        { method: "POST", headers, body: file },
    );
}

export function readWorkflowRun(projectId: string, id: string) {
    return request<WorkflowRun>(
        workflowPath(projectId) + "/runs/" + encodeURIComponent(id),
    );
}

export function workflowOutputs(
    step: WorkflowStep,
    contract?: WorkflowNodePorts,
): WorkflowValuePort[] {
    if (step.kind === "SCRIPT") return step.values?.outputs ?? [];
    if (step.outputPorts) return step.outputPorts;
    if (contract) return contract.outputs;
    if (step.kind === "HTTP" || step.kind === "NOTIFY") {
        return [
            { name: "status", type: "NUMBER" },
            { name: "body", type: "JSON" },
        ];
    }
    if (step.kind === "GATE") {
        return [
            { name: "approved", type: "BOOLEAN" },
            { name: "note", type: "STRING" },
        ];
    }
    if (step.kind === "CALL") return [{ name: "result", type: "JSON" }];
    if (step.kind === "FOR_EACH" || step.kind === "REPEAT") {
        return [{ name: "results", type: "JSON" }];
    }
    return step.values?.outputs ?? [];
}

export interface WorkflowChildRun {
    id: string;
    index: number;
    state: WorkflowRun["state"];
}

export function listWorkflowChildRuns(
    projectId: string,
    runId: string,
    nodeId: string,
) {
    return request<WorkflowChildRun[]>(
        workflowPath(projectId) +
            "/runs/" +
            encodeURIComponent(runId) +
            "/nodes/" +
            encodeURIComponent(nodeId) +
            "/children",
    );
}

export function listWorkflowConnections() {
    return request<WorkflowConnection[]>(
        "/api/admin/workflow-http/connections",
    );
}

export function decideWorkflowNode(
    projectId: string,
    runId: string,
    nodeId: string,
    approved: boolean,
    note: string,
) {
    return request<WorkflowRun>(
        workflowPath(projectId) +
            "/runs/" +
            encodeURIComponent(runId) +
            "/nodes/" +
            encodeURIComponent(nodeId) +
            "/decision",
        {
            method: "POST",
            headers: { "Content-Type": "application/json" },
            body: JSON.stringify({ approved, note }),
        },
    );
}

export function retryWorkflow(projectId: string, id: string, nodeId: string) {
    return request<WorkflowRun>(
        workflowPath(projectId) +
            "/runs/" +
            encodeURIComponent(id) +
            "/retry?nodeId=" +
            encodeURIComponent(nodeId),
        { method: "POST" },
    );
}

export interface WorkflowWebhook {
    enabled: boolean;
    token: string | null;
}

export function getWorkflowWebhook(projectId: string) {
    return request<WorkflowWebhook>(workflowPath(projectId) + "/webhook");
}

export function changeWorkflowWebhook(projectId: string, enabled: boolean) {
    return request<WorkflowWebhook>(workflowPath(projectId) + "/webhook", {
        method: enabled ? "POST" : "DELETE",
    });
}

export function createIndependentWorkflow(name: string, parentId?: string) {
    return request<BuildProject>("/api/admin/upstream/projects", {
        method: "POST",
        headers: { "Content-Type": "application/json" },
        body: JSON.stringify({
            name,
            parentId,
            source: "WORKSPACE",
            repository: "",
            refName: "",
            fallbackBranch: "",
        }),
    });
}
