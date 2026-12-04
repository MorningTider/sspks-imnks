package com.morningtider.spk.build.dto;

/**
 * 项目自动构建策略与版本分配参数。
 */
public record BuildAutomationDto(boolean enabled,
    String pipelineRevisionId,
    String versionBase,
    long nextRevision,
    String publishFirmware,
    Boolean buildFirstCandidate,
    Boolean keepLatestQueued) {}
