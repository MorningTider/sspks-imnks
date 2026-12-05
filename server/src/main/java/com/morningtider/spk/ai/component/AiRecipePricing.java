package com.morningtider.spk.ai.component;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.morningtider.spk.ai.dto.AiRecipeCallDto;
import com.morningtider.spk.ai.dto.AiRecipeUsageDto.Estimate;
import com.morningtider.spk.ai.exception.AiErrorCode;
import com.morningtider.spk.ai.exception.AiException;
import jakarta.annotation.PostConstruct;
import jakarta.annotation.Resource;
import java.math.BigDecimal;
import java.util.Currency;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * 根据已报告用量和平台配置的每百万令牌单价估算费用。
 */
@Component
public class AiRecipePricing {

    @Resource
    private ObjectMapper objectMapper;

    @Value("${SPK_AI_RECIPE_RATES:[]}")
    private String configuredRates;

    private Map<Key, Rate> rates = Map.of();

    /**
     * 校验部署提供的费率，确保同一服务和模型只有一条配置。
     */
    @PostConstruct
    public void load() {
        try {
            List<Rate> entries = objectMapper
                .readerForListOf(Rate.class)
                .with(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
                .readValue(configuredRates);
            if (entries == null) {
                throw new AiException(AiErrorCode.AI_RECIPE_RATES_INVALID);
            }
            Map<Key, Rate> parsed = new HashMap<>();
            for (Rate rate : entries) {
                if (rate == null ||
                    rate.provider() == null ||
                    rate.provider().isBlank() ||
                    rate.model() == null ||
                    rate.model().isBlank() ||
                    rate.currency() == null ||
                    !validPrice(rate.inputPerMillion()) ||
                    !validPrice(rate.outputPerMillion())) {
                    throw new AiException(AiErrorCode.AI_RECIPE_RATES_INVALID);
                }
                Currency.getInstance(rate.currency());
                if (parsed.putIfAbsent(new Key(rate.provider(), rate.model()),
                        rate) != null) {
                    throw new AiException(AiErrorCode.AI_RECIPE_RATES_INVALID);
                }
            }
            rates = Map.copyOf(parsed);
        } catch (JsonProcessingException | IllegalArgumentException exception) {
            throw new AiException(AiErrorCode.AI_RECIPE_RATES_INVALID,
                exception);
        }
    }

    /**
     * 用输入和输出的实际令牌数量计算一条费用估算。
     *
     * @param call 已保存的调用及用量
     * @return 匹配费率且用量完整时的费用，否则为空
     */
    public Estimate estimate(AiRecipeCallDto call) {
        Rate rate = rates.get(new Key(call.provider(), call.model()));
        if (rate == null ||
            call.promptTokens() == null ||
            call.completionTokens() == null) {
            return null;
        }
        BigDecimal input = rate
            .inputPerMillion()
            .multiply(BigDecimal.valueOf(call.promptTokens()));
        BigDecimal output = rate
            .outputPerMillion()
            .multiply(BigDecimal.valueOf(call.completionTokens()));
        return new Estimate(rate.currency(),
            input
                .add(output)
                .movePointLeft(6)
                .stripTrailingZeros()
                .toPlainString());
    }

    private boolean validPrice(BigDecimal value) {
        return (value != null &&
            value.signum() >= 0 &&
            value.scale() >= -6 &&
            value.scale() <= 12 &&
            value.precision() <= 18);
    }

    private record Key(String provider, String model) {}

    private record Rate(String provider,
        String model,
        String currency,
        BigDecimal inputPerMillion,
        BigDecimal outputPerMillion) {}
}
