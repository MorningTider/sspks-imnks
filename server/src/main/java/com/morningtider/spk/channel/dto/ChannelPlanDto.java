package com.morningtider.spk.channel.dto;

import java.util.List;

/**
 * 操作预览或应用结果。令牌仅在签发时以完整地址返回一次。
 */
public record ChannelPlanDto(String fingerprint,
    boolean canApply,
    List<Change> devices) {
    /** 单台设备上当前或预期的渠道选择。 */
    public record Pin(String deviceId,
        String deviceName,
        String groupName,
        String channel,
        String artifactId,
        String version,
        String sha256,
        boolean paused,
        String previousVersion,
        long updatedAt,
        String actor,
        String policy,
        int failureThreshold,
        String certificateSha256,
        String lastAction) {}

    /** 单台设备的变化和阻断原因。 */
    public record Change(String deviceId,
        String deviceName,
        String groupName,
        Pin before,
        Pin after,
        String problem,
        String url) {}
}
