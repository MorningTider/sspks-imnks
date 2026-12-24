import { request } from "./request";

export interface RuntimeCheck {
    sha256: string;
    firmware: string;
    result: "PASSED" | "FAILED" | "INCOMPLETE";
    notes: string;
    deviceId?: string | null;
    model?: string | null;
    architecture?: string | null;
    sampledAt?: number | null;
    installedVersion?: string | null;
    packageStatus?: string | null;
    channel?: string | null;
    actor: string;
    checkedAt: string;
}

export const runtimeResultLabels: Record<RuntimeCheck["result"], string> = {
    INCOMPLETE: "部分完成",
    PASSED: "通过",
    FAILED: "失败",
};

export function runtimeChecksPath(id: string) {
    return "/api/admin/packages/" + encodeURIComponent(id) + "/runtime-checks";
}

export function listRuntimeChecks(id: string) {
    return request<RuntimeCheck[]>(runtimeChecksPath(id));
}

export function recordRuntimeCheck(
    id: string,
    check: Pick<
        RuntimeCheck,
        "sha256" | "firmware" | "result" | "notes" | "deviceId" | "sampledAt"
    >,
) {
    return request<RuntimeCheck>(runtimeChecksPath(id), {
        method: "POST",
        headers: { "Content-Type": "application/json" },
        body: JSON.stringify(check),
    });
}
