import type { ListPage } from "../utils/adminPage";
import { request } from "./request";

export type CertificateState = "ACTIVE" | "RETIRED" | "REVOKED";
export type SignatureState = "VALID" | "UNSIGNED" | "INVALID" | "REVOKED";
export type SignatureFilter = SignatureState | "ALL";
export interface SigningCertificate {
    id: string;
    fingerprint: string;
    status: CertificateState;
    subject: string;
    createdAt: number;
    expiresAt: number;
    retiredAt: number | null;
    revokedAt: number | null;
    creator: string;
    revokedBy: string | null;
    reason: string | null;
    signedCount: number;
}
export interface SigningOverview {
    enabled: boolean;
    masterKeyConfigured: boolean;
    masterKeySource: "ENVIRONMENT" | "MISSING" | "MANAGED" | "FILE" | "INVALID";
    preflight: {
        publishedCount: number;
        blockedCount: number;
        reviewId: string | null;
    } | null;
    keytoolAvailable: boolean;
    activeCertificateId: string | null;
    certificates: SigningCertificate[];
    unsignedCount: number;
    validCount: number;
    invalidCount: number;
    revokedCount: number;
}
export interface ArtifactSignature {
    artifactId: string;
    packageId: string;
    arch: string;
    version: string;
    sizeBytes: number;
    sha256: string;
    status: SignatureState;
    message: string;
    signedAt: number | null;
    signer: string | null;
    certificateId: string | null;
    fingerprint: string | null;
    certificateStatus: CertificateState | null;
    enabled: boolean;
    activeCertificateId: string | null;
    activeFingerprint: string | null;
    integrity: "MATCH" | "MISMATCH" | "UNKNOWN";
    canSign: boolean;
    sourceBlocked: boolean;
}
export interface SignaturePackage {
    packageId: string;
    latestVersion: string;
    versionCount: number;
    unsignedCount: number;
    invalidCount: number;
    revokedCount: number;
    validCount: number;
}
interface ArtifactPage {
    items: ArtifactSignature[];
    total: number;
    page: number;
    size: number;
}
export interface PublicCertificate {
    id: string;
    fingerprint: string;
    certificatePem: string;
    publicKeyPem: string;
}
export interface SigningProof extends Omit<PublicCertificate, "id"> {
    manifest: string;
    signature: string;
}
const base = "/api/admin/signing";
const artifact = (id: string) => "/artifacts/" + encodeURIComponent(id);
async function call<T>(path: string, body?: object) {
    const data = await request<T>(base + path, {
        cache: "no-store",
        ...(body === undefined
            ? {}
            : {
                  method: "POST",
                  headers: { "Content-Type": "application/json" },
                  body: JSON.stringify(body),
              }),
    });
    if (!data) throw new Error("没有取得签名数据，请刷新确认。");
    return data;
}
export const signingOverview = () => call<SigningOverview>("");
export const generateSigningKey = () =>
    call<SigningOverview>("/master-key", { confirmed: true });
export const initializeSigning = (reviewId: string) =>
    call<SigningOverview>("/initialize", {
        confirmed: true,
        backupConfirmed: true,
        reviewId,
    });
export const rotateCertificate = (certificateId: string) =>
    call<SigningOverview>("/rotate", { certificateId, confirmed: true });
export const revokeCertificate = (certificateId: string, reason: string) =>
    call<SigningOverview>("/revoke", {
        certificateId,
        reason,
        confirmed: true,
    });
export const exportCertificate = (id: string) =>
    call<PublicCertificate>("/certificates/" + encodeURIComponent(id));
export async function signaturePage(page: number, status: SignatureFilter) {
    const query = new URLSearchParams({
        status,
        page: String(page),
        size: "20",
    });
    const result = await call<ArtifactPage>("/artifacts?" + query);
    return { ...result, pageSize: result.size };
}
export async function signatureRecords(
    page: number,
    status: SignatureFilter,
    packageId: string,
) {
    const query = new URLSearchParams({
        status,
        page: String(page),
        size: "20",
    });
    if (!packageId) {
        const groups = await call<ListPage<SignaturePackage>>(
            "/packages?" + query,
        );
        return { ...groups, kind: "packages" as const };
    }
    query.set("packageId", packageId);
    const versions = await call<ListPage<ArtifactSignature>>(
        "/packages/versions?" + query,
    );
    return { ...versions, kind: "versions" as const };
}
export const signatureRecord = (id: string) =>
    call<ArtifactSignature>(artifact(id));
export const verifyArtifact = (id: string) =>
    call<ArtifactSignature>(artifact(id) + "/verify", {});
export const signArtifact = (
    id: string,
    certificateId: string,
    sha256: string,
) =>
    call<ArtifactSignature>(artifact(id) + "/sign", {
        certificateId,
        sha256,
        confirmed: true,
    });
export const exportProof = (id: string) =>
    call<SigningProof>(artifact(id) + "/manifest");
