package com.morningtider.spk.upstream.dto;

import java.util.List;

/**
 * 流水线触发节点的日历规则和服务端计算结果。
 */
public record UpstreamWorkflowCalendarDto(Frequency frequency,
    Integer hour,
    Integer minute,
    List<Integer> weekdays,
    Integer monthDay,
    String zone,
    String cron,
    Long nextCheckAt) {
    public enum Frequency {
        PLATFORM,
        HOURLY,
        DAILY,
        WEEKLY,
        MONTHLY,
    }
}
