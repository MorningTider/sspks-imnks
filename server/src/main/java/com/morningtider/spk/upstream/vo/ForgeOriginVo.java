package com.morningtider.spk.upstream.vo;

import com.morningtider.spk.upstream.dto.ForgeOriginDto;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.PositiveOrZero;

/** 平台允许查询的 Git 主机及其公开发行协议。 */
public record ForgeOriginVo(@NotBlank String origin,
    @NotBlank String provider,
    @PositiveOrZero long revision) {
    /** 转为管理端显示项。 */
    public static ForgeOriginVo from(ForgeOriginDto item) {
        return new ForgeOriginVo(item.origin(),
            item.provider(),
            item.revision());
    }
}
