package com.morningtider.spk.ai.entity;

/**
 * 持久化的 AI 配方模型策略。
 */
public record AiRecipePolicyDo(String providerOrder,
    int dailyCalls,
    int maxOutputTokens) {}
