package com.morningtider.spk.artifact.dto;

/**
 * 管理员提交的验收信息。选定设备后，设备和套件状态由服务端填充。
 */
public record SpkRuntimeCheckInputDto(String sha256,
    String firmware,
    String result,
    String notes,
    String actor,
    String deviceId,
    Long sampledAt) {}
