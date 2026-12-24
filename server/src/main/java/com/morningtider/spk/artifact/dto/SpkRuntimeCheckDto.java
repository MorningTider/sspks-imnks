package com.morningtider.spk.artifact.dto;

/**
 * 实机验证结果与采样证据。旧记录不含设备信息。
 */
public record SpkRuntimeCheckDto(String sha256,
    String firmware,
    String result,
    String notes,
    String actor,
    String checkedAt,
    String deviceId,
    String model,
    String architecture,
    Long sampledAt,
    String installedVersion,
    String packageStatus,
    String channel) {}
