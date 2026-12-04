package com.morningtider.spk.ai.dto;

/**
 * 面向人工检查的 AI 配方建议。
 */
public record AiRecipeSuggestionDto(String model,
    String deploymentMode,
    String template,
    String workDirectory,
    String artifactPath,
    String packageInfo,
    String serviceScript,
    String summary) {}
