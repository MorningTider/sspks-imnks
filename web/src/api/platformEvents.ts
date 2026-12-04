import { request } from "./request";

export interface PlatformEvent {
    id: string;
    category: string;
    subject: string;
    outcome: string;
    errorCode: string | null;
    occurredAt: number;
    read: boolean;
}

export function listPlatformEvents(category: string) {
    const query = category ? "?" + new URLSearchParams({ category }) : "";
    return request<PlatformEvent[]>("/api/admin/platform/events" + query);
}

export function markPlatformEventsRead(
    category: string,
    items: PlatformEvent[],
) {
    const query = category ? "?" + new URLSearchParams({ category }) : "";
    return request("/api/admin/platform/events/read" + query, {
        method: "POST",
        headers: { "Content-Type": "application/json" },
        body: JSON.stringify({
            events: items.map(({ id, category }) => ({ id, category })),
        }),
    });
}

export interface WebhookStatus {
    enabled: boolean;
    categories: string[];
    deliveries: {
        eventId: string;
        category: string;
        state: string;
        attempts: number;
        lastStatus: number | null;
        nextAttempt: number | null;
        occurredAt: number;
    }[];
}

const webhookPath = "/api/admin/platform/webhook";

export function getWebhookStatus(channel = "") {
    const query = channel ? "?" + new URLSearchParams({ channel }) : "";
    return request<WebhookStatus>(webhookPath + query);
}

export interface WebhookChannel {
    id: string;
    name: string;
    url: string;
    categories: string[];
    enabled: boolean;
    hasToken: boolean;
}

export function listWebhookChannels() {
    return request<WebhookChannel[]>(webhookPath + "/channels");
}

export function saveWebhookChannel(
    id: string,
    draft: Omit<WebhookChannel, "id" | "hasToken"> & { token?: string },
) {
    return request<WebhookChannel>(
        webhookPath + "/channels" + (id ? "/" + encodeURIComponent(id) : ""),
        {
            method: id ? "PUT" : "POST",
            headers: { "Content-Type": "application/json" },
            body: JSON.stringify(draft),
        },
    );
}
