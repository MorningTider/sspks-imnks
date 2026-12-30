import type {
    SigningCertificate,
    ArtifactSignature,
    SigningProof,
    PublicCertificate,
} from "../api/signing";

const sha256 = /^[0-9a-f]{64}$/i;
export const certificateStates = {
    ACTIVE: "在用",
    RETIRED: "已退役",
    REVOKED: "已撤销",
};
export const signatureStates = {
    UNSIGNED: "未签名",
    INVALID: "签名无效",
    REVOKED: "证书已撤销",
    VALID: "签名有效",
};
export const integrityStates = {
    MATCH: "文件摘要一致",
    MISMATCH: "文件摘要不一致",
    UNKNOWN: "尚未核验文件",
};

export function checkRecord(
    record: ArtifactSignature,
    id: string,
    digest: string,
) {
    if (
        record.artifactId !== id ||
        !sha256.test(digest) ||
        record.sha256 !== digest
    )
        throw new Error("目标制品或摘要已变化，请重新打开详情。");
    return record;
}
export function canIssue(record: ArtifactSignature) {
    if (
        !record.enabled ||
        record.sourceBlocked ||
        !record.canSign ||
        record.integrity !== "MATCH" ||
        !record.activeCertificateId ||
        !sha256.test(record.activeFingerprint ?? "")
    )
        return false;
    return (
        record.status === "UNSIGNED" ||
        record.status === "REVOKED" ||
        (record.status === "VALID" &&
            record.certificateStatus === "RETIRED" &&
            record.activeCertificateId !== record.certificateId)
    );
}
export function canExport(record: ArtifactSignature) {
    return (
        record.status === "VALID" &&
        record.integrity === "MATCH" &&
        !!record.certificateId &&
        sha256.test(record.fingerprint ?? "") &&
        (record.certificateStatus === "ACTIVE" ||
            record.certificateStatus === "RETIRED")
    );
}
export function confirmationMatches(digest: string, input: string) {
    return (
        sha256.test(digest) &&
        digest.toLowerCase() === input.trim().toLowerCase()
    );
}
function publicPem(pem: string, kind: "CERTIFICATE" | "PUBLIC KEY") {
    const lines = pem.trim().split(/\r?\n/);
    if (
        lines.shift() !== "-----BEGIN " + kind + "-----" ||
        lines.pop() !== "-----END " + kind + "-----" ||
        !lines.length ||
        !lines.every((line) => /^[a-zA-Z0-9+/=]+$/.test(line))
    )
        throw new Error("未取得有效的公开 PEM 文件。");
    return pem;
}
export function certificateText(
    cert: SigningCertificate,
    file: PublicCertificate,
    kind: "certificate" | "key",
) {
    if (
        cert.id !== file.id ||
        cert.fingerprint !== file.fingerprint ||
        !sha256.test(file.fingerprint)
    )
        throw new Error("导出的证书与所选指纹不一致，请刷新。");
    return kind === "key"
        ? publicPem(file.publicKeyPem, "PUBLIC KEY")
        : publicPem(file.certificatePem, "CERTIFICATE");
}
export function proofText(record: ArtifactSignature, file: SigningProof) {
    const { manifest, signature, certificatePem, publicKeyPem, fingerprint } =
        file;
    const meta = JSON.parse(manifest);
    if (
        !canExport(record) ||
        record.fingerprint !== fingerprint ||
        meta.fingerprint !== fingerprint ||
        meta.artifactId !== record.artifactId ||
        meta.sha256 !== record.sha256 ||
        meta.certificateId !== record.certificateId ||
        meta.packageId !== record.packageId ||
        meta.version !== record.version ||
        meta.arch !== record.arch ||
        meta.sizeBytes !== record.sizeBytes ||
        meta.signedAt !== record.signedAt ||
        meta.signer !== record.signer ||
        !signature
    )
        throw new Error("证明与本次核验结果不一致，请重新核验。");
    publicPem(certificatePem, "CERTIFICATE");
    publicPem(publicKeyPem, "PUBLIC KEY");
    // 签名覆盖 manifest 的原始 UTF-8 字节。仅序列化外层容器，不能重排内层内容。
    return JSON.stringify(
        { manifest, signature, certificatePem, publicKeyPem, fingerprint },
        null,
        2,
    );
}
export function downloadSigningFile(text: string, name: string) {
    const link = document.createElement("a");
    const type = name.endsWith(".json")
        ? "application/json"
        : "application/x-pem-file";
    link.href = URL.createObjectURL(new Blob([text], { type }));
    link.download = name;
    link.click();
    window.setTimeout(() => URL.revokeObjectURL(link.href), 1000);
}
