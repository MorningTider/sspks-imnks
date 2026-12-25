package com.morningtider.spk.signing.entity;

/**
 * 仅包含当前制品的不可变字段和最后一条签名，禁止自动降级到旧证书。
 */
public record SigningItemDo(String artifactId,
    String packageId,
    String version,
    String arch,
    long sizeBytes,
    String sha256,
    String certificateId,
    String fingerprint,
    Long signedAt,
    String signer,
    String signature) {
    /**
     * 保留原制品数据，组装待签发清单。
     *
     * @param certificate 活动证书
     * @param actor 签发账号
     * @param time 签发时间
     * @return 尚未写入数据库的签名材料
     */
    public SigningItemDo prepare(SigningCertificateDo certificate,
        String actor,
        long time) {
        return new SigningItemDo(artifactId,
            packageId,
            version,
            arch,
            sizeBytes,
            sha256,
            certificate.id(),
            certificate.fingerprint(),
            time,
            actor,
            null);
    }
}
