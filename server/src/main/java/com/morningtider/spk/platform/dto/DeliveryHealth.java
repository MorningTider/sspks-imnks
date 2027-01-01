package com.morningtider.spk.platform.dto;

import java.util.List;

/** 同一统计窗口内的检查轮次、项目、制品和受管执行器。 */
public record DeliveryHealth(long since,
    long capturedAt,
    String revision,
    String jarSha256,
    List<Project> projects,
    List<Pool> pools,
    List<Hold> holds,
    List<Incident> incidents,
    List<Alert> alerts,
    List<Version> versions) {
    /**
     * 当前上游版本、历史最高引用与已发布套件版本各自独立，缺少证据时保留空值。
     */
    public record Version(String project,
        String name,
        String currentRef,
        String highestRef,
        String publishedVersion,
        String status,
        String reason,
        Long checkedAt) {}

    /** 调度检查和运行分别计数，避免跳过或补试被误解为构建失败。 */
    public record Project(String id,
        String name,
        int checks,
        int retried,
        int recovered,
        int automaticChecks,
        int automaticRecovered,
        int unresolved,
        int pending,
        Long lastChecked,
        Long lastGood,
        String outcome,
        String reason,
        Long nextRetry,
        int runs,
        int succeeded,
        int failed,
        int published,
        int buildFailures,
        boolean scheduled,
        boolean adapts,
        int approvals,
        Long releaseMillis) {}

    /** 受管实例池心跳和启动时的版本。 */
    public record Pool(String name,
        long lastSeen,
        String mode,
        String revision,
        String manifest) {}

    /** 待核对的候选变化，不暴露仓库凭证或 URL。 */
    public record Hold(String project,
        String name,
        String token,
        String reason,
        String previousRef,
        String previousSha,
        String currentRef,
        String currentSha,
        long observedAt) {}

    /** 按项目、入口和相同故障合并未恢复的连续检查。 */
    public record Alert(String project,
        String name,
        String entry,
        String reason,
        long firstAt,
        long lastAt,
        int occurrences) {}

    /** 每一轮检查只显示末次结果，保留运行和制品链接。 */
    public record Incident(String project,
        String name,
        String entry,
        long checkedAt,
        int attempts,
        String outcome,
        String reason,
        String run,
        String state,
        String artifact,
        String releaseState,
        int approvals) {}
}
