package com.morningtider.spk.verification.vo;

import com.fasterxml.jackson.databind.JsonNode;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.PositiveOrZero;
import jakarta.validation.constraints.Size;

/**
 * 管理端验收操作。手工重跑不能覆盖已保存的计划。
 */
public final class VerificationRequest {

    private VerificationRequest() {}

    /**
     * 保存项目策略。
     */
    public record Save(@NotNull @PositiveOrZero Long revision,
        @NotNull JsonNode policy,
        @Valid TemplateReference template) {}

    /** 固定引用，未提供时保存独立项目策略。 */
    public record TemplateReference(@NotBlank @Size(max = 64) String id,
        @NotNull @Positive Long revision) {}

    /** 只接收配置内容，审批人和审批状态由平台生成。 */
    public record TemplateDraft(@NotNull @PositiveOrZero Long revision,
        @NotBlank @Size(max = 100) String name,
        @NotNull JsonNode policy) {}

    /**
     * 对已关联的项目安装包预览待保存策略。
     */
    public record Preview(@NotNull @PositiveOrZero Long revision,
        @NotNull JsonNode policy,
        @NotBlank @Size(max = 64) String artifactId) {}

    /**
     * 依据项目的生效策略发起隔离重跑。
     */
    public record Run(@NotNull @PositiveOrZero Long revision,
        @NotBlank @Size(max = 64) String artifactId) {}
}
