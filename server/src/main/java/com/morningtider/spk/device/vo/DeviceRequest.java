package com.morningtider.spk.device.vo;

import com.fasterxml.jackson.annotation.JsonProperty;

/**
 * 新增和编辑设备的请求，禁止回显凭证。
 */
public record DeviceRequest(String name,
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
    @JsonProperty(access = JsonProperty.Access.WRITE_ONLY) String secret) {
    @Override
    public String toString() {
        return "设备连接配置（凭证已隐藏）";
    }
}
