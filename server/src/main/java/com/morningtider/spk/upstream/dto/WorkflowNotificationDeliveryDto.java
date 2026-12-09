package com.morningtider.spk.upstream.dto;

/**
 * 通知队列中可对运行详情公开的投递记录。
 */
public record WorkflowNotificationDeliveryDto(String id,
    String eventType,
    String connection,
    String state,
    int attempts,
    Long updatedAt,
    WorkflowNotificationResult diagnostic) {}
