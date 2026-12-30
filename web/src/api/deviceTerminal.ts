import type { Device } from "./devices";
import { prepareMutation, request } from "./request";

export type TerminalTarget = Pick<
    Device,
    "id" | "name" | "environment" | "host" | "username" | "port" | "fingerprint"
>;
type Scope = "admin" | "member";

export interface TerminalMessage {
    id: string;
    host: string;
    output: string;
    ended: boolean;
}
function url(device: string, path: string, scope: Scope = "admin") {
    const root =
        scope === "member"
            ? "/api/account/device-space/"
            : "/api/admin/devices/";
    return root + encodeURIComponent(device) + "/terminal/" + path;
}
async function send<T>(
    device: string,
    path: string,
    data: unknown,
    scope?: Scope,
) {
    return request<T>(url(device, path, scope), {
        method: "POST",
        headers: { "Content-Type": "application/json" },
        body: JSON.stringify(data),
        cache: "no-store",
    });
}
export const openTerminal = (
    device: TerminalTarget,
    password: string,
    productionConfirmed: boolean,
    scope?: Scope,
) =>
    send<TerminalMessage>(
        device.id,
        "open",
        {
            username: device.username,
            host: device.host,
            port: device.port,
            fingerprint: device.fingerprint,
            environment: device.environment,
            password,
            productionConfirmed,
        },
        scope,
    );
export const exchangeTerminal = (
    device: string,
    id: string,
    cols: number,
    rows: number,
    input: string,
    scope?: Scope,
) =>
    send<TerminalMessage>(device, "exchange", { id, cols, rows, input }, scope);
export function prepareTerminalClose(
    device: string,
    id: string,
    scope?: Scope,
) {
    return prepareMutation<void>(url(device, "close", scope), {
        method: "POST",
        headers: { "Content-Type": "application/json" },
        body: JSON.stringify({ id }),
        cache: "no-store",
        keepalive: true,
    });
}

export async function closeTerminal(device: string, id: string, scope?: Scope) {
    const close = await prepareTerminalClose(device, id, scope);
    await close();
}
