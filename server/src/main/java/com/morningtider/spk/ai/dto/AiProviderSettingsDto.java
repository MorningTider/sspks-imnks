package com.morningtider.spk.ai.dto;

import java.util.List;

/**
 * 管理员提交的服务设置与可选替换凭证。
 */
public record AiProviderSettingsDto(String baseUrl,
    String model,
    Integer timeoutSeconds,
    Boolean enabled,
    String apiKey,
    String protocol,
    List<String> models) {
    public AiProviderSettingsDto(String baseUrl,
        String model,
        Integer timeoutSeconds,
        Boolean enabled,
        String apiKey,
        String protocol) {
        this(baseUrl, model, timeoutSeconds, enabled, apiKey, protocol, null);
    }

    @Override
    public String toString() {
        return "AiProviderSettingsDto";
    }
}
