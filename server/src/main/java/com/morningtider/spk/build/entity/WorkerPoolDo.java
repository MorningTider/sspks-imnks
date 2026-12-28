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

    /** 存活或正在排空的真实执行实例，不读取凭证。 */
    public record Instance(String name,
        Integer pid,
        boolean retiring,
        long lastBusy) {}

    /** 仅用于内部认证。 */
    public record Credential(String pool, String passwordHash) {}

    /** 供管理员回溯最近的操作和调度原因。 */
    public record Event(long at, String action, String detail) {}
}
