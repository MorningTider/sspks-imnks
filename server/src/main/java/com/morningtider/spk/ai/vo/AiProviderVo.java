package com.morningtider.spk.ai.vo;

import com.morningtider.spk.ai.dto.AiProviderDto;

/**
 * 管理端可见的模型服务摘要。
 */
public record AiProviderVo(String name,
    String model,
    String baseUrl,
    int timeoutSeconds,
    boolean enabled,
    boolean credentialConfigured,
    boolean publicModelCatalog,
    String protocol) {
    /**
     * 将服务摘要转换为管理端响应。
     *
     * @param provider 服务摘要
     * @return 服务名称、模型与凭证配置状态
     */
    public static AiProviderVo from(AiProviderDto provider) {
        return new AiProviderVo(provider.name(),
            provider.model(),
            provider.baseUrl(),
            provider.timeoutSeconds(),
            provider.enabled(),
            provider.credentialConfigured(),
            provider.publicModelCatalog(),
            provider.protocol());
    }
}
