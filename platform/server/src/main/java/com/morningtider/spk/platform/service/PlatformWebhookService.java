package com.morningtider.spk.platform.service;

import com.morningtider.spk.platform.dto.PlatformWebhookEventDto;

/**
 * 将匹配订阅的事件加入可重试的 Webhook 队列。
 */
public interface PlatformWebhookService {
    /**
     * 仅为已配置并订阅该类别的接收方登记通知。
     *
     * @param event 对外事件摘要
     */
    void enqueue(PlatformWebhookEventDto event);
}
