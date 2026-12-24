package com.morningtider.spk.artifact.vo;

/**
 * 实机验证结果、产物摘要及登记时的设备采样证据。
 */
public record SpkRuntimeCheckVo(String sha256,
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
