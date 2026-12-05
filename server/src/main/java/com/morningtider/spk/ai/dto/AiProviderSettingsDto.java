package com.morningtider.spk.ai.dto;

/**
 * 管理员提交的服务设置与可选替换凭证。
 */
public record AiProviderSettingsDto(String baseUrl,
    String model,
    Integer timeoutSeconds,
    Boolean enabled,
    String apiKey,
    String protocol) {
    @Override
    public String toString() {
        return "AiProviderSettingsDto";
    }
}
