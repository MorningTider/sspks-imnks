package com.morningtider.spk.artifact.dto;

import java.util.List;

/**
 * 平台策略和按项目、套件标识配置的流水线白名单。
 */
public record SpkSourcePolicy(Long version,
    Boolean allowManualUpload,
    Boolean requireWorkflowBuild,
    List<Rule> rules,
    Boolean allowManualDraftUpload,
    Boolean allowTrustedImports) {
    /**
     * 老策略缺少草稿开关。仅在限定流水线构建时保留显式开启的例外。
     */
    public SpkSourcePolicy {
        allowManualDraftUpload =
            Boolean.TRUE.equals(requireWorkflowBuild) &&
            Boolean.TRUE.equals(allowManualDraftUpload);
        allowTrustedImports =
            allowManualDraftUpload && Boolean.TRUE.equals(allowTrustedImports);
    }

    /**
     * 兼容未申请受限草稿的策略。
     *
     * @param version 策略版本
     * @param allowManualUpload 是否允许常规手工上传
     * @param requireWorkflowBuild 是否限定流水线构建
     * @param rules 白名单
     */
    public SpkSourcePolicy(Long version,
        Boolean allowManualUpload,
        Boolean requireWorkflowBuild,
        List<Rule> rules) {
        this(version,
            allowManualUpload,
            requireWorkflowBuild,
            rules,
            false,
            false);
    }

    /**
     * 留空套件时限定项目全部产物，指定套件时限定其可用项目、修订及类型。
     */
    public record Rule(String projectId,
        String packageId,
        String revision,
        List<String> kinds) {}
}
