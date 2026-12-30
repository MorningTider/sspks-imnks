package com.morningtider.spk.build.toolchain;

import com.morningtider.spk.build.dto.BuildEnvironmentPlan.Release;
import com.morningtider.spk.build.exception.BuildException;
import com.morningtider.spk.build.mapper.BuildEnvironmentMapper;
import com.morningtider.spk.build.toolchain.TrustedToolImages.Access;
import com.morningtider.spk.build.toolchain.TrustedToolImages.Candidate;
import jakarta.annotation.PreDestroy;
import jakarta.annotation.Resource;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * 只同步已授权模板的发行元数据。同步线程不持有项目写事务，入队冻结后不随目录刷新。
 */
@Component
public class RunnerDirectory {

    @Resource
    private ToolchainCatalog catalog;

    @Resource
    private LanguageRules rules;

    @Resource
    private ToolchainCache cache;

    @Resource
    private TrustedToolImages images;

    @Resource
    private BuildEnvironmentMapper policies;

    private static final List<String> PLATFORMS = List.of("linux/amd64",
        "linux/arm64");
    private final Map<String, Snapshot> ready = new ConcurrentHashMap<>();
    private final AtomicBoolean busy = new AtomicBoolean();
    private final ExecutorService executor = Executors.newSingleThreadExecutor(Thread.ofPlatform().daemon().name("spk-runner-directory").factory());
    private final ExecutorService downloads = Executors.newFixedThreadPool(3,
        Thread.ofPlatform()
            .daemon()
            .name("spk-directory-download-", 0)
            .factory());
    private volatile Map<String, String> failures = Map.of();

    private record Source(String template, String constraint, Access access) {
        String key() {
            return (template + "/" + constraint + "/" + ToolchainCache.scope(access));
        }
    }

    private record Snapshot(long at, Map<String, List<Release>> platforms) {}

    /** 目录状态只包含当前授权和有效期内的可用项。 */
    public record Status(int entries,
        List<String> platforms,
        Long convertedAt,
        boolean syncing,
        int failures,
        List<Report> sources) {}

    /** 只输出批准的目录主机、传输方式和版本，不包括代理地址、凭证及远端响应。 */
    public record Report(String template,
        String origin,
        boolean proxied,
        Map<String, List<String>> versions,
        String failure) {}

    /** 单个平台入队时的只读版本集合。 */
    public record Frozen(String scope, List<Release> rows) {}

    private List<Source> authorized() {
        return authorized(new LinkedHashMap<>());
    }

    private List<Source> authorized(Map<String, String> unavailableRoutes) {
        Map<String, LanguageRules.Rule> current = rules.current();
        Map<String, Source> sources = new LinkedHashMap<>();
        for (String template : catalog.automaticTemplates(current)) {
            String repo = TrustedToolImages.repository(template);
            if (repo == null) continue;
            LanguageRules.Rule rule = current.get(template);
            String range = rule == null ? "*" : rule.constraint();
            try {
                sources.putIfAbsent(repo + "/" + range,
                    new Source(template, range, images.access(template)));
            } catch (BuildException unavailable) {
                unavailableRoutes.put(template, unavailable.getErrorCode());
            }
        }
        return List.copyOf(sources.values());
    }

    private boolean fresh(Snapshot snapshot) {
        return (snapshot != null &&
            System.currentTimeMillis() - snapshot.at() <
                TimeUnit.MINUTES.toMillis(cache.policy().toolchainCacheMinutes()));
    }

    static List<Release> select(String template,
        String constraint,
        List<Candidate> rows) {
        String prefix = TrustedToolImages.repository(template) + "@";
        String primary = TrustedToolImages.tool(template);
        List<Release> releases = new ArrayList<>();
        for (Candidate row : rows) {
            if (!row.image().startsWith(prefix) ||
                !row
                    .image()
                    .substring(prefix.length())
                    .matches("sha256:[0-9a-f]{64}")) continue;
            String version = row.versions().get(primary);
            if (version == null || !ToolVersions.matches(version, constraint)) continue;
            releases.add(new Release(primary, version, row.tag(), row.image()));
            if (row.versions().containsKey("jdk")) releases.add(new Release("jdk",
                    row.versions().get("jdk"),
                    row.tag(),
                    row.image()));
        }
        // 每个小版本、发行变体保留最新补丁，避免热门版本挤掉其他工具。
        Set<String> variants = new HashSet<>();
        return releases
            .stream()
            .sorted(Comparator.comparing(Release::version, ToolVersions::compare)
                    .reversed()
                    .thenComparingInt(item -> item.tag().length())
                    .thenComparing(Release::tag))
            .filter(item ->
                variants.add(item.tool() +
                        "/" +
                        item
                            .version()
                            .replaceFirst("^([0-9]+[.][0-9]+)[.].*", "$1") +
                        "/" +
                        item.tag().replaceFirst("^[0-9.]+", "")))
            .limit(48)
            .toList();
    }

    private Snapshot fetch(Source source) {
        return images.withAccess(source.access(), () -> {
            Map<String, List<Release>> rows = new LinkedHashMap<>();
            for (String platform : PLATFORMS) {
                List<ToolRequirement> constraints = List.of(new ToolRequirement(TrustedToolImages.tool(source.template()),
                        source.constraint(),
                        ""));
                List<Candidate> releases = images.releases(source.template(),
                    platform,
                    constraints,
                    true);
                rows.put(platform,
                    select(source.template(), source.constraint(), releases));
            }
            return new Snapshot(System.currentTimeMillis(), Map.copyOf(rows));
        });
    }

    /** 只在有项目允许自动选型时定期请求目录。 */
    @Scheduled(initialDelay = 10, fixedDelay = 60, timeUnit = TimeUnit.SECONDS)
    public void tick() {
        if (policies.usesDirectory()) start(false);
    }

    /** 合并并发刷新，失败的来源不影响其他仓库。 */
    public void start(boolean force) {
        if (!busy.compareAndSet(false, true)) return;
        executor.execute(() -> {
            try {
                synchronize(force);
            } finally {
                busy.set(false);
            }
        });
    }

    void synchronize(boolean force) {
        List<Source> sources = authorized();
        Map<String, String> problems = new ConcurrentHashMap<>();
        Map<Source, CompletableFuture<Snapshot>> pending =
            new LinkedHashMap<>();
        for (Source source : sources) {
            if (!force && fresh(ready.get(source.key()))) continue;
            pending.put(source,
                CompletableFuture.supplyAsync(() -> fetch(source),
                    downloads).exceptionally(failure -> {
                    problems.put(source.key(),
                        failure.getCause() instanceof BuildException reason
                            ? reason.getErrorCode()
                            : "SYNC_FAILED");
                    return null;
                }));
        }

        for (var entry : pending.entrySet()) {
            Snapshot snapshot = entry.getValue().join();
            if (Thread.currentThread().isInterrupted()) return;
            String key = entry.getKey().key();
            if (snapshot != null &&
                snapshot
                    .platforms()
                    .values()
                    .stream()
                    .anyMatch(rows -> !rows.isEmpty())) {
                ready.put(key, snapshot);
            } else {
                problems.putIfAbsent(key, "NO_MATCH");
                ready.remove(key);
            }
        }
        ready
            .keySet()
            .retainAll(authorized().stream().map(Source::key).toList());
        failures = Map.copyOf(problems);
    }

    /** 仅返回当前授权来源与目标架构相符的不可变发行清单。 */
    public Frozen freeze(String platform) {
        List<Source> sources = authorized();
        List<Release> rows = sources
            .stream()
            .map(s -> ready.get(s.key()))
            .filter(this::fresh)
            .flatMap(entry ->
                entry.platforms().getOrDefault(platform, List.of()).stream())
            .distinct()
            .toList();
        return new Frozen(fingerprint(sources), rows);
    }

    /** 重新核对派发时的模板、仓库与出口，撤销后不保留早期下载授权。 */
    public boolean current(String scope) {
        return scope != null && scope.equals(fingerprint(authorized()));
    }

    private static String fingerprint(List<Source> sources) {
        try {
            MessageDigest sha = MessageDigest.getInstance("SHA-256");
            for (Source source : sources)
                sha.update((source.key() + "\n").getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(sha.digest());
        } catch (NoSuchAlgorithmException failure) {
            throw new IllegalStateException(failure);
        }
    }

    /** 返回当前可用版本数量、平台及同步状态。 */
    public Status status() {
        Map<String, String> unavailable = new LinkedHashMap<>();
        List<Source> sources = authorized(unavailable);
        List<Report> reports = new ArrayList<>();
        for (Source source : sources) {
            var snapshot = ready.get(source.key());
            Map<String, List<String>> versions = new LinkedHashMap<>();
            if (fresh(snapshot)) snapshot
                .platforms()
                .forEach((platform, rows) ->
                    versions.put(platform,
                        rows
                            .stream()
                            .map(r -> r.tool() + " " + r.version())
                            .distinct()
                            .toList()));
            reports.add(new Report(source.template(),
                    source.access().origin(),
                    source.access().proxy() != java.net.Proxy.NO_PROXY,
                    versions,
                    failures.get(source.key())));
        }
        unavailable.forEach((template, reason) ->
            reports.add(new Report(template, "", false, Map.of(), reason)));
        List<Snapshot> snapshots = sources
            .stream()
            .map(s -> ready.get(s.key()))
            .filter(this::fresh)
            .toList();
        List<String> platforms = PLATFORMS.stream()
            .filter(p ->
                snapshots
                    .stream()
                    .anyMatch(s -> !s.platforms().getOrDefault(p, List.of()).isEmpty()))
            .toList();
        int count = snapshots
            .stream()
            .flatMap(s -> s.platforms().values().stream())
            .mapToInt(List::size)
            .sum();
        return new Status(count,
            platforms,
            snapshots
                .stream()
                .map(Snapshot::at)
                .max(Long::compare)
                .orElse(null),
            busy.get(),
            (int) reports
                .stream()
                .filter(r -> r.failure() != null)
                .count(),
            reports);
    }

    /** 停机不再发起下一次目录查询。 */
    @PreDestroy
    public void close() {
        executor.shutdownNow();
        downloads.shutdownNow();
    }
}
