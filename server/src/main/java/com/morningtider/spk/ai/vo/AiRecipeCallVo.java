package com.morningtider.spk.ai.vo;

import com.morningtider.spk.ai.dto.AiRecipeCallDto;
import com.morningtider.spk.ai.dto.AiRecipeUsageDto;

/**
 * 单次候选配方模型调用的状态和用量。
 */
public record AiRecipeCallVo(String id,
    String commitSha,
    String provider,
    String model,
    long startedAt,
    long elapsedMillis,
    String status,
    String errorCode,
    Long promptTokens,
    Long completionTokens,
    CostEstimate estimatedCost) {
    /**
     * 将调用及费用估算转换为管理端响应。
     *
     * @param usage 调用记录和可用的费用估算
     * @return 调用详情
     */
    public static AiRecipeCallVo from(AiRecipeUsageDto usage) {
        AiRecipeCallDto call = usage.call();
        AiRecipeUsageDto.Estimate estimate = usage.estimate();
        return new AiRecipeCallVo(call.id(),
            call.commitSha(),
            call.provider(),
            call.model(),
            call.startedAt(),
            call.elapsedMillis(),
            call.status(),
            call.errorCode(),
            call.promptTokens(),
            call.completionTokens(),
            estimate == null
                ? null
                : new CostEstimate(estimate.currency(), estimate.amount()));
    }

    /**
     * 管理端显示的币种及小数金额。
     */
    public record CostEstimate(String currency, String amount) {}
}
