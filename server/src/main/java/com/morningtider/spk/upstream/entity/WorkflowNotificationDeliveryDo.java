package com.morningtider.spk.upstream.entity;

import lombok.Data;

/**
 * 一次流程通知及其当前投递状态。
 */
@Data
public class WorkflowNotificationDeliveryDo {

    private String id;
    private String runId;
    private String eventType;
    private String connection;
    private String payload;
    private String state;
    private int attempts;
    private int attemptLimit;
    private long availableAt;
    private Long updatedAt;
    private String resultCode;
}
