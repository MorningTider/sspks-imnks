import { request } from "./request";
import type {
    AcceptanceOverview,
    AcceptancePolicy,
    AcceptanceReport,
    AcceptanceTemplate,
    TemplateSummary,
    TemplateReference,
    TemplateContent,
} from "../types/autoAcceptance";

function endpoint(projectId: string) {
    return (
        "/api/admin/upstream/projects/" +
        encodeURIComponent(projectId) +
        "/auto-acceptance"
    );
}

function json(method: "PUT" | "POST", data: object) {
    return {
        method,
        headers: { "Content-Type": "application/json" },
        body: JSON.stringify(data),
    };
}

export function getAutoAcceptance(projectId: string) {
    return request<AcceptanceOverview>(endpoint(projectId));
}

export function saveAutoAcceptance(
    projectId: string,
    revision: number,
    policy: AcceptancePolicy,
    template?: TemplateReference,
) {
    return request<AcceptanceOverview>(
        endpoint(projectId),
        json("PUT", { revision, policy, template }),
    );
}

export function previewAutoAcceptance(
    projectId: string,
    revision: number,
    artifactId: string,
    policy: AcceptancePolicy,
) {
    return request<AcceptanceReport>(
        endpoint(projectId) + "/preview",
        json("POST", { revision, artifactId, policy }),
    );
}

export function runAutoAcceptance(
    projectId: string,
    revision: number,
    artifactId: string,
) {
    return request<AcceptanceReport>(
        endpoint(projectId) + "/run",
        json("POST", { revision, artifactId }),
    );
}

export function readPolicyRevision(projectId: string, revision: number) {
    return request<AcceptancePolicy>(
        endpoint(projectId) + "/revisions/" + revision,
    );
}

const templates = "/api/admin/verification-templates";
function versionPath(version: TemplateReference) {
    return (
        templates +
        "/" +
        encodeURIComponent(version.id) +
        "/" +
        version.revision
    );
}
export function composeAcceptanceModules(references: TemplateReference[]) {
    return request<AcceptancePolicy>(
        templates + "/compose",
        json("POST", references),
    );
}
export function listAcceptanceTemplates() {
    return request<TemplateSummary[]>(templates);
}
export function readAcceptanceTemplate(version: TemplateReference) {
    return request<AcceptanceTemplate>(versionPath(version));
}
export function saveAcceptanceTemplate(
    content: TemplateContent,
    base?: TemplateReference,
) {
    return request<AcceptanceTemplate>(
        base ? templates + "/" + encodeURIComponent(base.id) : templates,
        json(base ? "PUT" : "POST", {
            name: content.name,
            policy: content.policy,
            revision: base?.revision ?? 0,
        }),
    );
}
export function approveAcceptanceTemplate(version: TemplateReference) {
    return request<AcceptanceTemplate>(
        versionPath(version) + "/approve",
        json("POST", {}),
    );
}
