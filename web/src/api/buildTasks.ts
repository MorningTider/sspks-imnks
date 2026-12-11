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
    actualImagePlatform?: string | null;
    state: BuildState;
    queuedAt: string;
    heartbeatAt?: number | null;
    artifactId: string | null;
    artifactVersion: string | null;
    recipeSha256: string | null;
    failureStage: string | null;
    pipelineRevisionId: string | null;
    packageVersion: string | null;
    applicationVersion?: string | null;
    spkRevision?: string | null;
}

export interface BuildProgress {
    task: BuildTask;
    phase: string | null;
    phaseName: string | null;
    logTail?: string | null;
    claim?: { claimedAt: number; queueMillis: number } | null;
}

export interface BuildProject {
    id: string;
    name: string;
    repository?: string;
    source?: string;
    releaseAssetSuffix?: string | null;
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

export interface PipelineStage {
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

export interface PipelineDraft {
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

interface Candidate {
    commitSha: string | null;
    source: string;
    ref: string | null;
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
    originalRevisionId: string;
    startedAt: number;
    status: "RUNNING" | "FAILED" | "NO_CHANGES" | "SUGGESTED";
    changes: Record<string, { before: string | null; after: string }>;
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

export function latestBuildCandidate(id: string, refresh = false) {
    return request<Candidate>(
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

function pipelinePath(projectId: string) {
    return (
        buildsPath + "/projects/" + encodeURIComponent(projectId) + "/pipelines"
    );
}

export function listPipelines(projectId: string) {
    return request<PipelineRevision[]>(pipelinePath(projectId));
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

export function listBuildPhases(id: string) {
    return request<BuildAttemptPhase[]>(
        "/api/admin/builds/" + encodeURIComponent(id) + "/phases",
    );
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
