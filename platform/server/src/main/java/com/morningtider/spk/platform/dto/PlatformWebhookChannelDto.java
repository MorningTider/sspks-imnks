package com.morningtider.spk.platform.dto;

import java.util.List;

/**
 * Webhook 通道及订阅类别，令牌仅返回配置状态。
 */
public record PlatformWebhookChannelDto(String id,
    String name,
    String url,
    List<String> categories,
    boolean enabled,
    boolean hasToken) {}
