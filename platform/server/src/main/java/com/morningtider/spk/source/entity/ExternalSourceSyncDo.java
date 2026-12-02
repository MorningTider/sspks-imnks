package com.morningtider.spk.source.entity;

import lombok.Data;

/**
 * 已保存套件源的同步计划及最近结果。
 */
@Data
public class ExternalSourceSyncDo {

    private String sourceId;
    private int intervalMinutes;
    private Long nextCheck;
    private Long checkedAt;
    private String outcome;
    private String errorCode;
    private int variantCount;
    private int removedCount;
    private String fingerprints;
}
