package com.morningtider.spk.upstream.dto;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

/**
 * 创建只检测公开 GitHub 版本的日历任务，不接受可执行步骤或凭证。
 */
public record UpstreamMonitorDto(@NotBlank @Size(max = 120) String name,
    @NotBlank @Size(max = 255) String repository,
    @NotNull @Pattern(regexp = "RELEASE|LATEST_TAG") String source,
    @Size(max = 80) String prefix,
    @Size(max = 128) String assetPattern,
    @NotNull @Min(0) @Max(59) Integer minute) {}
