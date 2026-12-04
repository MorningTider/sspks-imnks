package com.morningtider.spk.platform.dto;

/**
 * 外部通知公开的事件字段。
 */
public record PlatformWebhookEventDto(String id,
    String category,
    String subjectId,
    String outcome,
    String errorCode,
    long occurredAt) {}
