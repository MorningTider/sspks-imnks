package com.morningtider.spk.build.entity;

import lombok.Data;

/** 主机级策略与跨调度周期的时间戳，时间均取自服务端。 */
@Data
public class WorkerPoolDo {

    private String pool;
    private String hostId;
    private long lastSeen;
    private long revision;
    private String mode;
    private int fixed;
    private int minimum;
    private int maximum;
    private int scaleUpSeconds;
    private int idleSeconds;
    private int cooldownSeconds;
    private long demandSince;
    private long changedAt;
    private String reason;
    private int scaleUpCooldownSeconds;
    private int startupTimeoutSeconds;
    private int startupRetries;
    private int cacheLimitMiB;
    private int cacheRetentionDays;
    private long starts;
    private long startupFailures;
    private long startupMillis;
    private long recoveries;
    private long destroyed;
    private long queueCount;
    private long queueMillis;
    private Long cleanupPending;
    private Long containersRemoved;
    private Long directoriesRemoved;
    private Long cacheBytesRemoved;
    private Long cacheHits;
    private Long cacheMisses;
    private Long cleanupErrors;

    /** 存活或正在排空的真实执行实例，不读取凭证。 */
    public record Instance(String name,
        Integer pid,
        boolean retiring,
        long lastBusy,
        long createdAt,
        int failures,
        long retryAt,
        long startedAt,
        long retiringAt,
        boolean warned,
        boolean replacement) {}

    /** 有界的主机负载历史。缺少测量的字段为 null。 */
    public record Trend(long at,
        Integer cpuPercent,
        Long availableBytes,
        Long freeBytes,
        Long dockerUsedBytes,
        int running,
        int busy) {}

    /** 仅用于内部认证。 */
    public record Credential(String pool, String passwordHash) {}

    /** 供管理员回溯最近的操作和调度原因。 */
    public record Event(long at, String action, String detail) {}
}
