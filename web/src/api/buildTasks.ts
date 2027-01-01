import { combineSourceFailures } from "../utils/buildLog";
import { request } from "./request";

export type BuildState =
    | "QUEUED"
    | "RUNNING"
    | "CANCELLING"
    | "SUCCEEDED"
    | "FAILED"
    | "TIMED_OUT"
    | "CANCELLED"
    | "OUTPUT_DELETED";

export interface BuildTask {
    id: string;
    projectId: string;
    repository: string;
    source: string;
    refName: string;
    commitSha: string;
    image: string;
    actualImageId?: string | null;
    targetPlatform?: string;
    actualImagePlatform?: string | null;
    state: BuildState;
    queuedAt: string;
    heartbeatAt?: number | null;
    artifactId: string | null;
    artifactVersion: string | null;
    recipeSha256: string | null;
    failureStage: string | null;
    pipelineRevisionId: string | null;
    scriptRepairable?: boolean;
    replay?: boolean;
    packageVersion: string | null;
    applicationVersion?: string | null;
    spkRevision?: string | null;
}

interface ProjectTestResult {
    status:
        | "NOT_CONFIGURED"
        | "UNCONFIRMED"
        | "PENDING"
        | "RUNNING"
        | "PASSED"
        | "FAILED"
        | "SKIPPED";
    label: string;
    passed: number;
}

export interface BuildProgress {
    failureReason?: string | null;
    recovery?: {
        message: string;
        used: number | null;
        limit: number | null;
        earliestAt: number | null;
    } | null;
    projectTests?: {
        stages: string[];
        currentAttemptId: string | null;
        current: ProjectTestResult;
        attempts: Record<string, ProjectTestResult>;
    };
    task: BuildTask;
    phase: string | null;
    phaseName: string | null;
    logTail?: string | null;
    claim?: {
        claimedAt: number;
        queueMillis: number;
        workerName?: string;
        policyRevision?: number;
        buildSeconds?: number;
        hardUntil?: number;
        gitPolicy?: string;
    } | null;
}

export interface BuildProject {
    parentId?: string | null;
    parentName?: string | null;
    id: string;
    name: string;
    repository?: string;
    source?: string;
    credentialId?: string | null;
    githubCredentialId?: string | null;
    releaseAssetSuffix?: string | null;
}

export interface ProjectPackageMetadata {
    developer: string;
    developerUrl: string;
    publisher: string;
    iconPath: string;
    iconUpload: string;
}

export interface UpstreamProject extends BuildProject {
    repository: string;
    source: string;
    refName: string;
    fallbackBranch: string;
    credentialId: string | null;
    githubCredentialId?: string | null;
    deploymentPolicy?: string;
    includePrereleases?: boolean;
    releaseTagPrefix?: string;
    packageMetadata?: ProjectPackageMetadata;
}

export interface BuildHistory {
    items: BuildTask[];
    stateCounts: { state: BuildState; count: number }[];
    projects: BuildProject[];
    total: number;
    page: number;
    pageSize: number;
}

export type PipelineTemplate = "maven" | "npm" | "pnpm" | "python" | "compose";
export type StepExecutor =
    | PipelineTemplate
    | "shell"
    | "python-script"
    | "test-shell"
    | "buildkit-shell";

export const stageLimits = [
    ["timeoutSeconds", "时限（秒）", 1, 3600],
    ["cpuPercent", "CPU（单核 %）", 10, 100],
    ["memoryMiB", "内存（MiB）", 64, 1024],
    ["pids", "进程数", 16, 128],
    ["tmpMiB", "临时空间（MiB）", 8, 256],
    ["fileMiB", "单文件（MiB）", 1, 512],
] as const;
export type StageLimits = Partial<
    Record<(typeof stageLimits)[number][0], number | null>
>;
export interface PipelineStage extends StageLimits {
    executor: StepExecutor;
    stepKey?: string | null;
    inputSteps?: string[];
    name: string;
    image: string;
    workDirectory: string;
    command: string;
    artifactPath: string;
    dependencyArchiveSha256?: string | null;
    dependencyInput?: string | null;
    autoToolchain?: string | null;
    toolchainLock?: string | null;
}

export interface RecipeSuggestion {
    model: string;
    deploymentMode: "NATIVE" | "CONTAINER" | "UNDETERMINED";
    template: PipelineTemplate | null;
    workDirectory: string | null;
    artifactPath: string | null;
    packageInfo: string | null;
    serviceScript: string | null;
    summary: string;
}

export interface RecipeRepair {
    repairId: string;
    suggestion: RecipeSuggestion;
    originalRevisionId: string;
    changedFields: string[];
    remaining: number;
}

export interface RecipeCall {
    id: string;
    commitSha: string;
    provider: string;
    model: string;
    startedAt: number;
    elapsedMillis: number;
    status: "RUNNING" | "SUCCEEDED" | "FAILED";
    errorCode: string | null;
    promptTokens: number | null;
    completionTokens: number | null;
    estimatedCost?: { currency: string; amount: string } | null;
}

export interface RecipePolicy {
    providers: string[];
    dailyCalls: number;
    maxOutputTokens: number;
}

export interface ScriptBackup {
    archive?: string;
    pointer?: string;
    pointerField?: string;
    parent?: string;
    requiredEntries: string[];
    optionalEntries?: string[];
}

export interface LifecycleRules {
    minimumFreeMiB?: number;
    minimumVersion?: string;
    persistentPaths?: string[];
    protectUninstall?: boolean;
    verifyStart?: boolean;
    verifyStop?: boolean;
    allowRestore?: boolean;
    restoreOnStartFailure?: boolean;
}

export interface DatabaseCheck {
    table: string;
    minimumRows?: number;
    keyColumn?: string;
    keyValue?: number;
    valueColumn?: string;
}

export interface DatabasePolicy {
    engine: "SQLITE" | "POSTGRESQL" | "MYSQL";
    file?: string;
    name?: string;
    profile?: string;
    restoreProfile?: string;
    checks: DatabaseCheck[];
}

export interface UpgradeRules {
    optionalPaths?: string[];
    checkPorts?: number[];
    conflictPackages?: string[];
    migrationMarker?: string;
    usePackagePort?: boolean;
    healthStatuses?: string;
    versionField?: string;
    versionMode?: "APPLICATION" | "PACKAGE";
    attempts?: number;
    scriptBackup?: ScriptBackup;
    lifecycle?: LifecycleRules;
    database?: DatabasePolicy;
}

export interface UpgradePolicy {
    paths: string[];
    rules?: UpgradeRules;
    healthPort?: number | null;
    healthPath?: string | null;
}

export interface PipelineDraft {
    upgradePolicy?: UpgradePolicy | null;
    packageStep?: string | null;
    template?: "package" | "application";
    payloadIconPath?: string | null;
    packageIcon?:
        | { mode: "PROJECT" | "ARCHIVE" }
        | { mode: "UPLOAD"; upload: string }
        | { mode: "KEEP"; revisionId: string };
    packageInfo: string;
    serviceScript: string;
    preUpgrade?: string | null;
    postUpgrade?: string | null;
    cleanupAfterUpgrade?: boolean | null;
    stages: PipelineStage[];
}

export interface PipelineRevision extends Omit<
    PipelineDraft,
    "packageStep" | "template" | "packageIcon"
> {
    packageStep?: string | null;
    template: StepExecutor | "package";
    image: string;
    workDirectory: string;
    artifactPath: string;
    id: string;
    approvedBy: string | null;
    schemaVersion: number;
    packageIconSource?: string | null;
    packageInfoSource?: string | null;
}

export type RecipeConfiguration = Pick<
    PipelineRevision,
    | "template"
    | "image"
    | "workDirectory"
    | "artifactPath"
    | "packageStep"
    | "payloadIconPath"
    | "stages"
>;

export interface BuildRecipeVersion {
    recipeKey: string;
    version: number;
    revisionId: string;
    publishedBy: string;
    publishedAt: number;
}

export interface ReleaseAsset {
    name: string;
    size: number;
    digest: string | null;
    downloadUrl: string;
}

export interface BuildCandidate {
    commitSha: string | null;
    source: string;
    ref: string | null;
    assets: ReleaseAsset[];
    change: string | null;
    checkedAt: string | null;
}

const buildsPath = "/api/admin/builds";
const projectsPath = "/api/admin/upstream/projects";

export function recipePolicy(project: string, settings?: RecipePolicy) {
    return request<RecipePolicy>(
        projectsPath + "/" + encodeURIComponent(project) + "/recipe-policy",
        settings && {
            method: "PUT",
            headers: { "Content-Type": "application/json" },
            body: JSON.stringify(settings),
        },
    );
}

export function listRecipeCalls(project: string) {
    return request<RecipeCall[]>(
        projectsPath + "/" + encodeURIComponent(project) + "/recipe-calls",
    );
}

export function suggestRecipe(
    project: string,
    commitSha: string,
    provider: string | null,
    notes: string,
) {
    return request<RecipeSuggestion>(
        projectsPath + "/" + encodeURIComponent(project) + "/recipe-suggestion",
        {
            method: "POST",
            headers: { "Content-Type": "application/json" },
            body: JSON.stringify({ commitSha, provider, notes }),
        },
    );
}

export function repairRecipe(
    project: string,
    taskId: string,
    commitSha: string,
    provider: string | null,
    excerpt: string,
) {
    return request<RecipeRepair>(
        projectsPath + "/" + encodeURIComponent(project) + "/recipe-repair",
        {
            method: "POST",
            headers: { "Content-Type": "application/json" },
            body: JSON.stringify({ taskId, commitSha, provider, excerpt }),
        },
    );
}

export interface RecipeRepairRecord {
    id: string;
    reusedFrom?: string | null;
    originalRevisionId: string;
    startedAt: number;
    status: "RUNNING" | "FAILED" | "NO_CHANGES" | "SUGGESTED" | "REDACTED";
    replayId: string | null;
    revisionId: string | null;
    replayState: BuildState | "DELETED" | null;
    failureStage: string | null;
    digest: string | null;
    requestedBy: string | null;
    approvedBy: string | null;
    gitBinding: "NONE" | "ACTIVE" | "STALE";
    changes: Record<string, { before: string | null; after: string }>;
}

export interface ReusableRepair {
    id: string;
    failedTask: string;
    replayId: string;
    originalRevisionId: string;
    stage: string;
    commitSha: string;
    image: string;
    platform: string;
    approvedBy: string;
    digest: string;
    changes: RecipeRepairRecord["changes"];
}

export function matchingRepairs(project: string, taskId: string) {
    return request<ReusableRepair[]>(
        projectsPath +
            "/" +
            encodeURIComponent(project) +
            "/recipe-repairs/" +
            encodeURIComponent(taskId) +
            "/candidates",
    );
}

export function reuseRepair(project: string, taskId: string, source: string) {
    return request<RecipeRepairRecord[]>(
        projectsPath +
            "/" +
            encodeURIComponent(project) +
            "/recipe-repairs/" +
            encodeURIComponent(taskId) +
            "/" +
            encodeURIComponent(source) +
            "/reuse",
        { method: "POST" },
    );
}

export function replayRecipe(
    project: string,
    taskId: string,
    repairId: string,
) {
    return request<RecipeRepairRecord[]>(
        projectsPath +
            "/" +
            encodeURIComponent(project) +
            "/recipe-repairs/" +
            encodeURIComponent(taskId) +
            "/" +
            encodeURIComponent(repairId) +
            "/replay",
        { method: "POST" },
    );
}

export function approveScriptRepair(
    project: string,
    taskId: string,
    repairId: string,
) {
    return request<void>(
        projectsPath +
            "/" +
            encodeURIComponent(project) +
            "/recipe-repairs/" +
            encodeURIComponent(taskId) +
            "/" +
            encodeURIComponent(repairId) +
            "/approve-script",
        { method: "POST" },
    );
}

export function listRecipeRepairs(project: string, taskId: string) {
    return request<RecipeRepairRecord[]>(
        projectsPath +
            "/" +
            encodeURIComponent(project) +
            "/recipe-repairs/" +
            encodeURIComponent(taskId),
    );
}

export function listBuildTasks() {
    return request<BuildTask[]>(buildsPath);
}

export function listBuildHistory(
    projectId: string,
    state: BuildState | "",
    page: number,
) {
    const query = new URLSearchParams({ page: String(page) });
    if (projectId) query.set("projectId", projectId);
    if (state) query.set("state", state);
    return request<BuildHistory>(buildsPath + "/history?" + query);
}

export function listArtifactBuilds(artifactId: string) {
    return request<BuildTask[]>(
        buildsPath + "/artifacts/" + encodeURIComponent(artifactId),
    );
}

export function listBuildProjects() {
    return request<BuildProject[]>(projectsPath);
}

export function deleteBuildProject(id: string, purgeHistory = false) {
    const url = projectsPath + "/" + encodeURIComponent(id);
    return request<void>(url + (purgeHistory ? "?purgeHistory=true" : ""), {
        method: "DELETE",
    });
}

export function deleteBuildTask(id: string) {
    return request<void>(buildsPath + "/" + encodeURIComponent(id), {
        method: "DELETE",
    });
}

/** 固定提交放在查询参数中。请求体只允许可选的 Compose 参数数组。 */
export async function analyzeCommit<T extends { commitSha: string }>(
    id: string,
    commit: string,
    parameters?: string[],
    stored = false,
) {
    const endpoint =
        projectsPath +
        "/" +
        encodeURIComponent(id) +
        "/analysis?" +
        new URLSearchParams({ commitSha: commit });
    if (stored && !parameters?.length) {
        const saved = await request<{ analysis?: T; errorCode?: string }>(
            endpoint,
        );
        if (saved?.analysis?.commitSha === commit && !saved.errorCode)
            return saved.analysis;
        throw new Error("后台分析已失效，请重新分析当前提交。");
    }
    const layout = await request<T>(endpoint, {
        method: "POST",
        ...(parameters?.length
            ? {
                  headers: { "Content-Type": "application/json" },
                  body: JSON.stringify(parameters),
              }
            : {}),
    });
    if (!layout || layout.commitSha !== commit)
        throw new Error("固定提交已变化，请重新获取候选。");
    return layout;
}

export function latestBuildCandidate(id: string, refresh = false) {
    return request<BuildCandidate>(
        projectsPath + "/" + encodeURIComponent(id) + "/candidate",
        refresh ? { method: "POST" } : undefined,
    );
}

export function enqueueBuild(
    projectId: string,
    commitSha: string,
    image: string,
    pipelineRevisionId?: string,
    packageVersion?: string,
    applicationVersion?: string,
) {
    return request<BuildTask>(buildsPath, {
        method: "POST",
        headers: { "Content-Type": "application/json" },
        body: JSON.stringify({
            projectId,
            commitSha,
            image,
            pipelineRevisionId,
            packageVersion,
            applicationVersion,
        }),
    });
}

export function updateBuildTask(id: string, operation: "cancel" | "retry") {
    return request<BuildTask>(
        buildsPath + "/" + encodeURIComponent(id) + "/" + operation,
        {
            method: "POST",
        },
    );
}

export interface InfoParameter {
    key: string;
    label: string;
    description: string;
    example: string;
    category: string;
}

export function listInfoParameters() {
    return request<InfoParameter[]>(buildsPath + "/info-parameters");
}

function pipelinePath(projectId: string) {
    return (
        buildsPath + "/projects/" + encodeURIComponent(projectId) + "/pipelines"
    );
}

type VerificationRecipe = {
    id: string;
    template: "auto-verify";
};

export function listProjectRecipes(projectId: string) {
    return request<(PipelineRevision | VerificationRecipe)[]>(
        pipelinePath(projectId),
    );
}

// 仅验证配方由平台生成，不能用作单次构建、备用修订或可编辑模板。
export async function listPipelines(projectId: string) {
    const recipes = await listProjectRecipes(projectId);
    return recipes?.filter((item) => item.template !== "auto-verify") ?? null;
}

export function listBuildRecipes() {
    return request<BuildRecipeVersion[]>(buildsPath + "/recipes");
}

export function publishBuildRecipe(
    recipeKey: string,
    projectId: string,
    revisionId: string,
) {
    return request<BuildRecipeVersion>(buildsPath + "/recipes", {
        method: "POST",
        headers: { "Content-Type": "application/json" },
        body: JSON.stringify({ recipeKey, projectId, revisionId }),
    });
}

export function loadBuildRecipe(recipeKey: string, version: number) {
    return request<RecipeConfiguration>(
        buildsPath +
            "/recipes/" +
            encodeURIComponent(recipeKey) +
            "/" +
            version,
    );
}

export function createPipeline(projectId: string, draft: PipelineDraft) {
    return request<PipelineRevision>(pipelinePath(projectId), {
        method: "POST",
        headers: { "Content-Type": "application/json" },
        body: JSON.stringify(draft),
    });
}

export function approvePipeline(projectId: string, revisionId: string) {
    return request<PipelineRevision>(
        pipelinePath(projectId) +
            "/" +
            encodeURIComponent(revisionId) +
            "/approve",
        { method: "POST" },
    );
}

export interface BuildAttemptPhase {
    attemptId: string;
    position: number;
    stage: string;
    elapsedMillis: number;
    finishedAt: string;
    name?: string | null;
    executor?: StepExecutor | null;
    state?: "SUCCEEDED" | "FAILED" | null;
    durationMillis?: number | null;
    queueMillis?: number | null;
}

export async function listBuildPhases(id: string) {
    const phases = await request<BuildAttemptPhase[]>(
        "/api/admin/builds/" + encodeURIComponent(id) + "/phases",
    );
    return phases && combineSourceFailures(phases);
}

export function getBuildProgress(id: string) {
    return request<BuildProgress>(
        buildsPath + "/" + encodeURIComponent(id) + "/progress",
    );
}

export interface BuildAttemptLog {
    attemptId: string;
    output: string;
    phaseOutputs?: Record<string, string>;
    phaseImages?: Record<
        string,
        { actualImageId: string; actualImagePlatform: string }
    >;
    archiveAvailable?: boolean;
}

export function listBuildLogs(id: string) {
    return request<BuildAttemptLog[]>(
        buildsPath + "/" + encodeURIComponent(id) + "/logs",
    );
}

export function buildLogArchiveUrl(id: string, attemptId: string) {
    return (
        buildsPath +
        "/" +
        encodeURIComponent(id) +
        "/logs/" +
        encodeURIComponent(attemptId) +
        "/download"
    );
}

export async function readBuildLogArchive(
    id: string,
    attemptId: string,
    signal: AbortSignal,
) {
    const response = await fetch(buildLogArchiveUrl(id, attemptId), { signal });
    if (!response.ok || !response.body)
        throw new Error("无法读取已归档的构建日志。");
    if (typeof DecompressionStream === "undefined")
        throw new Error("此浏览器无法展开 gzip，可下载日志查看。");
    return await new Response(
        response.body.pipeThrough(new DecompressionStream("gzip")),
    ).text();
}

export function watchBuildOutput(
    id: string,
    receive: (update: {
        phase: string | null;
        text: string;
        append: boolean;
        done: boolean;
    }) => void,
    disconnected: () => void,
) {
    const source = new EventSource(
        buildsPath + "/" + encodeURIComponent(id) + "/events",
    );
    source.onmessage = ({ data }) => {
        try {
            receive(JSON.parse(data));
        } catch {
            source.close();
            disconnected();
        }
    };
    source.onerror = () => {
        source.close();
        disconnected();
    };
    return () => source.close();
}
