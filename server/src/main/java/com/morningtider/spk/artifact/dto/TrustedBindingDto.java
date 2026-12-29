package com.morningtider.spk.artifact.dto;

/**
 * 已加载的验收要求摘要。避免传递脚本、环境变量或验收样本。
 */
public record TrustedBindingDto(String packageId,
    String rule,
    String phase,
    String platform,
    String source,
    String protocol,
    Long activeRevision,
    Long latestRevision) {}
