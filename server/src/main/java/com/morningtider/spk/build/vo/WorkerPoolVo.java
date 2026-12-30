package com.morningtider.spk.build.vo;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.morningtider.spk.build.dto.BuildEnvironmentDto.Resources;
import com.morningtider.spk.build.dto.WorkerPoolDto;
import com.morningtider.spk.build.dto.WorkerPoolDto.Policy;
import com.morningtider.spk.build.entity.WorkerPoolDo.Trend;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import java.util.List;

/** 管理端的实例策略、生命周期和变更记录。 */
public record WorkerPoolVo(String pool,
    String hostId,
    long lastSeen,
    int capacity,
    Resources resources,
    String targetPlatform,
    List<String> enabled,
    List<WorkerPoolDto.Member> members,
    String reason,
    Settings policy,
    List<Change> events,
    WorkerPoolDto.Stats stats,
    List<Trend> trend) {
    /** 供主机对齐的目标清单，销毁的身份不会复用。 */
    public record Plan(List<String> enabled,
        int cacheLimitMiB,
        int cacheRetentionDays,
        @JsonInclude(JsonInclude.Include.NON_NULL)
        BuildImageLifecycleVo.Command dockerReclaim) {}

    /** 不含凭证的变更摘要。 */
    public record Change(long at, String action, String detail) {}

    /** 配置中的时间单位为秒。 */
    public record Settings(@Min(0) long revision,
        @NotNull @Pattern(regexp = "AUTO|FIXED|DRAIN") String mode,
        @Min(0) @Max(16) int fixed,
        @Min(0) @Max(16) int minimum,
        @Min(1) @Max(16) int maximum,
        @Min(5) @Max(3600) int scaleUpSeconds,
        @Min(30) @Max(86400) int idleSeconds,
        @Min(5) @Max(3600) int cooldownSeconds,
        @Min(5) @Max(3600) Integer scaleUpCooldownSeconds,
        @Min(10) @Max(3600) Integer startupTimeoutSeconds,
        @Min(0) @Max(10) Integer startupRetries,
        @Min(256) @Max(1048576) Integer cacheLimitMiB,
        @Min(1) @Max(365) Integer cacheRetentionDays) {
        /** 转换管理员输入。 */
        public Policy dto() {
            return new Policy(revision,
                mode,
                fixed,
                minimum,
                maximum,
                scaleUpSeconds,
                idleSeconds,
                cooldownSeconds,
                scaleUpCooldownSeconds,
                startupTimeoutSeconds,
                startupRetries,
                cacheLimitMiB,
                cacheRetentionDays);
        }

        /** 回传平台已保存的修订。 */
        public static Settings from(Policy p) {
            return new Settings(p.revision(),
                p.mode(),
                p.fixed(),
                p.minimum(),
                p.maximum(),
                p.scaleUpSeconds(),
                p.idleSeconds(),
                p.cooldownSeconds(),
                p.scaleUpCooldownSeconds(),
                p.startupTimeoutSeconds(),
                p.startupRetries(),
                p.cacheLimitMiB(),
                p.cacheRetentionDays());
        }
    }

    /** 映射控制台详情。 */
    public static WorkerPoolVo from(WorkerPoolDto dto) {
        return new WorkerPoolVo(dto.pool(),
            dto.hostId(),
            dto.lastSeen(),
            dto.capacity(),
            dto.resources(),
            dto.targetPlatform(),
            dto.enabled(),
            dto.members(),
            dto.reason(),
            Settings.from(dto.policy()),
            dto
                .events()
                .stream()
                .map(e -> new Change(e.at(), e.action(), e.detail()))
                .toList(),
            dto.stats(),
            dto.trend());
    }
}
