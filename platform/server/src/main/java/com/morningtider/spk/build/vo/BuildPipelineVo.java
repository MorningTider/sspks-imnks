package com.morningtider.spk.build.vo;

/**
 * 平台保存的流水线修订及审批状态。
 */
public record BuildPipelineVo(String id,
    String projectId,
    String template,
    String image,
    String workDirectory,
    String artifactPath,
    String packageInfo,
    String serviceScript,
    String approvedBy) {}
