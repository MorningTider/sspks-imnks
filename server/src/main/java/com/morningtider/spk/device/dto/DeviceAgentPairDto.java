package com.morningtider.spk.device.dto;

/**
 * 只在签发时返回一次的配对码。
 */
public record DeviceAgentPairDto(String code, long expiresAt) {
    @Override
    public String toString() {
        return "设备一次性配对码（已隐藏）";
    }
}
