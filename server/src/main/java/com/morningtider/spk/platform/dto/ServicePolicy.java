package com.morningtider.spk.platform.dto;

import com.fasterxml.jackson.annotation.JsonIgnore;
import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.core.JsonToken;
import com.fasterxml.jackson.databind.DeserializationContext;
import com.fasterxml.jackson.databind.JsonDeserializer;
import com.fasterxml.jackson.databind.annotation.JsonDeserialize;
import jakarta.validation.Valid;
import jakarta.validation.constraints.AssertTrue;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.io.IOException;
import java.math.BigDecimal;
import java.time.DateTimeException;
import java.time.ZoneId;
import java.util.Currency;
import java.util.List;
import java.util.Set;
import org.springframework.scheduling.support.CronExpression;

/**
 * 可修订的运行策略。连接仅引用部署授权的标识，未覆盖的计价与触发器继承部署值。
 */
public record ServicePolicy(@Min(1) @Max(30) int smtpConnect,
    @Min(1) @Max(30) int smtpIo,
    @Min(1) @Max(60) int webhookSeconds,
    @Min(1) @Max(5) int maxDeliveries,
    @Min(1) @Max(3600) int firstDelay,
    @Min(1) @Max(86400) int laterDelay,
    @Min(1) @Max(120) int httpSeconds,
    @Min(1) @Max(60) int mcpSeconds,
    @Min(1) @Max(120) int catalogSeconds,
    @Min(1) @Max(900) int packageSeconds,
    @Size(max = 128) String upstreamCron,
    @Size(max = 128) String catalogCron,
    @Size(max = 80) String zone,
    @NotNull
    @Size(max = 100)
    Set<@NotNull @Pattern(regexp = "[a-zA-Z0-9_-]{1,64}") String> disabledHttp,
    @Size(max = 64) String gitProxy,
    @Size(max = 64) String githubProxy,
    @Size(max = 64) String toolchainProxy,
    @Size(max = 64) String imageMirror,
    @Size(max = 64) String dependencyProxy,
    @Size(max = 64) String externalProxy,
    @Size(max = 200) List<@NotNull @Valid Rate> rates,
    @Size(max = 500) List<@NotNull @Valid Budget> budgets,
    @Pattern(regexp = "[a-f0-9-]{36}") String githubCredentialId,
    @Min(5)
    @Max(180)
    @JsonDeserialize(using = TimeoutSeconds.class)
    Integer githubTimeoutSeconds,
    @Size(max = 5)
    @JsonDeserialize(contentUsing = GatewayId.class)
    List<@NotNull @Pattern(regexp = "[a-zA-Z0-9_-]{1,64}") String> githubFallbackProxies) {
    /** GitHub API 旧配置和独立客户端的默认查询秒数。 */
    public static final int DEFAULT_GITHUB_TIMEOUT = 45;

    /** 旧部署读取时补齐默认值，保存时保留之前的设置。 */
    public Integer githubTimeoutSeconds() {
        return githubTimeoutSeconds == null
            ? DEFAULT_GITHUB_TIMEOUT
            : githubTimeoutSeconds;
    }

    /** 只有明确选择的代理可以作为备用，空列表表示关闭自动切换。 */
    public List<String> githubFallbackProxies() {
        return githubFallbackProxies == null
            ? List.of()
            : githubFallbackProxies;
    }

    /** 兼容旧工作台省略字段。显式提交空列表会撤销旧的备用出口。 */
    ServicePolicy inheritGithub(ServicePolicy previous) {
        if (githubTimeoutSeconds != null && githubFallbackProxies != null) return this;
        return new ServicePolicy(smtpConnect,
            smtpIo,
            webhookSeconds,
            maxDeliveries,
            firstDelay,
            laterDelay,
            httpSeconds,
            mcpSeconds,
            catalogSeconds,
            packageSeconds,
            upstreamCron,
            catalogCron,
            zone,
            disabledHttp,
            gitProxy,
            githubProxy,
            toolchainProxy,
            imageMirror,
            dependencyProxy,
            externalProxy,
            rates,
            budgets,
            githubCredentialId,
            githubTimeoutSeconds == null
                ? previous.githubTimeoutSeconds()
                : githubTimeoutSeconds,
            githubFallbackProxies == null
                ? previous.githubFallbackProxies()
                : githubFallbackProxies);
    }

    /** 超时只收整数秒，禁止自动截断小数。 */
    public static final class TimeoutSeconds extends JsonDeserializer<Integer> {

        @Override
        public Integer deserialize(JsonParser parser,
            DeserializationContext context) throws IOException {
            if (!parser.hasToken(JsonToken.VALUE_NUMBER_INT)) return context.reportInputMismatch(Integer.class,
                "GitHub 查询超时必须为整数秒");
            return parser.getIntValue();
        }
    }

    /** 只接受已登记代理的字符串标识，防止布尔值、数字被自动转换成同名代理。 */
    public static final class GatewayId extends JsonDeserializer<String> {

        @Override
        public String deserialize(JsonParser parser,
            DeserializationContext context) throws IOException {
            if (!parser.hasToken(JsonToken.VALUE_STRING)) return context.reportInputMismatch(String.class,
                "GitHub 备用出口必须使用代理标识");
            return parser.getText();
        }
    }

    /** 与原部署中各客户端的缺省值一致。 */
    public static ServicePolicy defaults() {
        return new ServicePolicy(3,
            5,
            8,
            3,
            30,
            120,
            15,
            8,
            15,
            600,
            null,
            null,
            null,
            Set.of(),
            null,
            null,
            null,
            null,
            null,
            null,
            null,
            null,
            null,
            DEFAULT_GITHUB_TIMEOUT,
            List.of());
    }

    /** 公共依赖镜像的直连限制与代理选择共用此判断。 */
    @JsonIgnore
    public boolean usesDependencyProxy() {
        return dependencyProxy != null && !"@direct".equals(dependencyProxy);
    }

    /** 每百万输入、输出令牌的单价。 */
    public record Rate(@NotBlank @Size(max = 128) String provider,
        @NotBlank @Size(max = 200) String model,
        @NotBlank String currency,
        @NotNull BigDecimal inputPerMillion,
        @NotNull BigDecimal outputPerMillion) {}

    /** 按 UTC 自然日核算费用。 */
    public record Budget(@NotNull @Pattern(regexp = "[A-Za-z0-9_.-]{1,128}") String projectId,
        @NotBlank String currency,
        @NotNull BigDecimal amount) {}

    private static boolean validMoney(BigDecimal amount) {
        return (amount != null &&
            amount.signum() >= 0 &&
            amount.precision() <= 18 &&
            amount.scale() >= -6 &&
            amount.scale() <= 12);
    }

    private static boolean validCurrency(String value) {
        return value != null && Currency.getInstance(value) != null;
    }

    private static boolean validCron(String value) {
        return (value == null ||
            "-".equals(value) ||
            CronExpression.isValidExpression(value));
    }

    /** 保存前统一检查触发器、结算单位、金额和组合键。 */
    @JsonIgnore
    @AssertTrue(message = "请检查时区、六段定时表达式、币种、金额或重复的模型和项目")
    public boolean isValidPolicy() {
        try {
            if (zone != null) ZoneId.of(zone);
            if (!validCron(upstreamCron) || !validCron(catalogCron)) return false;
            if (rates != null &&
                (rates
                    .stream()
                    .anyMatch(r ->
                            r == null ||
                            r.provider() == null ||
                            r.model() == null ||
                            !validCurrency(r.currency()) ||
                            !validMoney(r.inputPerMillion()) ||
                            !validMoney(r.outputPerMillion())) ||
                    rates
                        .stream()
                        .map(r -> List.of(r.provider(), r.model()))
                        .distinct()
                        .count() != rates.size())) return false;
            return (budgets == null ||
                (budgets
                    .stream()
                    .allMatch(b ->
                            b != null &&
                            validCurrency(b.currency()) &&
                            validMoney(b.amount()) &&
                            b.amount().signum() > 0) &&
                    budgets
                        .stream()
                        .map(Budget::projectId)
                        .distinct()
                        .count() == budgets.size()));
        } catch (IllegalArgumentException | DateTimeException e) {
            return false;
        }
    }
}
