package com.morningtider.spk.ai.dto;

/**
 * 构建配方调用记录及按配置单价计算的费用。
 */
public record AiRecipeUsageDto(AiRecipeCallDto call, Estimate estimate) {
    /**
     * 以配置币种和精确的十进制金额表示费用估算。
     */
    public record Estimate(String currency, String amount) {}
}
