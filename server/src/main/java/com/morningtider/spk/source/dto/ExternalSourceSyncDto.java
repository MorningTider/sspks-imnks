package com.morningtider.spk.source.dto;

/**
 * 第三方套件源的定时发现状态。
 */
public record ExternalSourceSyncDto(int intervalMinutes,
    Long nextCheck,
    Long checkedAt,
    String outcome,
    String errorCode,
    int variantCount,
    int removedCount) {}
