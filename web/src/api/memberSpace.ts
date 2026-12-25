import { request } from "./request";
import type { Device, DevicePackage } from "./devices";
import type { LibraryFile } from "./workflowLibrary";
import type { WorkflowRun } from "./upstreamWorkflow";

export type MemberRole = "DEVELOPER" | "REVIEWER" | "VIEWER";
export interface AccessProject {
    projectId: string;
    name: string;
    revision: string | null;
    managed: boolean;
}
export interface AccessDevice {
    deviceId: string;
    name: string;
    environment: Device["environment"];
    terminalEligible: boolean;
}
export interface Member {
    projectId: string;
    username: string;
    role: MemberRole;
}
export interface DeviceGrant {
    deviceId: string;
    username: string;
    view: boolean;
    terminal: boolean;
}
export interface AccessOverview {
    accounts: string[];
    projects: AccessProject[];
    devices: AccessDevice[];
    members: Member[];
    grants: DeviceGrant[];
}
export interface SpaceProject {
    projectId: string;
    name: string;
    source: string;
    role: MemberRole | "ADMIN";
    revision: string | null;
}
export interface ProjectDraft {
    id: string;
    projectId: string;
    revision: string | null;
    digest: string;
    creator: string;
    status: "PENDING" | "APPROVED" | "REJECTED";
    createdAt: number;
    reviewer?: string | null;
    reviewedAt?: number | null;
    note?: string | null;
}
export interface ProjectSpace {
    project: SpaceProject;
    runs: {
        id: string;
        revision: string | null;
        state: WorkflowRun["state"];
        createdAt: number;
    }[];
    drafts: ProjectDraft[];
}
export type DraftDocument = LibraryFile & { draft: ProjectDraft };
export type SpaceDevice = Omit<AccessDevice, "terminalEligible"> &
    Omit<DeviceGrant, "username"> & {
        status: Device["status"];
        lastSyncAt: number | null;
        host?: string | null;
        fallbackHost?: string | null;
        username?: string | null;
        port?: number | null;
        fingerprint?: string | null;
        model?: string | null;
        architecture?: string | null;
        dsmVersion?: string | null;
        packages: Omit<DevicePackage, "ports">[] | null;
    };

const access = "/api/admin/member-access";
const projects = "/api/account/project-space";
const devices = "/api/account/device-space";
const projectPath = (id: string) => projects + "/" + encodeURIComponent(id);
function draftPath(projectId: string, draftId: string) {
    return projectPath(projectId) + "/drafts/" + encodeURIComponent(draftId);
}
function update<T>(path: string, method: "PUT" | "POST", data: unknown) {
    return request<T>(path, {
        method,
        cache: "no-store",
        headers: { "Content-Type": "application/json" },
        body: JSON.stringify(data),
    });
}
async function read<T>(path: string) {
    const result = await request<T>(path, { cache: "no-store" });
    if (result === null) throw new Error("未返回授权信息，请刷新后重试。");
    return result;
}

export const memberAccess = () => read<AccessOverview>(access);
export const setMember = (
    id: string,
    username: string,
    role: MemberRole | null,
) =>
    update<void>(access + "/projects/" + encodeURIComponent(id), "PUT", {
        username,
        role,
    });
export function setDeviceGrant(grant: DeviceGrant, confirmTerminal: boolean) {
    const { deviceId, username, view, terminal } = grant;
    return update<void>(
        access + "/devices/" + encodeURIComponent(deviceId),
        "PUT",
        { username, view, terminal, confirmTerminal },
    );
}

export const myDevices = () => read<SpaceDevice[]>(devices);
export const myProjects = () => read<SpaceProject[]>(projects);
export const projectSpace = (id: string) => read<ProjectSpace>(projectPath(id));
export const readDraft = (projectId: string, id: string) =>
    read<DraftDocument>(draftPath(projectId, id));
export function submitDraft(project: SpaceProject, file: LibraryFile) {
    return update<ProjectDraft>(
        projectPath(project.projectId) + "/drafts",
        "POST",
        {
            expectedRevision: project.revision,
            format: file.format,
            content: file.content,
        },
    );
}
export function reviewDraft(
    draft: ProjectDraft,
    approved: boolean,
    note: string,
) {
    return update<ProjectDraft>(
        draftPath(draft.projectId, draft.id) + "/review",
        "POST",
        {
            expectedRevision: draft.revision,
            digest: draft.digest,
            approved,
            note,
        },
    );
}
