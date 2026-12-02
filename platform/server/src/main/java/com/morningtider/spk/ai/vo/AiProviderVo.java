package com.morningtider.spk.ai.vo;

/**
 * 管理端可见的模型服务摘要。
 */
public record AiProviderVo(
    String name,
    String model,
    boolean credentialConfigured
) {}
