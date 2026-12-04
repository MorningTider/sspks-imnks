package com.morningtider.spk.ai.dto;

/**
 * 单次候选配方模型调用的状态和用量。
 */
public record AiRecipeCallDto(String id,
    String commitSha,
    String provider,
    String model,
    long startedAt,
    long elapsedMillis,
    String status,
    String errorCode,
    Long promptTokens,
    Long completionTokens) {}
