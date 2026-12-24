import { request } from "./request";

export type Channel = "DEVELOPMENT" | "TEST" | "STABLE";
export type Change =
    "ASSIGN" | "PAUSE" | "RESUME" | "ROLLBACK" | "ROTATE" | "REVOKE";
export interface ReleaseSelection {
    packageId: string;
    action: Change;
    channel?: Channel;
    artifactId?: string;
    deviceIds: string[];
    groupNames: string[];
}
interface Target {
    deviceId: string;
    deviceName: string;
    groupName: string;
}
export interface Subscription extends Target {
    channel: Channel;
    artifactId: string;
    version: string;
    sha256: string;
    paused: boolean;
    previousVersion: string | null;
    updatedAt: number;
    actor: string;
}
export interface ChangeRow extends Target {
    before: Subscription | null;
    after: Subscription | null;
    problem: string | null;
    url: string | null;
}
export interface ReleasePreview {
    fingerprint: string;
    canApply: boolean;
    devices: ChangeRow[];
}

const base = "/api/admin/release-channels";
export const subscriptions = (packageId: string) =>
    request<Subscription[]>(base + "?" + new URLSearchParams({ packageId }));
export const previewRelease = (selection: ReleaseSelection) =>
    request<ReleasePreview>(base + "/preview", {
        method: "POST",
        headers: { "Content-Type": "application/json" },
        body: JSON.stringify(selection),
    });
export const applyRelease = (
    selection: ReleaseSelection,
    fingerprint: string,
) =>
    request<ReleasePreview>(base + "/apply", {
        method: "POST",
        headers: { "Content-Type": "application/json" },
        body: JSON.stringify({ ...selection, fingerprint }),
    });
