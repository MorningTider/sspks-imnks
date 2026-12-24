package com.morningtider.spk.device.vo;

/**
 * 只在签发时返回一次的配对码。
 */
public record DeviceAgentPairVo(String code, long expiresAt) {
    @Override
    public String toString() {
        return "设备一次性配对码（已隐藏）";
    }
}
