package com.morningtider.spk.ai.component;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.morningtider.spk.ai.dto.AiRecipeCallDto;
import com.morningtider.spk.ai.dto.AiRecipeUsageDto.Estimate;
import com.morningtider.spk.ai.exception.AiErrorCode;
import com.morningtider.spk.ai.exception.AiException;
import com.morningtider.spk.platform.dto.ServicePolicy;
import com.morningtider.spk.platform.service.PlatformSettingsService;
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
    private PlatformSettingsService platformPolicy;

    private ServicePolicy options() {
        return platformPolicy == null
            ? ServicePolicy.defaults()
            : platformPolicy.automation().services();
    }

    @Resource
    private ObjectMapper objectMapper;

    @Value("${SPK_AI_RECIPE_RATES:[]}")
    private String configuredRates;

    @Value("${SPK_AI_RECIPE_DAILY_BUDGETS:[]}")
    private String configuredDailyBudgets;

    private Map<Key, Rate> rates = Map.of();
    private Map<String, DailyBudget> dailyBudgets = Map.of();

    /**
     * 校验部署提供的费率和项目每日费用阈值。
     */
    @PostConstruct
    public void load() {
        rates = loadRates();
        dailyBudgets = loadDailyBudgets();
    }

    private Map<Key, Rate> loadRates() {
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
            return Map.copyOf(parsed);
        } catch (JsonProcessingException | IllegalArgumentException exception) {
            throw new AiException(AiErrorCode.AI_RECIPE_RATES_INVALID,
                exception);
        }
    }

    private Map<String, DailyBudget> loadDailyBudgets() {
        try {
            List<DailyBudget> entries = objectMapper
                .readerForListOf(DailyBudget.class)
                .with(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
                .readValue(configuredDailyBudgets);
            if (entries == null) {
                throw new AiException(AiErrorCode.AI_RECIPE_FEE_BUDGET_INVALID);
            }
            Map<String, DailyBudget> parsed = new HashMap<>();
            for (DailyBudget entry : entries) {
                if (entry == null ||
                    entry.projectId() == null ||
                    !entry.projectId().matches("[A-Za-z0-9_.-]{1,128}") ||
                    entry.currency() == null ||
                    !validPrice(entry.amount()) ||
                    entry.amount().signum() == 0) {
                    throw new AiException(AiErrorCode.AI_RECIPE_FEE_BUDGET_INVALID);
                }
                Currency.getInstance(entry.currency());
                if (parsed.putIfAbsent(entry.projectId(), entry) != null) {
                    throw new AiException(AiErrorCode.AI_RECIPE_FEE_BUDGET_INVALID);
                }
            }
            return Map.copyOf(parsed);
        } catch (JsonProcessingException | IllegalArgumentException exception) {
            throw new AiException(AiErrorCode.AI_RECIPE_FEE_BUDGET_INVALID,
                exception);
        }
    }

    private Map<Key, Rate> activeRates() {
        List<ServicePolicy.Rate> overrides = options().rates();
        if (overrides == null) return rates;
        Map<Key, Rate> result = new HashMap<>();
        for (ServicePolicy.Rate r : overrides)
            result.put(new Key(r.provider(), r.model()),
                new Rate(r.provider(),
                    r.model(),
                    r.currency(),
                    r.inputPerMillion(),
                    r.outputPerMillion()));
        return result;
    }

    /** 供管理员查看部署基线，无模型凭据。 */
    public List<ServicePolicy.Rate> baselineRates() {
        return rates
            .values()
            .stream()
            .map(r ->
                new ServicePolicy.Rate(r.provider(),
                    r.model(),
                    r.currency(),
                    r.inputPerMillion(),
                    r.outputPerMillion()))
            .toList();
    }

    /** 原有项目预算只读，变更在新修订生效。 */
    public List<DailyBudget> baselineBudgets() {
        return List.copyOf(dailyBudgets.values());
    }

    /**
     * 读取项目配置的每日估算费用阈值。
     *
     * @param project 项目标识
     * @return 项目配置，未启用费用阈值时为空
     */
    public DailyBudget dailyBudget(String project) {
        List<ServicePolicy.Budget> overrides = options().budgets();
        if (overrides == null) return dailyBudgets.get(project);
        return overrides
            .stream()
            .filter(b -> b.projectId().equals(project))
            .map(b -> new DailyBudget(project, b.currency(), b.amount()))
            .findFirst()
            .orElse(null);
    }

    /**
     * 检查已记录用量和当前模型单价，决定是否可以发起下一次调用。
     *
     * @param budget 项目费用阈值与币种
     * @param next 本次准备调用的模型
     * @param previous UTC 当日此前发起的调用
     * @throws AiException 当日费用已达阈值或无法核算
     */
    public void checkDailyBudget(DailyBudget budget,
        AiRecipeCallDto next,
        List<AiRecipeCallDto> previous) {
        Map<Key, Rate> active = activeRates();
        Rate nextRate = active.get(new Key(next.provider(), next.model()));
        if (nextRate == null || !budget.currency().equals(nextRate.currency())) {
            throw new AiException(AiErrorCode.AI_RECIPE_FEE_UNAVAILABLE);
        }
        BigDecimal total = BigDecimal.ZERO;
        for (AiRecipeCallDto call : previous) {
            Estimate cost = estimate(call, active);
            if (cost == null || !budget.currency().equals(cost.currency())) {
                throw new AiException(AiErrorCode.AI_RECIPE_FEE_UNAVAILABLE);
            }
            total = total.add(new BigDecimal(cost.amount()));
        }
        if (total.compareTo(budget.amount()) >= 0) {
            throw new AiException(AiErrorCode.AI_RECIPE_FEE_LIMIT_REACHED);
        }
    }

    /**
     * 用输入和输出的实际令牌数量计算一条费用估算。
     *
     * @param call 已保存的调用及用量
     * @return 匹配费率且用量完整时的费用，否则为空
     */
    public Estimate estimate(AiRecipeCallDto call) {
        return estimate(call, activeRates());
    }

    private Estimate estimate(AiRecipeCallDto call, Map<Key, Rate> active) {
        Rate rate = active.get(new Key(call.provider(), call.model()));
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

    /**
     * 按 UTC 日结算的项目费用阈值。
     */
    public record DailyBudget(String projectId,
        String currency,
        BigDecimal amount) {}
}
