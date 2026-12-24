import type { Device } from "./devices";
import { request } from "./request";

export interface TerminalMessage {
    id: string;
    host: string;
    output: string;
    ended: boolean;
}
export interface TerminalAudit {
    id: string;
    actor: string;
    target: string;
    environment: string;
    startedAt: number;
    endedAt: number | null;
    outcome: string;
}
function url(device: string, path: string) {
    return (
        "/api/admin/devices/" + encodeURIComponent(device) + "/terminal/" + path
    );
}
async function send<T>(device: string, path: string, data: unknown) {
    return request<T>(url(device, path), {
        method: "POST",
        headers: { "Content-Type": "application/json" },
        body: JSON.stringify(data),
        cache: "no-store",
    });
}
export const openTerminal = (
    device: Device,
    password: string,
    productionConfirmed: boolean,
) =>
    send<TerminalMessage>(device.id, "open", {
        username: device.username,
        host: device.host,
        port: device.port,
        fingerprint: device.fingerprint,
        environment: device.environment,
        password,
        productionConfirmed,
    });
export const exchangeTerminal = (
    device: string,
    id: string,
    cols: number,
    rows: number,
    input: string,
) => send<TerminalMessage>(device, "exchange", { id, cols, rows, input });
export const closeTerminal = (device: string, id: string) =>
    send<void>(device, "close", { id });
export const revokeTerminal = (device: string, auditId: string) =>
    send<void>(device, "revoke/" + encodeURIComponent(auditId), {});
export const terminalHistory = (device: string) =>
    request<TerminalAudit[]>(url(device, "history"));
