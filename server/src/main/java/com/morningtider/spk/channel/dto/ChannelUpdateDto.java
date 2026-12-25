package com.morningtider.spk.channel.dto;

import java.util.List;

/**
 * 明确选择的设备与设备组取并集，提交时重新核对预览。
 */
public record ChannelUpdateDto(String packageId,
    Action action,
    String channel,
    String artifactId,
    List<String> deviceIds,
    List<String> groupNames,
    String fingerprint,
    String policy,
    int failureThreshold,
    String certificateSha256) {
    /** 订阅允许执行的管理动作。 */
    public enum Action {
        ASSIGN,
        PAUSE,
        RESUME,
        ROLLBACK,
        ROTATE,
        BIND,
        UNBIND,
        REVOKE,
    }
}
