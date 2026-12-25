package com.morningtider.spk.signing.entity;

/**
 * X.509 公共材料与证书状态。私钥密文仅由签发方法按活动标识单独加载。
 */
public record SigningCertificateDo(String id,
    String fingerprint,
    byte[] der,
    String subject,
    String status,
    String creator,
    long createdAt,
    long expiresAt,
    Long retiredAt,
    Long revokedAt,
    String revokedBy,
    String reason) {
    /** 仅私钥持久层可读取的数据库密文。 */
    public record Sealed(byte[] bytes) {}
}
