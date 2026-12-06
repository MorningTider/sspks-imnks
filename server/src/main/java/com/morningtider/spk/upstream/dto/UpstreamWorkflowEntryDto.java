package com.morningtider.spk.upstream.dto;

import java.util.List;

/**
 * 触发节点。每个入口可接入不同的流程起始节点。
 */
public record UpstreamWorkflowEntryDto(String id,
    String name,
    Mode mode,
    boolean enabled,
    List<String> roots,
    boolean newVersionOnly,
    UpstreamWorkflowCalendarDto calendar,
    Long nextAt,
    Long lastCheckedAt) {
    public enum Mode {
        MANUAL,
        WEBHOOK,
        CRON,
    }
}
