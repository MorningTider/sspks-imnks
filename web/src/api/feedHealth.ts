import { request } from "./request";

export interface FeedHealth {
    revision: string;
    model: string;
    intervalMinutes: number;
    budgetMiB: number;
    running: boolean;
    report: {
        checkedAt: number;
        lastSuccessAt: number | null;
        fetchedAt: number | null;
        elapsedMs: number;
        directory: "LIVE" | "FALLBACK" | "FAILED";
        total: number;
        valid: number;
        candidates: number;
        invalidDigests: number;
        invalidLinks: number;
        duplicates: number;
        duplicateIds: string[];
        sampledId: string | null;
        sample: string;
        failureCount: number;
        failures: { packageId: string; version: string; reason: string }[];
        alert: boolean;
        download: {
            attempted: number;
            verified: number;
            bytes: number;
            processed: number;
            stop: string;
        } | null;
    } | null;
}

function path(id: string) {
    return "/api/admin/sources/feeds/" + encodeURIComponent(id) + "/health";
}

export function getFeedHealth(id: string) {
    return request<FeedHealth>(path(id));
}

export function saveFeedHealth(
    id: string,
    revision: string,
    model: string,
    intervalMinutes: number,
    budgetMiB: number,
) {
    return request<FeedHealth>(path(id), {
        method: "PUT",
        body: new URLSearchParams({
            revision,
            model,
            intervalMinutes: String(intervalMinutes),
            budgetMiB: String(budgetMiB),
        }),
    });
}

export function checkFeedHealth(id: string, revision: string) {
    return request<FeedHealth>(path(id) + "/check", {
        method: "POST",
        body: new URLSearchParams({ revision }),
    });
}
