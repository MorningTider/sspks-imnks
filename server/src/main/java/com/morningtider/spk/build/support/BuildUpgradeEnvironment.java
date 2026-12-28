package com.morningtider.spk.build.support;

import java.net.URI;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.List;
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
     * @param configDirectory 与审批服务相同的部署配置，仅从受信设置注入
     */
    public static void configure(Map<String, String> environment,
        Path storage,
        String datasource,
        String configDirectory) {
        // 验收配置属于平台工具，禁止从项目脚本、参数或任务载荷中读取。
        if (configDirectory == null || configDirectory.isEmpty()) {
            environment.remove("SPK_ACCEPTANCE_CONFIG");
        } else {
            environment.put("SPK_ACCEPTANCE_CONFIG", configDirectory);
        }
        if (System.getProperty("os.name").startsWith("Mac")) {
            configureDocker(environment,
                Path.of("/var/run/docker.sock"),
                Path.of(System.getProperty("user.home"),
                    ".docker/run/docker.sock"),
                List.of(Path.of("/Applications/Docker.app/Contents/Resources/bin"),
                    Path.of("/usr/local/bin"),
                    Path.of("/opt/homebrew/bin")));
        }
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

    // launchd 默认只有系统路径，保留已配置的命令优先级和连接地址。
    static void configureDocker(Map<String, String> environment,
        Path system,
        Path desktop,
        List<Path> bins) {
        String path = environment.getOrDefault("PATH",
            "/usr/bin:/bin:/usr/sbin:/sbin");
        List<String> current = List.of(path.split(":"));
        for (Path directory : bins) {
            Path docker = directory.resolve("docker");
            if (Files.isRegularFile(docker) && Files.isExecutable(docker)) {
                if (!current.contains(directory.toString())) environment.put("PATH",
                    path + ":" + directory);
                break;
            }
        }
        if (!environment.containsKey("DOCKER_HOST") &&
            !Files.exists(system) &&
            Files.exists(desktop, LinkOption.NOFOLLOW_LINKS) &&
            !Files.isSymbolicLink(desktop)) {
            environment.put("DOCKER_HOST", "unix://" + desktop);
        }
    }
}
