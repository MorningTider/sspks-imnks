package com.morningtider.spk.build.dto;

import java.util.List;
import java.util.Map;

/** 随任务冻结执行镜像、可信取件目录和项目依赖约束。 */
public record BuildEnvironmentPlan(long revision,
    boolean enabled,
    String baseImage,
    List<String> candidates,
    boolean generate,
    Catalog catalog) {
    /** 官方目录内的稳定版本，按架构固定到子清单。 */
    public record Release(String tool,
        String version,
        String tag,
        String image) {}

    /** 来源只对应已批准 ID。工具和系统库仅接受声明，不能提供执行脚本。 */
    public record Catalog(Map<String, String> sources,
        Map<String, String> requirements,
        boolean allowUpgrade,
        boolean autoResolve,
        boolean adaptDockerfile,
        boolean trialBuild,
        List<Release> resolved,
        String scope) {
        /** 早期策略没有自动目录授权。 */
        public Catalog(Map<String, String> sources,
            Map<String, String> requirements,
            boolean allowUpgrade) {
            this(sources,
                requirements,
                allowUpgrade,
                false,
                false,
                false,
                List.of(),
                null);
        }

        /** 仅平台可以附加授权范围内的版本。 */
        public Catalog snapshot(Map<String, String> permitted,
            List<Release> rows,
            String identity) {
            return new Catalog(permitted,
                requirements,
                allowUpgrade,
                autoResolve,
                adaptDockerfile,
                trialBuild,
                rows,
                identity);
        }

        /** 未配置的字段兼容只使用本机镜像的历史快照。 */
        public Catalog {
            resolved = resolved == null ? List.of() : List.copyOf(resolved);
            if (sources == null) sources = Map.of();
            if (requirements == null) requirements = Map.of();
        }
    }

    /** 旧版授权不允许远程取件或更新工具锁。 */
    public BuildEnvironmentPlan(long revision,
        boolean enabled,
        String baseImage,
        List<String> candidates,
        boolean generate) {
        this(revision, enabled, baseImage, candidates, generate, null);
    }

    /** 未授权的项目保持原有执行约束。 */
    public static BuildEnvironmentPlan disabled() {
        return new BuildEnvironmentPlan(0, false, "", List.of(), false);
    }
}
