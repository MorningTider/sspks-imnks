package com.morningtider.spk.device.dto;

import java.time.Duration;

/**
 * 设备配置和最近一次采集信息，无凭证及密文。
 */
public record DeviceDto(String id,
    String name,
    String environment,
    String groupName,
    String host,
    String fallbackHost,
    Integer port,
    String username,
    String authType,
    Integer timeoutSeconds,
    Boolean enabled,
    Integer syncMinutes,
    boolean credentialConfigured,
    String fingerprint,
    Long lastSyncAt,
    Long lastAttemptAt,
    String status,
    String error,
    String connectedHost,
    Long elapsedMs,
    DeviceSnapshotDto snapshot,
    long revision) {
    /**
     * 签发验收源和提交实机记录都要求使用五分钟内的在线快照。
     *
     * @param now 当前时间戳，毫秒
     * @return 是否可用于本次验收
     */
    public boolean freshForAcceptance(long now) {
        return (Boolean.TRUE.equals(enabled) &&
            "ONLINE".equals(status) &&
            snapshot != null &&
            lastSyncAt != null &&
            lastSyncAt >= now - Duration.ofMinutes(5).toMillis() &&
            lastSyncAt <= now);
    }
}
