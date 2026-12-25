import type { Channel } from "./releaseChannels";
import { request } from "./request";

export interface DependencyChoice {
    packageId: string;
    path: string;
    requirement: string;
    kind: "REQUIRED" | "RECOMMENDED" | "CONFLICT";
    installedVersion: string | null;
    stableVersion: string | null;
    channel: Channel | null;
    channelVersion: string | null;
    externalName: string | null;
    externalVersion: string | null;
    selectedSource:
        "INSTALLED" | "STABLE" | "CHANNEL" | "EXTERNAL" | "SYNOLOGY" | null;
    selectedVersion: string | null;
    verdict: "PASS" | "BLOCKED" | "WARNING";
    reason: string;
}

export interface DependencyAvailability {
    deviceId: string;
    artifactId: string;
    sha256: string;
    packageId: string;
    version: string;
    checkedAt: number;
    sampledAt: number;
    canPublish: boolean;
    externalChecked: boolean;
    installationOrder: string[];
    warnings: string[];
    items: DependencyChoice[];
}

export function analyzeDependencies(deviceId: string, artifactId: string) {
    return request<DependencyAvailability>(
        "/api/admin/devices/" +
            encodeURIComponent(deviceId) +
            "/dependency-availability/" +
            encodeURIComponent(artifactId),
        { method: "POST" },
    );
}

export interface PlanArtifact {
    artifactId: string;
    sha256: string;
    version: string;
}

export interface TestPlan {
    id: string;
    deviceId: string;
    environment: "TEST";
    expiresAt: number;
    steps: {
        packageId: string;
        target: PlanArtifact;
        baseline: PlanArtifact | null;
    }[];
}

export function prepareTestPlan(deviceId: string, artifactId: string) {
    return request<TestPlan>(
        "/api/admin/devices/" +
            encodeURIComponent(deviceId) +
            "/dependency-availability/" +
            encodeURIComponent(artifactId) +
            "/test-plan",
        { method: "POST" },
    );
}
