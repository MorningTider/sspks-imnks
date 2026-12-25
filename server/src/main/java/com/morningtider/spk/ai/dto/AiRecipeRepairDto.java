package com.morningtider.spk.ai.dto;

import java.util.List;

/**
 * 失败构建的一次候选修复和变更范围。
 */
public record AiRecipeRepairDto(AiRecipeSuggestionDto suggestion,
    String originalRevisionId,
    List<String> changedFields,
    int remaining,
    String repairId) {}
