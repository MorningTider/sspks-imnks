package com.morningtider.spk.build.component;

import com.morningtider.spk.build.exception.BuildErrorCode;
import com.morningtider.spk.build.exception.BuildException;
import com.morningtider.spk.platform.component.DeploymentProxies;
import com.morningtider.spk.platform.service.PlatformSettingsService;
import jakarta.annotation.Resource;
import java.util.Collections;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import java.util.stream.Stream;
import org.springframework.stereotype.Component;

/**
 * 手动预热的仓库准入和有序下载主机。与 Worker 一致，仅官方库继承全局镜像站。
 */
@Component
public class ImageMirrorRoutes {

    @Resource
    private DeploymentProxies approved;

    @Resource
    private PlatformSettingsService settings;

    /**
     * 获取部署允许的原始仓库。
     *
     * @return 只读仓库名单
     */
    public Set<String> registries() {
        return Collections.unmodifiableSet(new TreeSet<>(approved.registries()));
    }

    /**
     * 获取标签解析的访问顺序。镜像站只替换下载主机，队列继续保存原始仓库和路径。
     *
     * @param registry 规范化仓库
     * @param repository 不含标签的仓库路径
     * @return 首选站和有序的可选备用站
     */
    public List<String> hosts(String registry, String repository) {
        Set<String> registries = registries();
        if (!registries.contains(registry)) throw new BuildException(BuildErrorCode.BUILD_IMAGE_REFERENCE_FORBIDDEN);
        if ("docker.io".equals(registry)) {
            if (repository.startsWith("library/")) {
                String id = settings.automation().services().imageMirror();
                if (id != null) {
                    String first = approved.mirror(id);
                    return Stream.concat(Stream.of(first),
                        approved.fallbackIds(id).stream().map(approved::mirror)).toList();
                }
            }
            return List.of("registry-1.docker.io");
        }
        return Stream.concat(Stream.of(registry),
            approved
                .alternateHosts(registry)
                .stream()
                .filter(registries::contains)).toList();
    }

    /** 管理端可见的镜像仓库与主备顺序。 */
    public record Route(String registry, List<String> hosts) {}

    /**
     * 列出支持自动切换的站点。Docker Hub 只展示官方库路径的策略。
     *
     * @return 已授权的主备顺序
     */
    public List<Route> configured() {
        return registries()
            .stream()
            .map(name -> new Route(name, hosts(name, "library/")))
            .filter(pair -> pair.hosts().size() > 1)
            .toList();
    }
}
