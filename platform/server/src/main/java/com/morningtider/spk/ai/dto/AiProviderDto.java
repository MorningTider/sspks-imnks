package com.morningtider.spk.ai.dto;

/**
 * AI 服务及凭证配置状态摘要。
 */
public record AiProviderDto(
    String name,
    String model,
    boolean credentialConfigured
) {}
