package com.morningtider.spk.device.dto;

/**
 * 仅供写入，凭证为 null 时沿用，空串时清除。
 */
public record DeviceInputDto(String name,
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
    String secret) {
    @Override
    public String toString() {
        return "设备连接配置（凭证已隐藏）";
    }
}
