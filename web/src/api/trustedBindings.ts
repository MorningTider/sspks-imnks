import { request } from "./request";

export interface TrustedBinding {
    packageId: string;
    rule: string;
    phase: "build" | "verify" | "upgrade";
    platform: string;
    source: "BASELINE" | "OPERATOR";
    protocol: "MIGRATION" | "POSTGRES" | "HTTP";
}

export function listTrustedBindings() {
    return request<TrustedBinding[]>("/api/admin/verification-bindings");
}
