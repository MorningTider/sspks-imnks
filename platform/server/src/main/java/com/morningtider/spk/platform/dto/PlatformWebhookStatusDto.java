package com.morningtider.spk.platform.dto;

import java.util.List;

/**
 * 当前通知渠道及近期投递结果，不含地址和凭证。
 */
public record PlatformWebhookStatusDto(boolean enabled,
    List<String> categories,
    List<Delivery> deliveries) {
    /**
     * 供管理员排查的单次事件投递摘要。
     */
    public record Delivery(String eventId,
        String category,
        String state,
        int attempts,
        Integer lastStatus,
        Long nextAttempt,
        long occurredAt) {}
}
