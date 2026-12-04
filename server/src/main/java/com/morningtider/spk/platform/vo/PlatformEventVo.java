package com.morningtider.spk.platform.vo;

/**
 * 管理员可查看的事件摘要。
 */
public record PlatformEventVo(String id,
    String category,
    String subject,
    String outcome,
    String errorCode,
    long occurredAt,
    boolean read) {}
