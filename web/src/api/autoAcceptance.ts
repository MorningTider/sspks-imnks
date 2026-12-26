import { request } from "./request";
import type {
    AcceptanceOverview,
    AcceptancePolicy,
    AcceptanceReport,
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
) {
    return request<AcceptanceOverview>(
        endpoint(projectId),
        json("PUT", { revision, policy }),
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
