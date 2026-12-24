package com.morningtider.spk.build.entity;

/**
 * 持久化的流水线修订及审批记录。
 */
public record BuildPipelineDo(String id,
    String projectId,
    String template,
    String image,
    String workDirectory,
    String artifactPath,
    String packageInfo,
    String serviceScript,
    String approvedBy,
    String preUpgrade,
    String postUpgrade,
    Boolean cleanupAfterUpgrade,
    String upgradePaths,
    Integer healthPort,
    String healthPath,
    String upgradeRulesJson,
    String packageStep,
    Integer schemaVersion,
    String packageIcon,
    String packageInfoSource) {
    public static final String UPLOADED_ICON_PREFIX = "base64:";
    public static final String PAYLOAD_ICON_PREFIX = "payload:";
}
