import { request } from "./request";

interface Project {
    id: string;
    name: string;
    scheduled: boolean;
    adapts: boolean;
    checks: number;
    retried: number;
    recovered: number;
    automaticChecks: number;
    automaticRecovered: number;
    approvals: number;
    releaseMillis?: number;
    unresolved: number;
    pending: number;
    lastChecked?: number;
    lastGood?: number;
    outcome?: string;
    reason?: string;
    nextRetry?: number;
    runs: number;
    succeeded: number;
    failed: number;
    published: number;
    buildFailures: number;
}

export interface Hold {
    project: string;
    name: string;
    token: string;
    reason: string;
    previousRef: string;
    previousSha: string;
    currentRef: string;
    currentSha: string;
    observedAt: number;
}

interface Incident {
    project: string;
    name: string;
    entry: string;
    checkedAt: number;
    attempts: number;
    outcome: string;
    reason?: string;
    run?: string;
    state?: string;
    artifact?: string;
    releaseState?: string;
    approvals: number;
}

export interface ProjectVersion {
    project: string;
    name: string;
    currentRef: string | null;
    highestRef: string | null;
    publishedVersion: string | null;
    status: string;
    reason: string;
    checkedAt: number | null;
}

export interface DeliveryHealth {
    since: number;
    capturedAt: number;
    revision?: string;
    jarSha256?: string;
    projects: Project[];
    versions?: ProjectVersion[];
    holds: Hold[];
    incidents: Incident[];
    alerts: {
        project: string;
        name: string;
        entry: string;
        reason: string;
        firstAt: number;
        lastAt: number;
        occurrences: number;
    }[];
    pools: {
        name: string;
        lastSeen: number;
        mode: string;
        manifest?: string;
        revision?: string;
    }[];
}

const endpoint = "/api/admin/platform/monitor/delivery";
export function deliveryHealth() {
    return request<{ snapshot: DeliveryHealth }>(endpoint);
}

export function reviewCandidate(hold: Hold) {
    return request<boolean>(
        endpoint +
            "/" +
            encodeURIComponent(hold.project) +
            "/review/" +
            encodeURIComponent(hold.token),
        { method: "POST" },
    );
}
