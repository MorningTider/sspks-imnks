package com.morningtider.spk.signing.dto;

import java.util.List;

/**
 * 证书与签名查询投影。时间戳均为自纪元起的毫秒数。
 */
public final class SigningDto {

    private SigningDto() {}

    /** 审计信息只保留账号和时间，不含密钥。 */
    public record Certificate(String id,
        String fingerprint,
        String status,
        String subject,
        long createdAt,
        long expiresAt,
        Long retiredAt,
        Long revokedAt,
        String creator,
        String revokedBy,
        String reason,
        long signedCount) {}

    /** 指纹使用证书 DER 的 SHA-256。 */
    public record CertificateFile(String id,
        String fingerprint,
        String certificatePem,
        String publicKeyPem) {}

    /** 只标识密钥来源，不提供密钥、密钥摘要或文件绝对路径。 */
    public enum MasterKeySource {
        MISSING,
        ENVIRONMENT,
        MANAGED,
        FILE,
        INVALID,
    }

    /** 首次启用将停止供应的本地包，按当前来源策略预判补签资格。 */
    public record Preflight(int publishedCount,
        int blockedCount,
        String reviewId) {}

    /** 统计只覆盖可操作的在线制品。 */
    public record Overview(boolean enabled,
        boolean masterKeyConfigured,
        MasterKeySource masterKeySource,
        Preflight preflight,
        boolean keytoolAvailable,
        String activeCertificateId,
        List<Certificate> certificates,
        long unsignedCount,
        long invalidCount,
        long revokedCount,
        long validCount) {}

    /** 验签结果独立表达文件字节校验和证书状态。 */
    public record Artifact(String artifactId,
        String sha256,
        String certificateId,
        String status,
        Long signedAt,
        String signer,
        String message,
        String fingerprint,
        boolean enabled,
        String activeCertificateId,
        String activeFingerprint,
        String packageId,
        String version,
        String arch,
        long sizeBytes,
        String integrity,
        boolean canSign,
        boolean sourceBlocked,
        String certificateStatus) {}

    /**
     * 按精确套件 ID 汇总符合筛选条件的制品。版本数去重，签名计数包含每个架构的制品。
     */
    public record PackageSummary(String packageId,
        String latestVersion,
        int versionCount,
        long unsignedCount,
        long invalidCount,
        long revokedCount,
        long validCount) {}

    /** 后台分页清单。 */
    public record Page(List<Artifact> items, long total, int page, int size) {}

    /** 对 manifest 原始 UTF-8 字节签名，签名采用标准 Base64。 */
    public record Detached(String manifest,
        String signature,
        String certificatePem,
        String publicKeyPem,
        String fingerprint) {}
}
