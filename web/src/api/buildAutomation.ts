import { request } from "./request";
import type { PublicationTarget } from "./deviceAcceptance";

export interface BuildAutomation {
    enabled: boolean;
    pipelineRevisionId: string | null;
    versionBase: string | null;
    nextRevision: number;
    publishFirmware: string | null;
    publishTarget: PublicationTarget | null;
    buildFirstCandidate: boolean;
    keepLatestQueued: boolean;
}

function automationPath(project: string) {
    return (
        "/api/admin/builds/projects/" +
        encodeURIComponent(project) +
        "/automation"
    );
}

export function readBuildAutomation(project: string) {
    return request<BuildAutomation>(automationPath(project));
}

export function saveBuildAutomation(
    project: string,
    settings: BuildAutomation & { redistributionConfirmed: boolean },
) {
    return request<BuildAutomation>(automationPath(project), {
        method: "PUT",
        headers: { "Content-Type": "application/json" },
        body: JSON.stringify(settings),
    });
}
