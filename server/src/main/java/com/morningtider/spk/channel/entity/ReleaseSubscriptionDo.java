package com.morningtider.spk.channel.entity;

import lombok.Data;

/**
 * 一份设备订阅的制品和授权信息。摘要不映射到管理员响应中的订阅凭据。
 */
@Data
public class ReleaseSubscriptionDo {

    private String deviceId;
    private String packageId;
    private String tokenHash;
    private String boundGroup;
    private String model;
    private String architecture;
    private String channel;
    private String artifactId;
    private String sha256;
    private String previousChannel;
    private String previousId;
    private String previousSha256;
    private boolean paused;
    private String actor;
    private long updatedAt;
    private String revision;
    private String version;
    private String previousVersion;
    private String certificateSha256;
    private String policy = "OFF";
    private int failureThreshold = 1;
    private String batchId;
    private long startedAt;
    private String lastAction;
}
