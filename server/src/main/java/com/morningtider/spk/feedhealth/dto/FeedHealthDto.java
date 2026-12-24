package com.morningtider.spk.feedhealth.dto;

import java.util.List;

/**
 * 巡检设置与可安全展示的最近一次报告。
 */
public record FeedHealthDto(String revision,
    String model,
    int intervalMinutes,
    boolean running,
    Report report) {
    /** 持久化异常的套件版本及失败类型。 */
    public record Issue(String packageId, String version, String reason) {}

    /** 以毫秒表示时间与耗时。没有完整下载时不会报告 MD5 通过。 */
    public record Report(long checkedAt,
        Long lastSuccessAt,
        Long fetchedAt,
        long elapsedMs,
        String directory,
        int total,
        int valid,
        int candidates,
        int invalidDigests,
        int invalidLinks,
        int duplicates,
        List<String> duplicateIds,
        String sampledId,
        String sample,
        int failureCount,
        List<Issue> failures,
        boolean alert) {}
}
