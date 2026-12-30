package com.morningtider.spk.platform.dto;

import com.fasterxml.jackson.annotation.JsonIgnore;
import com.fasterxml.jackson.annotation.JsonInclude;
import jakarta.validation.constraints.AssertTrue;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.Null;
import jakarta.validation.constraints.Pattern;
import java.util.HashSet;
import java.util.List;

/**
 * 资源拉取策略。配置层只提供要覆盖的字段，任务领取时得到完整的生效值。
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record ResourceFetchSettings(@Min(1) @Max(900) Integer timeoutSeconds,
    @Min(1) @Max(900) Integer lowSpeedSeconds,
    @Min(1) @Max(5) Integer maxAttempts,
    Boolean archiveFallback,
    @Min(1) @Max(900) Integer archiveTimeoutSeconds,
    Boolean cacheEnabled,
    @Min(128) @Max(1048576) Integer cacheMaxMiB,
    Boolean incremental,
    Boolean batchEnabled,
    @Min(1) @Max(1000) Integer batchSize,
    @Min(1) @Max(16) Integer concurrency,
    Boolean adaptive,
    Boolean resume,
    @Pattern(regexp = "exponential|fixed") String backoff,
    List<String> strategies,
    @Null WorkerRoutes network) {
    /** 执行端只收到部署授权标识，不收到地址。项目和节点禁止覆盖。 */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record WorkerRoutes(String git,
        String github,
        String dependency,
        String imageMirror,
        String catalog) {
        /** 兼容旧部署的租约，网络配置继续由本地环境提供。 */
        public WorkerRoutes(String git,
            String github,
            String dependency,
            String imageMirror) {
            this(git, github, dependency, imageMirror, null);
        }
    }

    /** 领取时冻结平台出口，旧策略不增加任何字段。 */
    public ResourceFetchSettings routed(WorkerRoutes routes) {
        if (routes.git() == null &&
            routes.github() == null &&
            routes.dependency() == null &&
            routes.imageMirror() == null &&
            routes.catalog() == null) {
            if (network == null) return this;
            routes = null;
        }
        return new ResourceFetchSettings(timeoutSeconds,
            lowSpeedSeconds,
            maxAttempts,
            archiveFallback,
            archiveTimeoutSeconds,
            cacheEnabled,
            cacheMaxMiB,
            incremental,
            batchEnabled,
            batchSize,
            concurrency,
            adaptive,
            resume,
            backoff,
            strategies,
            routes);
    }

    private static final List<String> STRATEGIES = List.of("local-cache",
        "git-fetch",
        "git-batch-fetch",
        "source-archive");

    /**
     * 返回新安装或恢复继承后使用的内置值。
     *
     * @return 完整策略
     */
    public static ResourceFetchSettings defaults() {
        return new ResourceFetchSettings(600,
            90,
            3,
            true,
            420,
            true,
            4096,
            true,
            true,
            180,
            4,
            true,
            true,
            "exponential",
            STRATEGIES,
            null);
    }

    /**
     * Git 直连不可删除，缓存只允许置于开头，归档只允许作为末尾回退。
     *
     * @return 策略顺序是否合法
     */
    @JsonIgnore
    @AssertTrue(message = "策略需包含 git-fetch 且不能重复，缓存应放在首位，归档应放在末位")
    public boolean isStrategyOrderValid() {
        return (strategies == null ||
            (strategies.size() <= STRATEGIES.size() &&
                strategies
                    .stream()
                    .allMatch(value -> value != null && STRATEGIES.contains(value)) &&
                new HashSet<>(strategies).size() == strategies.size() &&
                strategies.contains("git-fetch") &&
                strategies.indexOf("local-cache") <= 0 &&
                (!strategies.contains("source-archive") ||
                    "source-archive".equals(strategies.getLast()))));
    }

    /**
     * 提取已合并策略中与旧配置表对应的五个字段。
     *
     * @return 兼容的 Git 拉取设置
     */
    public GitFetchSettings git() {
        return new GitFetchSettings(timeoutSeconds,
            lowSpeedSeconds,
            maxAttempts,
            archiveFallback,
            archiveTimeoutSeconds);
    }

    /**
     * 旧版 Worker 只认识归档开关。当管理员从执行顺序移除归档时，同步禁用回退。
     *
     * @return 限定了归档许可的旧协议策略
     */
    public GitFetchSettings workerGit() {
        return new GitFetchSettings(timeoutSeconds,
            lowSpeedSeconds,
            maxAttempts,
            archiveFallback && strategies.contains("source-archive"),
            archiveTimeoutSeconds);
    }
}
