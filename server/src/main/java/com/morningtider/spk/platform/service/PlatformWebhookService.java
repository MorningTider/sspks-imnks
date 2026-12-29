package com.morningtider.spk.platform.service;

import com.morningtider.spk.platform.dto.PlatformWebhookEventDto;
import com.morningtider.spk.platform.dto.PlatformWebhookStatusDto;

/**
 * 将匹配订阅的事件加入可重试的 Webhook 队列。
 */
public interface PlatformWebhookService {
    /**
     * 按当前通道投递已到期的平台事件。
     */
    void deliverPending();

    /**
     * 仅为已配置并订阅该类别的接收方登记通知。
     *
     * @param event 对外事件摘要
     */
    void enqueue(PlatformWebhookEventDto event);

    /**
     * 返回当前接收方的订阅与投递记录。
     *
     * @return 通知渠道状态
     */
    PlatformWebhookStatusDto status();

    /**
     * 查询管理台配置的通道。
     *
     * @param id 通道标识
     * @return 通道状态
     */
    PlatformWebhookStatusDto status(String id);
}
