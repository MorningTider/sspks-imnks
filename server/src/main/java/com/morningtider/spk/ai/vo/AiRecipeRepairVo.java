package com.morningtider.spk.ai.vo;

import java.util.List;

/**
 * 管理端查看的候选修复及待审核字段。
 */
public record AiRecipeRepairVo(AiRecipeSuggestionVo suggestion,
    String originalRevisionId,
    List<String> changedFields,
    int remaining,
    String repairId) {}
