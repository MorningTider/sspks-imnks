package com.morningtider.spk.platform.vo;

import java.util.List;

/**
 * Webhook 通道配置，令牌仅写入。
 */
public record PlatformWebhookChannelRequest(String name,
    String url,
    List<String> categories,
    boolean enabled,
    String token) {
    @Override
    public String toString() {
        return "PlatformWebhookChannelRequest";
    }
}
