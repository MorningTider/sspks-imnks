package com.morningtider.spk.platform.dto;

import com.fasterxml.jackson.annotation.JsonIgnore;
import jakarta.validation.Valid;
import jakarta.validation.constraints.AssertTrue;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/** 无人值守策略。环境按值复制到配方，避免影响已审批修订。 */
public record AutomationSettings(@Min(1) @Max(10080) int queueMinutes,
    @Min(0) @Max(5) int scheduleRetries,
    @Min(0) @Max(1440) int retryMinutes,
    @Min(1) @Max(5) int transferAttempts,
    @Min(1) @Max(900) int transferDelaySeconds,
    @NotNull
    @Size(max = 100)
    List<@NotNull @Pattern(regexp = "[a-zA-Z0-9][a-zA-Z0-9._-]{0,127}") String> protectedIds,
    @NotNull @Size(max = 50) List<@NotNull @Valid Environment> environments,
    @Min(0) long revision,
    @Valid RuntimePolicy runtime,
    @Valid ServicePolicy services,
    @Min(1) @Max(16) Integer maxConcurrentBuilds) {
    /** 兼容升级前尚未配置运行参数的策略。 */
    public AutomationSettings {
        if (maxConcurrentBuilds == null) maxConcurrentBuilds = 1;
        if (services == null) services = ServicePolicy.defaults();
        if (runtime == null) runtime = RuntimePolicy.defaults();
    }

    /** 修订号由数据库分配。 */
    public AutomationSettings atRevision(long value) {
        return new AutomationSettings(queueMinutes,
            scheduleRetries,
            retryMinutes,
            transferAttempts,
            transferDelaySeconds,
            protectedIds,
            environments,
            value,
            runtime,
            services,
            maxConcurrentBuilds);
    }

    /** 默认单机队列允许等待多个长构建。 */
    public static AutomationSettings defaults() {
        return new AutomationSettings(180,
            2,
            5,
            3,
            30,
            List.of(),
            List.of(),
            0,
            RuntimePolicy.defaults(),
            ServicePolicy.defaults(),
            1);
    }

    /** 环境名称在选择器中唯一。 */
    @JsonIgnore
    @AssertTrue(message = "环境名称不能重复")
    public boolean isUnique() {
        return (environments == null ||
            environments
                .stream()
                .filter(Objects::nonNull)
                .map(Environment::name)
                .distinct()
                .count() == environments.size());
    }

    /** 绑定固定镜像与可选离线依赖，保留 Worker 的资源和网络隔离上限。 */
    public record Environment(@NotNull
        @Pattern(regexp = "[^\\p{Cntrl}\\s][^\\p{Cntrl}]{0,47}")
        String name,
        @NotNull
        @Pattern(regexp = "shell|buildkit-shell|python-script|maven|npm|pnpm|python|test-shell|compose")
        String executor,
        @NotNull
        @Pattern(regexp = "([a-z0-9][a-z0-9./:_-]{0,240}@)?sha256:[0-9a-f]{64}")
        String image,
        @Pattern(regexp = "[a-f0-9]{64}|") String dependency,
        @Min(1) @Max(3600) Integer timeoutSeconds,
        @Min(10) @Max(100) Integer cpuPercent,
        @Min(64) @Max(1024) Integer memoryMiB,
        @Min(16) @Max(128) Integer pids,
        @Min(8) @Max(256) Integer tmpMiB,
        @Min(1) @Max(512) Integer fileMiB,
        @Size(max = 20)
        Map<
            @Pattern(regexp = "[a-z][a-z0-9_-]{0,24}") String,
            @NotNull @Pattern(regexp = "[0-9]{1,8}([.][0-9]{1,8}){0,3}") String
        > tools,
        @Pattern(regexp = "linux/(arm64|amd64)|") String platform) {
        /** 已有环境不自动推测包含的工具版本。 */
        public Environment(String name,
            String executor,
            String image,
            String dependency,
            Integer timeoutSeconds,
            Integer cpuPercent,
            Integer memoryMiB,
            Integer pids,
            Integer tmpMiB,
            Integer fileMiB) {
            this(name,
                executor,
                image,
                dependency,
                timeoutSeconds,
                cpuPercent,
                memoryMiB,
                pids,
                tmpMiB,
                fileMiB,
                null,
                null);
        }
    }
}
