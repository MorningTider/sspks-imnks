package com.morningtider.spk.build.vo;

import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.PositiveOrZero;
import jakarta.validation.constraints.Size;

/**
 * 管理页面只接收公开站点和可选的下载域名，核验和切换都按标识及修订操作。
 */
public record ToolchainMirrorVo(String id,
    String host,
    String cdn,
    long revision) {
    /** 标识在登记后固定，首次保存时修订必须为零。 */
    public record Save(@NotNull @Pattern(regexp = "[a-zA-Z0-9_-]{1,64}") String id,
        @NotNull @Size(max = 261) String url,
        @Size(max = 253) String cdn,
        @NotNull @PositiveOrZero Long revision) {}

    /** 只能移除刚刚查看的修订。 */
    public record Remove(@NotNull @Pattern(regexp = "[a-zA-Z0-9_-]{1,64}") String id,
        @NotNull @Positive Long revision) {}
}
