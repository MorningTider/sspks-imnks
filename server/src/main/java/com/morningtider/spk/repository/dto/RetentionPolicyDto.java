package com.morningtider.spk.repository.dto;

import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.databind.JsonNode;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;

/**
 * 预览和保存共用的策略参数。启用开关和可填零的数量必须明确传入。
 */
public record RetentionPolicyDto(@NotNull Boolean enabled,
    @NotNull @Min(0) @Max(100) Integer keepHistory,
    @NotNull @Min(0) @Max(3650) Integer minimumAgeDays,
    @NotNull
    @Pattern(regexp = "(?:[01][0-9]|2[0-3]):[0-5][0-9]")
    String dailyTime) {
    /**
     * 禁止将数字当成开关或把小数截断成更短的保护期。类型错误交给非空校验处理。
     */
    @JsonCreator
    private static RetentionPolicyDto fromJson(@JsonProperty("enabled") JsonNode enabled,
        @JsonProperty("keepHistory") JsonNode keepHistory,
        @JsonProperty("minimumAgeDays") JsonNode minimumAgeDays,
        @JsonProperty("dailyTime") JsonNode dailyTime) {
        return new RetentionPolicyDto(enabled != null && enabled.isBoolean()
                ? enabled.booleanValue()
                : null,
            integer(keepHistory),
            integer(minimumAgeDays),
            dailyTime == null ? null : dailyTime.textValue());
    }

    private static Integer integer(JsonNode value) {
        return value != null &&
            value.isIntegralNumber() &&
            value.canConvertToInt()
            ? value.intValue()
            : null;
    }
}
