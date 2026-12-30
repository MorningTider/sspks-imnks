package com.morningtider.spk.build.dto;

/**
 * 构建任务状态及当前有效租约最近上报的步骤。
 */
public record BuildProgressDto(BuildTaskDto task,
    String phase,
    String phaseName,
    String logTail,
    BuildClaimTimingDto claim,
    BuildTestReportDto projectTests,
    String failureReason) {}
