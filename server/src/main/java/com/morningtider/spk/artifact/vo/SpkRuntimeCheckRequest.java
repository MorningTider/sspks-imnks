package com.morningtider.spk.artifact.vo;

/**
 * 管理员提交的实机验证结果。
 */
public record SpkRuntimeCheckRequest(String sha256,
    String firmware,
    String result,
    String notes,
    String deviceId,
    Long sampledAt) {}
