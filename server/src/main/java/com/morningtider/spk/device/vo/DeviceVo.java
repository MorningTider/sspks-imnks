package com.morningtider.spk.device.vo;

/**
 * 设备配置和最近一次采集信息，无凭证及密文。
 */
public record DeviceVo(String id,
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
    String acceptanceChannel,
    DeviceSnapshotVo snapshot) {}
