import { request } from "./request";

export interface PlatformEvent {
    id: string;
    category: string;
    subject: string;
    outcome: string;
    errorCode: string | null;
    occurredAt: number;
}

export function listPlatformEvents(category: string) {
    const query = category ? "?" + new URLSearchParams({ category }) : "";
    return request<PlatformEvent[]>("/api/admin/platform/events" + query);
}
