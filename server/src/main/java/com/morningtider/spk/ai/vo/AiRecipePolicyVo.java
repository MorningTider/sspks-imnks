package com.morningtider.spk.ai.vo;

import java.util.List;

/**
 * 项目的配方模型备用顺序和调用预算。
 */
public record AiRecipePolicyVo(List<String> providers,
    int dailyCalls,
    int maxOutputTokens) {}
