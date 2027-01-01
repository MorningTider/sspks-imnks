package com.morningtider.spk.platform.component;

import com.morningtider.spk.common.component.ServiceException;
import com.morningtider.spk.platform.component.NetworkRoutes.Check;
import com.morningtider.spk.platform.component.NetworkRoutes.Kind;
import com.morningtider.spk.platform.component.NetworkRoutes.Test;
import com.morningtider.spk.platform.component.NetworkRoutes.Watch;
import com.morningtider.spk.platform.dto.DependencyDirectoryDto;
import com.morningtider.spk.platform.dto.DependencySources;
import com.morningtider.spk.platform.dto.DependencySources.Group;
import com.morningtider.spk.platform.dto.DependencySources.Repository;
import com.morningtider.spk.platform.dto.DependencySources.Route;
import com.morningtider.spk.platform.dto.ServicePolicy;
import com.morningtider.spk.platform.service.DependencySourcesService;
import com.morningtider.spk.platform.service.PlatformSettingsService;
import jakarta.annotation.PreDestroy;
import jakarta.annotation.Resource;
import java.net.URI;
import java.time.Instant;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * 隔离检查已启用的 HTTP 代理和精确主机。仅保留最近一次结果，不改变网络策略或提交 Worker 任务。
 */
@Component
public class PlatformProxyMonitor {

    private static final int PER_ROUND = 8;

    private record Target(Test route, String host) {}

    @Resource
    private NetworkRoutes routes;

    @Resource
    private PlatformSettingsService settings;

    @Resource
    private DependencySourcesService sources;

    @Value("${SPK_PROXY_HEALTH_ENABLED:true}")
    private boolean enabled;

    private final Map<Watch, Check> checks = new ConcurrentHashMap<>();
    private final ScheduledExecutorService timer =
        Executors.newSingleThreadScheduledExecutor(Thread.ofPlatform()
                .name("platform-proxy-monitor")
                .daemon()
                .factory());

    /** 仅由主服务启动入口调用，不阻塞启动和平台任务调度。 */
    public void start() {
        if (enabled) timer.scheduleWithFixedDelay(this::poll,
            0,
            60,
            TimeUnit.SECONDS);
    }

    @PreDestroy
    void stop() {
        timer.shutdownNow();
    }

    /** 只读展示当前仍在使用的目标，代理地址或目录变化后丢弃原结果。 */
    public List<Check> recent() {
        if (checks.isEmpty()) return List.of();
        return targets()
            .stream()
            .map(checks::get)
            .filter(java.util.Objects::nonNull)
            .toList();
    }

    void poll() {
        List<Watch> active = targets();
        checks.keySet().retainAll(active);
        Instant now = Instant.now();
        for (Watch watch : active
            .stream()
            .filter(item -> due(checks.get(item), now))
            .sorted(Comparator.comparing(item ->
                    checks.containsKey(item)
                        ? checks.get(item).at()
                        : Instant.MIN))
            .limit(PER_ROUND)
            .toList()) {
            // 慢请求返回后重新解析下一项，避免向已撤销的旧主机或代理发请求。
            if (Thread.currentThread().isInterrupted()) return;
            if (!targets().contains(watch)) continue;
            try {
                checks.put(watch, routes.inspect(watch));
            } catch (RuntimeException unavailable) {
                checks.put(watch,
                    new Check(watch.test().kind(),
                        watch.test().selection(),
                        watch.host(),
                        "检测失败",
                        null,
                        0,
                        1,
                        Instant.now()));
            }
        }
    }

    private boolean due(Check check, Instant now) {
        if (check == null) return true;
        Integer status = check.status();
        int seconds =
            status != null && status >= 200 && status < 400 ? 900 : 60;
        return !check.at().plusSeconds(seconds).isAfter(now);
    }

    private List<Watch> targets() {
        Map<Target, Watch> targets = new LinkedHashMap<>();
        try {
            ServicePolicy policy = settings.automation().services();
            add(targets, Kind.git, policy.gitProxy(), null);
            add(targets, Kind.github, policy.githubProxy(), null);
            for (String proxy : policy.githubFallbackProxies())
                add(targets, Kind.github, proxy, null);
            add(targets, Kind.external, policy.externalProxy(), null);
            boolean tools = Boolean.TRUE.equals(settings.operations().toolchainPublicEnabled());
            if (tools) add(targets,
                Kind.toolchain,
                policy.toolchainProxy(),
                null);
            DependencyDirectoryDto directory = sources.read();
            if (!directory.requiresReview()) {
                List<Group> groups = DependencySources.effective(directory.groups(),
                    directory.ecosystems(),
                    directory.defaults());
                if (groups.isEmpty()) add(targets,
                    Kind.dependency,
                    policy.dependencyProxy(),
                    null);
                for (Group group : groups) {
                    boolean metadata = group.ecosystem().startsWith("tool-");
                    if (metadata && !tools) continue;
                    for (Route route : group.routes()) {
                        String proxy = "@inherit".equals(route.proxy())
                            ? metadata
                                ? policy.toolchainProxy()
                                : policy.dependencyProxy()
                            : route.proxy();
                        String base = endpoint(directory,
                            group.ecosystem(),
                            route.source());
                        if (base != null) add(targets,
                            metadata ? Kind.toolchain : Kind.dependency,
                            proxy,
                            base);
                    }
                }
            }
        } catch (RuntimeException unavailable) {
            // 目录暂时不可读时只用本轮已正确解析的出口，不使用上次的网络授权。
        }
        return List.copyOf(targets.values());
    }

    private String endpoint(DependencyDirectoryDto directory,
        String ecosystem,
        String source) {
        if ("@official".equals(source)) {
            for (Repository item : directory.defaults()) {
                if (item.ecosystem().equals(ecosystem)) return (item.base() +
                    ("nuget".equals(ecosystem) ? "/v3/index.json" : "/"));
            }
            return null;
        }
        for (Repository repository : directory.repositories()) {
            if (repository.id().equals(source) &&
                repository.ecosystem().equals(ecosystem) &&
                repository.anonymousMirror()) return repository.base();
        }
        return null;
    }

    private void add(Map<Target, Watch> targets,
        Kind kind,
        String selection,
        String base) {
        try {
            Watch watch = routes.watch(new Test(kind, selection),
                base == null ? null : URI.create(base));
            if (watch != null) targets.putIfAbsent(new Target(watch.test(), watch.host()),
                watch);
        } catch (ServiceException | IllegalArgumentException unavailable) {
            // 未授权的出口不测试，不降级直连，也不影响其他目标。
        }
    }
}
