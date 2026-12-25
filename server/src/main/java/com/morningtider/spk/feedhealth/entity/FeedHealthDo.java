package com.morningtider.spk.feedhealth.entity;

import lombok.Data;

/**
 * 每个公开套件源独立的巡检设置与最近一次检查结果。
 */
@Data
public class FeedHealthDo {

    private String sourceId;
    private String feedRevision;
    private String revision;
    private String model;
    private int intervalMinutes;
    private int budgetMiB;
    private Long checkedAt;
    private String claim;
    private Long claimUntil;
    private String reportJson;
}
