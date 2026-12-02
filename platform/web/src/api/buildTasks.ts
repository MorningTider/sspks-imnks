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
    state: BuildState;
    queuedAt: string;
    artifactId: string | null;
    recipeSha256: string | null;
    failureStage: string | null;
}

export interface BuildProject {
    id: string;
    name: string;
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
) {
    return request<BuildTask>(buildsPath, {
        method: "POST",
        headers: { "Content-Type": "application/json" },
        body: JSON.stringify({ projectId, commitSha, image }),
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
