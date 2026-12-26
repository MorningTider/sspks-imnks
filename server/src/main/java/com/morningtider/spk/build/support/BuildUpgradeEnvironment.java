package com.morningtider.spk.build.support;

import java.net.URI;
import java.nio.file.Path;
import java.util.Map;

/**
 * 为本机构建及成品包升级验收提供相同的发布基线位置。
 */
public final class BuildUpgradeEnvironment {

    private BuildUpgradeEnvironment() {}

    /**
     * 根据平台配置填充验收路径，保留部署时显式指定的数据根目录。
     *
     * @param environment 已按白名单过滤的本机进程环境
     * @param storage 安装包存储目录
     * @param datasource 平台数据源连接地址
     */
    public static void configure(Map<String, String> environment,
        Path storage,
        String datasource) {
        if (storage != null) {
            Path directory = storage.toAbsolutePath().normalize();
            environment.put("SPK_UPGRADE_ARTIFACTS", directory.toString());
            if (directory.getParent() != null) environment.putIfAbsent("SPK_UPGRADE_DATA_ROOT",
                directory.getParent().toString());
        }
        if (datasource != null && datasource.startsWith("jdbc:sqlite:")) {
            String location = datasource
                .substring("jdbc:sqlite:".length())
                .split("[?]", 2)[0];
            if (location.startsWith("file:")) location = URI.create(location).getSchemeSpecificPart();
            if (!location.isBlank() && !":memory:".equals(location)) {
                environment.put("SPK_UPGRADE_DATABASE",
                    Path.of(location).toAbsolutePath().normalize().toString());
            }
        }
    }
}
