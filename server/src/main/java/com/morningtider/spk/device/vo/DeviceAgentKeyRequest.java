package com.morningtider.spk.device.vo;

/**
 * Agent 在设备侧生成的下一把令牌的摘要。
 */
public record DeviceAgentKeyRequest(String nextDigest) {
    @Override
    public String toString() {
        return "Agent 令牌更新请求";
    }
}
