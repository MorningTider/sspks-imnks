import { request } from "./request";

export type BuildState =
    "QUEUED" | "RUNNING" | "SUCCEEDED" | "FAILED" | "TIMED_OUT" | "CANCELLED";

export interface BuildTask {
    id: string;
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
    recipeSha256: string | null;
    failureStage: string | null;
    pipelineRevisionId: string | null;
    packageVersion: string | null;
}

export interface BuildProject {
    id: string;
    name: string;
}

export interface PipelineDraft {
    template: "maven" | "npm" | "pnpm" | "python";
    image: string;
    workDirectory: string;
    artifactPath: string;
    packageInfo: string;
    serviceScript: string;
    preUpgrade?: string | null;
    postUpgrade?: string | null;
}

export interface PipelineRevision extends PipelineDraft {
    id: string;
    approvedBy: string | null;
}

interface Candidate {
    commitSha: string | null;
}

const buildsPath = "/api/admin/builds";
const projectsPath = "/api/admin/upstream/projects";

export function listBuildTasks() {
    return request<BuildTask[]>(buildsPath);
}

export function listArtifactBuilds(artifactId: string) {
    return request<BuildTask[]>(
        buildsPath + "/artifacts/" + encodeURIComponent(artifactId),
    );
}

export function listBuildProjects() {
    return request<BuildProject[]>(projectsPath);
}

export function latestBuildCandidate(id: string) {
    return request<Candidate>(
        projectsPath + "/" + encodeURIComponent(id) + "/candidate",
    );
}

export function enqueueBuild(
    projectId: string,
    commitSha: string,
    image: string,
    pipelineRevisionId?: string,
    packageVersion?: string,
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
}

export function listBuildPhases(id: string) {
    return request<BuildAttemptPhase[]>(
        "/api/admin/builds/" + encodeURIComponent(id) + "/phases",
    );
}
