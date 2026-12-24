package com.morningtider.spk.artifact.dto;

import java.util.List;

/**
 * 平台策略和按项目、套件标识配置的流水线白名单。
 */
public record SpkSourcePolicy(Long version,
    Boolean allowManualUpload,
    Boolean requireWorkflowBuild,
    List<Rule> rules) {
    /**
     * 留空套件时限定项目全部产物，指定套件时限定其可用项目、修订及类型。
     */
    public record Rule(String projectId,
        String packageId,
        String revision,
        List<String> kinds) {}
}
