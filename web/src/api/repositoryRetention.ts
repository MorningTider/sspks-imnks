import { request } from "./request";

const path = "/api/admin/repository/retention";

export interface RetentionPolicy {
    enabled: boolean;
    keepHistory: number;
    minimumAgeDays: number;
    dailyTime: string;
}

export interface RetentionStatus extends RetentionPolicy {
    packageId: string;
    zone: string;
    lastRunAt: string | null;
    lastDeleted: number;
    lastFailed: number;
}

export interface RetentionPreview {
    packageId: string;
    count: number;
    sizeBytes: number;
    items: {
        id: string;
        packageId: string;
        displayName: string;
        version: string;
        arch: string;
        sizeBytes: number;
        publishedAt: string;
    }[];
}

function policyPath(packageId: string, action = "") {
    return path + action + "?packageId=" + encodeURIComponent(packageId);
}

export function getRetentionPolicy(packageId: string) {
    return request<RetentionStatus>(policyPath(packageId));
}

function policyRequest(method: "PUT" | "POST", policy: RetentionPolicy) {
    return {
        method,
        headers: { "Content-Type": "application/json" },
        body: JSON.stringify(policy),
    };
}

export function previewRetention(packageId: string, policy: RetentionPolicy) {
    return request<RetentionPreview>(
        policyPath(packageId, "/preview"),
        policyRequest("POST", policy),
    );
}

export function saveRetentionPolicy(
    packageId: string,
    policy: RetentionPolicy,
) {
    return request<RetentionStatus>(
        policyPath(packageId),
        policyRequest("PUT", policy),
    );
}
