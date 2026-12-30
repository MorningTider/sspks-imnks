import { request } from "./request";
import type { AcceptanceEvidence } from "../types/autoAcceptance";

export interface ImportTarget {
    model: string;
    arch: string;
    firmware: string;
}

export interface TrustedReview extends ImportTarget {
    id: string;
    source: string;
    sha256: string;
    actor: string;
    createdAt: number;
    status:
        "RUNNING" | "FAILED" | "VERIFIED" | "APPROVED" | "REVOKED" | "STALE";
    message: string | null;
    reviewer: string | null;
    reviewedAt: number | null;
    revokedBy: string | null;
    revokedAt: number | null;
    scope: AcceptanceEvidence["scope"] | null;
    checks: AcceptanceEvidence["checks"];
}

export interface TrustedImport {
    enabled: boolean;
    eligible: boolean;
    reason: string | null;
    targets: ImportTarget[];
    current: TrustedReview | null;
    history: TrustedReview[];
}

async function call(id: string, action = "", input?: object) {
    const result = await request<TrustedImport>(
        "/api/admin/packages/" +
            encodeURIComponent(id) +
            "/trusted-import" +
            action,
        {
            cache: "no-store",
            ...(input && {
                method: "POST",
                headers: { "Content-Type": "application/json" },
                body: JSON.stringify({ ...input, confirmed: true }),
            }),
        },
    );
    if (!result) throw new Error("未读取到可信导入状态，请刷新后核对。");
    return result;
}

export function readTrustedImport(id: string) {
    return call(id);
}

export function verifyTrustedImport(
    id: string,
    source: string,
    sha256: string,
    target: ImportTarget,
) {
    return call(id, "/verify", {
        source,
        sha256,
        model: target.model,
        arch: target.arch,
        firmware: target.firmware,
    });
}

export function approveTrustedImport(id: string, reviewId: string) {
    return call(id, "/approve", { reviewId });
}

export function revokeTrustedImport(id: string, reviewId: string) {
    return call(id, "/revoke", { reviewId });
}
