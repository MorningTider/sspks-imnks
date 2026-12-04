package com.morningtider.spk.platform.vo;

import java.util.List;

/**
 * 管理台的 Webhook 订阅和投递诊断信息。
 */
public record PlatformWebhookStatusVo(boolean enabled,
    List<String> categories,
    List<Delivery> deliveries) {
    /**
     * 一条事件的投递状态。
     */
    public record Delivery(String eventId,
        String category,
        String state,
        int attempts,
        Integer lastStatus,
        Long nextAttempt,
        long occurredAt) {}
}
