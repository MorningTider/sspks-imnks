package com.morningtider.spk.build.vo;

/**
 * 项目自动构建策略与版本分配参数。
 */
public record BuildAutomationVo(boolean enabled,
    String pipelineRevisionId,
    String versionBase,
    long nextRevision,
    String publishFirmware,
    Boolean buildFirstCandidate,
    Boolean keepLatestQueued) {}
