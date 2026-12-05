import { request } from "./request";

export interface RuntimeCheck {
    sha256: string;
    firmware: string;
    result: "PASSED" | "FAILED" | "INCOMPLETE";
    notes: string;
    actor: string;
    checkedAt: string;
}

export function runtimeChecksPath(id: string) {
    return "/api/admin/packages/" + encodeURIComponent(id) + "/runtime-checks";
}

export function listRuntimeChecks(id: string) {
    return request<RuntimeCheck[]>(runtimeChecksPath(id));
}

export function recordRuntimeCheck(
    id: string,
    check: Omit<RuntimeCheck, "actor" | "checkedAt">,
) {
    return request<RuntimeCheck>(runtimeChecksPath(id), {
        method: "POST",
        headers: { "Content-Type": "application/json" },
        body: JSON.stringify(check),
    });
}
