package com.morningtider.spk.build.dto;

import com.morningtider.spk.build.dto.BuildEnvironmentDto.Check;
import com.morningtider.spk.build.dto.BuildEnvironmentDto.Resources;
import com.morningtider.spk.build.entity.WorkerPoolDo.Event;
import com.morningtider.spk.build.entity.WorkerPoolDo.Trend;
import java.util.List;

/** 主机调度视图，不携带认证信息。 */
public record WorkerPoolDto(String pool,
    String hostId,
    long lastSeen,
    int capacity,
    Resources resources,
    String targetPlatform,
    List<String> enabled,
    List<Member> members,
    String reason,
    Policy policy,
    List<Event> events,
    Stats stats,
    List<Trend> trend) {
    /** 进程为空时处于创建或退出确认阶段。 */
    public record Member(String name,
        Integer pid,
        boolean busy,
        int failures,
        long retryAt) {}

    /** 计时数据使用毫秒，主机管理器未上报的统计项为空。 */
    public record Stats(long starts,
        long startupFailures,
        Long averageStartupMillis,
        Long averageQueueMillis,
        long recoveries,
        long destroyed,
        Long cleanupPending,
        Long containersRemoved,
        Long directoriesRemoved,
        Long cacheBytesRemoved,
        Long cacheHits,
        Long cacheMisses,
        Long cleanupErrors) {}

    /** 主机应维持的身份集合及共享缓存预算。 */
    public record Plan(List<String> enabled,
        int cacheLimitMiB,
        int cacheRetentionDays) {}

    /** 常驻下限、扩容上限及稳定窗口。 */
    public record Policy(long revision,
        String mode,
        int fixed,
        int minimum,
        int maximum,
        int scaleUpSeconds,
        int idleSeconds,
        int cooldownSeconds,
        Integer scaleUpCooldownSeconds,
        Integer startupTimeoutSeconds,
        Integer startupRetries,
        Integer cacheLimitMiB,
        Integer cacheRetentionDays) {}

    /** 由管理进程独立上报，允许没有任何运行实例。 */
    public record Report(String hostId,
        String processes,
        Check check,
        BuildCapacity capacity,
        int schema,
        boolean offlineImages,
        boolean pythonWheels,
        WorkerPoolMetrics metrics) {}
}
