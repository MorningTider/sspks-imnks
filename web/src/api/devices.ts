import { request } from "./request";

export interface DeviceSettings {
    name: string;
    environment: "PRODUCTION" | "TEST";
    groupName: string;
    host: string;
    fallbackHost: string;
    port: number;
    username: string;
    authType: "PASSWORD" | "PRIVATE_KEY";
    timeoutSeconds: number;
    enabled: boolean;
    syncMinutes: number;
}
export interface DevicePackage {
    packageId: string;
    name: string;
    version: string;
    status: "RUNNING" | "STOPPED" | "UNKNOWN";
    ports: number[] | null;
}
export interface DeviceResources {
    cpuPercent: number | null;
    memoryTotalBytes: number | null;
    memoryAvailableBytes: number | null;
    load1: number | null;
    uptimeSeconds: number | null;
}
export interface Device extends DeviceSettings {
    id: string;
    credentialConfigured: boolean;
    acceptanceChannel?: "AGENT" | "SSH" | "UNPAIRED";
    fingerprint: string | null;
    lastSyncAt: number | null;
    lastAttemptAt: number | null;
    status: "NEVER" | "ONLINE" | "OFFLINE" | "DISABLED";
    error: string | null;
    connectedHost: string | null;
    elapsedMs: number | null;
    resourceTrend?: {
        sampledAt: number;
        freeBytes: number | null;
        resources: DeviceResources | null;
    }[];
    snapshot: {
        resources?: DeviceResources | null;
        source?: InventoryChannel | null;
        model: string;
        architecture: string;
        dsmVersion: string;
        freeBytes: number | null;
        ports: number[] | null;
        packages: DevicePackage[];
    } | null;
}
export interface HostIdentity {
    host: string;
    fingerprint: string;
    elapsedMs: number;
    trusted: boolean;
}
export interface DeviceCandidate {
    artifactId: string;
    packageId: string;
    name: string;
    version: string;
    sha256: string;
}
export type Verdict = "PASS" | "BLOCKED" | "UNKNOWN";
export interface PreflightReport {
    deviceId: string;
    packageId: string;
    version: string;
    sha256: string;
    revisionId: string | null;
    checkedAt: number;
    sampledAt: number | null;
    verdict: Verdict;
    checks: {
        item: string;
        expected: string;
        actual: string;
        verdict: Verdict;
    }[];
}

const base = "/api/admin/devices";
function endpoint(id: string) {
    return base + "/" + encodeURIComponent(id);
}
async function send<T>(url: string, method = "GET", body?: unknown) {
    const data = await request<T>(url, {
        method,
        ...(body === undefined
            ? {}
            : {
                  headers: { "Content-Type": "application/json" },
                  body: JSON.stringify(body),
              }),
    });
    if (data == null) throw new Error("设备接口未返回数据，请刷新后重试");
    return data;
}
export const listDevices = () => send<Device[]>(base);
export const getDevice = (id: string) => send<Device>(endpoint(id));
export const saveDevice = (
    id: string,
    settings: DeviceSettings,
    secret?: string,
) =>
    send<Device>(id ? endpoint(id) : base, id ? "PUT" : "POST", {
        ...settings,
        secret,
    });
export const deleteDevice = (id: string) =>
    request<void>(endpoint(id), { method: "DELETE" });
export const probeDevice = (id: string) =>
    send<HostIdentity>(endpoint(id) + "/probe", "POST");
export const trustDevice = (id: string, fingerprint: string) =>
    send<Device>(endpoint(id) + "/trust", "PUT", { fingerprint });
export const syncDevice = (id: string) =>
    send<Device>(endpoint(id) + "/sync", "POST");
export const deviceCandidates = (id: string) =>
    send<DeviceCandidate[]>(endpoint(id) + "/candidates");
export type InventoryChannel = "SSH" | "AGENT";
export const checkUpgrade = (
    id: string,
    artifactId: string,
    channel: InventoryChannel = "SSH",
) =>
    send<PreflightReport>(
        endpoint(id) +
            "/preflight/" +
            encodeURIComponent(artifactId) +
            "?channel=" +
            channel,
        "POST",
    );
export const recentChecks = (id: string) =>
    send<PreflightReport[]>(endpoint(id) + "/preflight");

export interface DeviceAgent {
    paired: boolean;
    online: boolean;
    capabilities: string[];
    lastSeenAt: number | null;
    snapshotAt: number | null;
    expiresAt: number | null;
    pairedAt: number | null;
    rotatedAt: number | null;
}
export interface PairCode {
    code: string;
    expiresAt: number;
}
export const agentStatus = (id: string) =>
    send<DeviceAgent>(endpoint(id) + "/agent");
export const checkAgent = (id: string) =>
    request<void>(endpoint(id) + "/agent/check", { method: "POST" });
function agentAuthorization(
    device: Device,
    password: string,
    productionConfirmed: boolean,
) {
    return {
        username: device.username,
        host: device.host,
        port: device.port,
        fingerprint: device.fingerprint,
        environment: device.environment,
        password,
        productionConfirmed,
    };
}
export const setupAgent = (
    device: Device,
    password: string,
    repairEmpty = false,
) =>
    send<DeviceAgent>(
        endpoint(device.id) +
            "/agent/setup" +
            (repairEmpty ? "?repairEmpty=true" : ""),
        "POST",
        agentAuthorization(
            device,
            password,
            device.environment === "PRODUCTION",
        ),
    );
export type CollectorAction = "check" | "upgrade";
export interface CollectorResult {
    state: "CURRENT" | "UPDATE_AVAILABLE" | "UPDATED";
    sha256: string;
    snapshotAt: number | null;
}
export async function manageCollector(
    device: Device,
    action: CollectorAction,
    password: string,
    productionConfirmed: boolean,
) {
    const result = await send<CollectorResult>(
        endpoint(device.id) + "/agent/collector/" + action,
        "POST",
        agentAuthorization(device, password, productionConfirmed),
    );
    if (
        (result.state !== "CURRENT" &&
            result.state !==
                (action === "check" ? "UPDATE_AVAILABLE" : "UPDATED")) ||
        !/^[0-9a-f]{64}$/i.test(result.sha256) ||
        (result.state === "UPDATED" &&
            (!Number.isSafeInteger(result.snapshotAt) ||
                (result.snapshotAt ?? 0) <= 0))
    )
        throw new Error("平台未返回有效的采集脚本版本，请重新检查版本。");
    return result;
}
export const pairAgent = (id: string) =>
    send<PairCode>(endpoint(id) + "/agent/pair", "POST");
export const detachAgent = (id: string) =>
    request<void>(endpoint(id) + "/agent", { method: "DELETE" });
export const syncAgent = (id: string) =>
    send<Device>(endpoint(id) + "/agent/sync", "POST");
