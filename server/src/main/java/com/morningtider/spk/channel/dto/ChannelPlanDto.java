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
        String lastAction,
        Guard guard) {}

    /** 仅在已保存的受保护订阅中展示。缺反馈既不代表通过也不计入异常。 */
    public record Guard(String feedback,
        int threshold,
        int members,
        int failed,
        int unknown) {}

    /** 单台设备的变化和阻断原因。 */
    public record Change(String deviceId,
        String deviceName,
        String groupName,
        Pin before,
        Pin after,
        String problem,
        String url) {}
}
