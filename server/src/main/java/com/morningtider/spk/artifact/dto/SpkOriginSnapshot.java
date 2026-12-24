package com.morningtider.spk.artifact.dto;

/**
 * 仅供管理端查看的入库来源快照。
 */
public record SpkOriginSnapshot(boolean initial,
    String kind,
    String trigger,
    String projectId,
    String revision,
    String runId,
    String taskId,
    String reference,
    long recordedAt) {}
