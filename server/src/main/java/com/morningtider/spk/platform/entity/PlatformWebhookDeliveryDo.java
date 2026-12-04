package com.morningtider.spk.platform.entity;

import lombok.Data;

/**
 * 保存可重试的通知及当前投递状态。
 */
@Data
public class PlatformWebhookDeliveryDo {

    private String eventId;
    private String sourceEventId;
    private String payload;
    private int attempts;
}
