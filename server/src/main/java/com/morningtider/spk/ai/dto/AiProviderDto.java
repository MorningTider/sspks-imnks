package com.morningtider.spk.ai.dto;

import java.util.List;

/**
 * AI 服务及凭证配置状态摘要。
 */
public record AiProviderDto(String name,
    String model,
    String baseUrl,
    int timeoutSeconds,
    boolean enabled,
    boolean credentialConfigured,
    boolean publicModelCatalog,
    String protocol,
    List<String> models) {}
