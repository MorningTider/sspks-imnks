package com.morningtider.spk.source.vo;

/**
 * 套件源的发现计划和最近一次结果。
 */
public record ExternalSourceSyncVo(int intervalMinutes,
    Long nextCheck,
    Long checkedAt,
    String outcome,
    String errorCode,
    int variantCount,
    int removedCount) {}
