package com.morningtider.spk.device.dto;

/**
 * 只完成 SSH 密钥交换并核对主机身份的结果。
 */
public record DeviceProbeDto(String host,
    String fingerprint,
    long elapsedMs,
    boolean trusted) {}
