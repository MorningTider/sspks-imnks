package com.morningtider.spk.artifact.vo;

import com.fasterxml.jackson.databind.JsonNode;
import com.morningtider.spk.artifact.component.BindingParameters.Field;
import com.morningtider.spk.artifact.dto.BindingDetail;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;
import java.util.List;

/**
 * 页面只接触批准可管理的字段和审计摘要。
 */
public record BindingDetailVo(String packageId,
    long activeRevision,
    long latestRevision,
    List<BindingDetail.History> history,
    List<Field> fields,
    JsonNode values) {
    /**
     * 以最新修订作为写入前提。
     */
    public record Draft(@Min(1) long revision, @NotNull JsonNode values) {}

    /**
     * 创建历史副本时也必须确认最新修订。
     */
    public record Restore(@Min(1) long revision) {}

    /**
     * 转为管理员响应。
     *
     * @param detail 安装规则的参数版本
     * @return 页面所需字段
     */
    public static BindingDetailVo from(BindingDetail detail) {
        return new BindingDetailVo(detail.packageId(),
            detail.activeRevision(),
            detail.latestRevision(),
            detail.history(),
            detail.fields(),
            detail.values());
    }
}
