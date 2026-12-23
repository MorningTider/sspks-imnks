import { request } from "./request";

export interface FeedRule {
    enabled: boolean;
    priority: number;
    allowIds: string[];
    denyIds: string[];
    fallback: boolean;
    revision: string;
    confirmed: boolean;
    adapter?: FeedAdapter | null;
}

export interface FeedPreview {
    sources: {
        id: string;
        name: string;
        priority: number;
        outcome: "LIVE" | "FAILED" | "FALLBACK";
        message: string;
        fetchedAt: number | null;
        total: number;
        valid: number;
        offered: number;
    }[];
    entries: {
        packageId: string;
        version: string;
        name: string;
        byline: string;
        sourceId: string;
        sourceName: string;
    }[];
}
const path = "/api/admin/sources/feeds/";

export function readFeed(id: string) {
    return request<FeedRule>(path + encodeURIComponent(id));
}
export function saveFeed(id: string, rule: FeedRule) {
    return request<FeedRule>(path + encodeURIComponent(id), {
        method: "PUT",
        headers: { "Content-Type": "application/json" },
        body: JSON.stringify(rule),
    });
}
export function previewFeeds(firmware: string, unique: string) {
    return request<FeedPreview>(
        path + "preview?" + new URLSearchParams({ firmware, unique }),
        { method: "POST" },
    );
}

export interface FeedAdapter {
    method: "GET" | "POST";
    format: "DSM" | "JSON" | "HTML";
    dsmParameters: boolean;
    parameters: Record<string, string>;
    headers: Record<string, string>;
    rows: string;
    fields: Record<string, string>;
    timeoutMillis: number;
    retries: number;
}

export interface FeedProbe {
    total: number;
    accepted: number;
    elapsedMillis: number;
    inputFields: string[];
    examples: string[];
    rejected: Record<string, number>;
}

export function testFeed(id: string, rule: FeedRule) {
    return request<FeedProbe>(path + encodeURIComponent(id) + "/test", {
        method: "POST",
        headers: { "Content-Type": "application/json" },
        body: JSON.stringify(rule),
    });
}
