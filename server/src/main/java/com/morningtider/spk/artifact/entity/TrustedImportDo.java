package com.morningtider.spk.artifact.entity;

import lombok.Data;

/**
 * 受限草稿的一次验收申请，内容与策略快照独立于后续的审批及撤销。
 */
@Data
public class TrustedImportDo {

    private String id;
    private String artifactId;
    private String packageId;
    private String version;
    private String artifactArch;
    private String sha256;
    private String source;
    private String model;
    private String arch;
    private String firmware;
    private long policyVersion;
    private String fingerprint;
    private String actor;
    private long createdAt;
    private String status;
    private String message;
    private String checksJson;
    private String scope;
    private String reviewer;
    private Long reviewedAt;
    private String revokedBy;
    private Long revokedAt;
}
