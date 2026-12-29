package com.morningtider.spk.build.support;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.morningtider.spk.artifact.support.SpkDependency;
import com.morningtider.spk.artifact.support.SpkVersion;
import java.io.IOException;
import java.io.InputStream;
import java.util.List;

/**
 * 前后端使用同一份 Compose 运行时最低要求。该策略用于创建配方，已审批的 INFO 不随策略变化而改写。
 */
public record ComposePolicy(String packageId, String minimumBuild) {
    public static final ComposePolicy RUNTIME = load();

    private static ComposePolicy load() {
        try (InputStream input = ComposePolicy.class.getResourceAsStream("/compose-policy.json")) {
            ComposePolicy policy = new ObjectMapper().readValue(input,
                ComposePolicy.class);
            if (!policy
                    .packageId()
                    .matches("[A-Za-z0-9_][A-Za-z0-9_.-]{0,127}") ||
                !policy.minimumBuild().matches("[1-9][0-9]{0,95}")) {
                throw new IllegalStateException("Compose 运行时依赖策略无效");
            }
            return policy;
        } catch (IOException failure) {
            throw new IllegalStateException("无法读取 Compose 运行时依赖策略",
                failure);
        }
    }

    /**
     * 允许项目提高运行时下限，拒绝同名重复声明，避免 DSM 和平台选择不同的约束。
     *
     * @param dependencies 已解析的安装依赖
     * @return 是否仅有一条满足最低要求的运行时声明
     */
    public boolean accepts(List<SpkDependency> dependencies) {
        List<SpkDependency> managers = dependencies
            .stream()
            .filter(item -> packageId.equals(item.id()))
            .toList();
        return (managers.size() == 1 &&
            ">=".equals(managers.getFirst().operator()) &&
            SpkVersion.compare(managers.getFirst().version(), minimumBuild) >= 0);
    }
}
