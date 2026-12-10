package com.morningtider.spk.platform.dto;

import com.fasterxml.jackson.annotation.JsonIgnore;
import jakarta.validation.constraints.AssertTrue;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;

/** 管理员配置的 Git 拉取策略，在 Worker 领取任务时生效。 */
public record GitFetchSettings(@Min(1) @Max(900) int timeoutSeconds,
    @Min(1) @Max(900) int lowSpeedSeconds,
    @Min(1) @Max(5) int maxAttempts,
    @NotNull Boolean archiveFallback,
    @Min(1) @Max(900) int archiveTimeoutSeconds) {
    /** Git 重试共享时限，且总预算须给后续构建预留时间。 */
    @JsonIgnore
    @AssertTrue(message = "低速等待不能超过 Git 时限，启用归档时两个时限合计不能超过 1020 秒")
    public boolean isTimeBudgetValid() {
        return (lowSpeedSeconds <= timeoutSeconds &&
            (!Boolean.TRUE.equals(archiveFallback) ||
                timeoutSeconds + archiveTimeoutSeconds <= 1020));
    }
}
