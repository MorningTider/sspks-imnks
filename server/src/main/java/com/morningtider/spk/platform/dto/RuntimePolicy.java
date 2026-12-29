package com.morningtider.spk.platform.dto;

import com.fasterxml.jackson.annotation.JsonIgnore;
import com.morningtider.spk.artifact.support.DsmCompatibility;
import jakarta.validation.Valid;
import jakarta.validation.constraints.AssertTrue;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.util.List;
import java.util.Set;

/** 平台可调参数。空的资源额度沿用部署上限。 */
public record RuntimePolicy(@Min(60) @Max(3600) Integer buildSeconds,
    @Min(1) @Max(16) Integer clientGiB,
    @Min(1) @Max(64) Integer builderGiB,
    @Min(1) @Max(2) Integer builderCpus,
    @Min(16) @Max(512) Integer builderPids,
    @Min(16) @Max(128) Integer containerPids,
    @Min(1) @Max(3650) Integer recoveryDays,
    @Min(1) @Max(3650) Integer logDays,
    @Pattern(regexp = "[^\\p{Cntrl}\"\\\\]{1,80}") String publisher,
    @Min(1) @Max(60) int connectSeconds,
    @Min(1) @Max(300) int readSeconds,
    @Min(1) @Max(900) int fileSeconds,
    @Min(1) @Max(3600) int batchSeconds,
    @NotNull @Size(max = 100) List<@NotNull @Valid Route> routes,
    @Valid WarningLimits warnings,
    @Pattern(regexp = "7[.][0-9]{1,2}(?:[.][0-9]{1,2})?-[0-9]{5,8}")
    String acceptanceFirmware) {
    /** 兼容未保存监控阈值的历史修订。 */
    public RuntimePolicy {
        if (warnings == null) warnings = new WarningLimits(10, 3, 3);
    }

    /** 排队和调度延迟、连续构建失败、缓存磁盘空间。 */
    public record WarningLimits(@Min(1) @Max(1440) int overdueMinutes,
        @Min(2) @Max(50) int consecutiveFailures,
        @Min(2) @Max(1024) int cacheFreeGiB) {}

    /** 仅可用于锁文件的公共源。 */
    public static final Set<String> PUBLIC_ORIGINS = Set.of("https://registry.npmjs.org",
        "https://files.pythonhosted.org");

    /** 镜像保留上游路径，凭证严格按实际目标绑定。 */
    public record Route(@NotBlank @Size(max = 64) String name,
        @NotBlank @Size(max = 255) String source,
        @NotBlank @Size(max = 255) String destination,
        boolean enabled) {}

    /** 保持原有超时和源站设置。 */
    public static RuntimePolicy defaults() {
        return new RuntimePolicy(null,
            null,
            null,
            null,
            null,
            null,
            null,
            null,
            null,
            5,
            5,
            90,
            480,
            List.of(),
            null,
            null);
    }

    /** 静态目标最低支持 DSM 7。 */
    @AssertTrue(message = "目标固件须为 DSM 7，最低 7.0-40000")
    @JsonIgnore
    public boolean isFirmwareSupported() {
        return (acceptanceFirmware == null ||
            (acceptanceFirmware.startsWith("7.") &&
                DsmCompatibility.supportedMinimum(acceptanceFirmware)));
    }

    /** 单文件和整批共用剩余时间。 */
    @AssertTrue(message = "请检查发布者和下载时限，连接和读取不得超过单文件时限，单文件不得超过整批时限")
    @JsonIgnore
    public boolean isConsistent() {
        return ((publisher == null || !publisher.isBlank()) &&
            connectSeconds <= fileSeconds &&
            readSeconds <= fileSeconds &&
            fileSeconds <= batchSeconds);
    }

    /** 不向 Worker 传递平台连接和凭据。 */
    public record ExecutionBudget(long revision,
        int buildSeconds,
        Integer clientGiB,
        Integer builderGiB,
        Integer builderCpus,
        Integer builderPids,
        Integer containerPids) {}

    /** 固定本次领取使用的额度。 */
    public ExecutionBudget budget(long revision, int limit) {
        return new ExecutionBudget(revision,
            buildSeconds == null ? limit : buildSeconds,
            clientGiB,
            builderGiB,
            builderCpus,
            builderPids,
            containerPids);
    }
}
