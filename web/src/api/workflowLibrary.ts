import { request } from "./request";
import type { WorkflowConfiguration } from "./upstreamWorkflow";

export type LibraryFormat = "JSON" | "YAML";
export type LibraryFile = { format: LibraryFormat; content: string };
export interface LibraryTemplate {
    id: string;
    name: string;
    description: string;
    version: number;
    source: string;
    digest: string;
    creator: string;
    createdAt: number;
}
export interface LibrarySlot {
    key: string;
    kind: string;
    node: string;
    label: string;
}
export interface LibraryDocument extends LibraryFile {
    digest: string;
    source: string;
    slots: LibrarySlot[];
}
export interface LibraryPlan extends LibraryFile {
    projectId: string;
    bindings: Record<string, string>;
    templateId?: string;
    expectedRevision?: string;
}
export interface WorkflowChange {
    path: string;
    kind: "ADD" | "REMOVE" | "CHANGE" | "ADDED" | "REMOVED" | "CHANGED";
}
export interface LibraryPreview {
    valid: boolean;
    revision: string | null;
    digest: string;
    slots: LibrarySlot[];
    missing: string[];
    issues: string[];
    warnings: string[];
    changes: WorkflowChange[];
}
export interface LibraryDraft {
    id: string;
    projectId: string;
    templateId: string | null;
    revision: string | null;
    digest: string;
    creator: string;
    createdAt: number;
}
export interface GitFile {
    sourceProjectId: string;
    commit: string;
    path: string;
}
export interface GitComparison extends GitFile, LibraryFile {
    projectId: string;
    digest: string;
    previousDigest: string | null;
    projectRevision: string | null;
    changeCount: number;
    truncated: boolean;
    changes: WorkflowChange[];
}
export interface GitLink extends GitFile {
    projectId: string;
    draftId: string | null;
    projectRevision: string | null;
    digest: string;
    actor: string;
    linkedAt: number;
}
const library = "/api/admin/workflow-library";
const git = (id: string) => "/api/admin/workflow-git/" + encodeURIComponent(id);
function post<T>(path: string, body: unknown) {
    return request<T>(path, {
        method: "POST",
        headers: { "Content-Type": "application/json" },
        body: JSON.stringify(body),
    });
}
export function listTemplates(keyword: string) {
    return request<LibraryTemplate[]>(
        library + "/templates?" + new URLSearchParams({ keyword }),
    );
}
export function publishTemplate(data: {
    projectId: string;
    name: string;
    description: string;
    previousVersion: number;
    expectedDigest: string;
}) {
    return post<LibraryTemplate>(library + "/templates", data);
}
export function readTemplate(id: string, format: LibraryFormat) {
    return request<LibraryDocument>(
        library + "/templates/" + encodeURIComponent(id) + "?format=" + format,
    );
}
export function exportProject(projectId: string, format: LibraryFormat) {
    return request<LibraryDocument>(
        library + "/export?" + new URLSearchParams({ projectId, format }),
    );
}
export function inspectFile(file: LibraryFile) {
    return post<LibraryDocument>(library + "/inspect", {
        format: file.format,
        content: file.content,
    });
}
export function previewLibraryPlan(plan: LibraryPlan) {
    return post<LibraryPreview>(library + "/preview", plan);
}
export function saveLibraryDraft(plan: LibraryPlan) {
    return post<LibraryDraft>(library + "/drafts", plan);
}
export function listLibraryDrafts(projectId: string) {
    return request<LibraryDraft[]>(
        library + "/drafts?" + new URLSearchParams({ projectId }),
    );
}
export function loadLibraryDraft(id: string) {
    return request<WorkflowConfiguration>(
        library + "/drafts/" + encodeURIComponent(id),
    );
}
export function compareGitFile(projectId: string, source: GitFile) {
    return post<GitComparison>(git(projectId) + "/compare", source);
}
export function linkGitFile(file: GitComparison, draftId?: string) {
    const {
        sourceProjectId,
        commit,
        path,
        digest,
        projectId,
        projectRevision,
    } = file;
    return post<GitLink>(git(projectId) + "/link", {
        sourceProjectId,
        commit,
        path,
        digest,
        ...(draftId ? { draftId } : { expectedRevision: projectRevision }),
    });
}
export function listGitLinks(projectId: string) {
    return request<GitLink[]>(git(projectId) + "/links");
}

export interface GitSync {
    projectId: string;
    repository: string;
    branch: string;
    path: string;
    parent: string;
    revision: string | null;
    remoteDigest: string | null;
    digest: string | null;
    content: string | null;
    state:
        | "EMPTY"
        | "CREATE"
        | "EQUAL"
        | "PULL"
        | "PUSH"
        | "CONFLICT"
        | "REMOVED"
        | "UNLINKED";
    changeCount: number;
    changes: WorkflowChange[];
    ticket: string | null;
}
export function previewGitSync(
    projectId: string,
    branch: string,
    path: string,
) {
    return post<GitSync>(git(projectId) + "/preview", { branch, path });
}
export function pushGitSync(plan: GitSync, confirmWrite: boolean) {
    const { projectId, branch, path, parent, revision, digest, ticket } = plan;
    return post<GitLink>(git(projectId) + "/push", {
        branch,
        path,
        parent,
        expectedRevision: revision,
        digest,
        ticket,
        confirmWrite,
    });
}
