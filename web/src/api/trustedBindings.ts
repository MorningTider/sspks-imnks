import { request } from "./request";
import type {
    BindingDetail,
    BindingValues,
    TrustedBinding,
} from "../types/trustedBindings";

export type { TrustedBinding } from "../types/trustedBindings";

const endpoint = "/api/admin/verification-bindings";
function path(packageId: string) {
    return endpoint + "/" + encodeURIComponent(packageId);
}
export function listTrustedBindings() {
    return request<TrustedBinding[]>(endpoint);
}
export function getTrustedBinding(packageId: string, revision?: number) {
    return request<BindingDetail>(
        path(packageId) +
            (revision === undefined ? "" : "?revision=" + revision),
    );
}
export function saveTrustedBinding(
    packageId: string,
    revision: number,
    values: BindingValues,
) {
    return request<BindingDetail>(path(packageId), {
        method: "PUT",
        headers: { "Content-Type": "application/json" },
        body: JSON.stringify({ revision, values }),
    });
}
export function approveTrustedBinding(packageId: string, revision: number) {
    return request<BindingDetail>(
        path(packageId) + "/" + revision + "/approve",
        { method: "POST" },
    );
}
export function restoreTrustedBinding(
    packageId: string,
    previous: number,
    revision: number,
) {
    return request<BindingDetail>(
        path(packageId) + "/" + previous + "/restore",
        {
            method: "POST",
            headers: { "Content-Type": "application/json" },
            body: JSON.stringify({ revision }),
        },
    );
}
