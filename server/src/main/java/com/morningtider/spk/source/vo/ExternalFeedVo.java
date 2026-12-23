package com.morningtider.spk.source.vo;

import com.morningtider.spk.source.dto.ExternalFeedDto;
import com.morningtider.spk.source.dto.FeedAdapterDto;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.util.List;

/** 管理端公开直连设置，确认仅对本次保存有效。 */
public record ExternalFeedVo(@NotNull Boolean enabled,
    @NotNull @Min(1) @Max(999) Integer priority,
    @NotNull @Size(max = 2000) List<String> allowIds,
    @NotNull @Size(max = 2000) List<String> denyIds,
    @NotNull Boolean fallback,
    @NotNull String revision,
    boolean confirmed,
    FeedAdapterDto adapter) {
    /** 从保存结果生成响应。 */
    public static ExternalFeedVo from(ExternalFeedDto rule) {
        return new ExternalFeedVo(rule.enabled(),
            rule.priority(),
            rule.allowIds(),
            rule.denyIds(),
            rule.fallback(),
            rule.revision(),
            false,
            rule.adapter());
    }

    /** 转换为经过参数检查的服务配置。 */
    public ExternalFeedDto toDto() {
        return new ExternalFeedDto(enabled,
            priority,
            allowIds,
            denyIds,
            fallback,
            revision,
            adapter);
    }
}
