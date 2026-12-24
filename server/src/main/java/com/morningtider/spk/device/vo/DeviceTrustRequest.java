package com.morningtider.spk.device.vo;

/**
 * 管理员从其他可信渠道核对的主机指纹。
 */
public record DeviceTrustRequest(String fingerprint) {}
