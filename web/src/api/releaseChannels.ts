import { request } from "./request";

export type Channel = "DEVELOPMENT" | "TEST" | "STABLE";
export type GuardPolicy = "OFF" | "PAUSE" | "ROLLBACK";
export type Change =
    | "ASSIGN"
    | "PAUSE"
    | "RESUME"
    | "ROLLBACK"
    | "ROTATE"
    | "REVOKE"
    | "BIND"
    | "UNBIND";
export interface ReleaseSelection {
    packageId: string;
    action: Change;
    channel?: Channel;
    artifactId?: string;
    deviceIds: string[];
    groupNames: string[];
    certificateSha256?: string;
    policy?: GuardPolicy;
    failureThreshold?: number;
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
    certificateSha256: string | null;
    policy: GuardPolicy;
    failureThreshold: number;
    lastAction: string | null;
    guard?: {
        feedback: string;
        threshold: number;
        members: number;
        failed: number;
        unknown: number;
    } | null;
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
