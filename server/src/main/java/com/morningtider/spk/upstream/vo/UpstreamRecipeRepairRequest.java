package com.morningtider.spk.upstream.vo;

/**
 * 将管理员选定的失败日志片段用于候选配方修复。
 */
public record UpstreamRecipeRepairRequest(String taskId,
    String commitSha,
    String provider,
    String excerpt) {}
