package com.morningtider.spk.build.toolchain;

import com.morningtider.spk.build.exception.BuildException;
import com.morningtider.spk.build.toolchain.ToolchainCache.Entry;
import com.morningtider.spk.build.toolchain.ToolchainCatalog.Query;
import com.morningtider.spk.platform.dto.OperationsPolicy;
import jakarta.annotation.PreDestroy;
import jakarta.annotation.Resource;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * 后台只刷新当前已授权的查询，不保存流水线，也不在平台调度线程上等待网络。
 */
@Component
public class ToolchainCacheSync {

    @Resource
    private ToolchainCatalog catalog;

    @Resource
    private ToolchainCache cache;

    private final ExecutorService executor = Executors.newSingleThreadExecutor(Thread.ofPlatform().daemon().name("spk-toolchain-sync").factory());
    private final AtomicBoolean syncing = new AtomicBoolean();
    private volatile Long lastSyncAt;
    private volatile int lastFailures;

    /** 目录中的条目按声明和目标架构统计，时间为 Unix 毫秒。 */
    public record Status(int entries,
        long fresh,
        long stale,
        int offlineHours,
        int ttlMinutes,
        String route,
        Long lastVerifiedAt,
        boolean syncing,
        Long lastSyncAt,
        int lastFailures) {}

    /**
     * 返回当前出口的缓存摘要，不请求远程目录。
     *
     * @return 可查询的条目数、过期策略与最近一次同步状态
     */
    public Status status() {
        OperationsPolicy policy = cache.policy();
        List<Entry> rows = cache.entries(catalog.overview().automaticTemplates(),
            policy);
        long fresh = rows
            .stream()
            .filter(e -> "FRESH".equals(e.verification().state()))
            .count();
        long stale = rows
            .stream()
            .filter(e -> "STALE".equals(e.verification().state()))
            .count();
        return new Status(rows.size(),
            fresh,
            stale,
            policy.toolchainOfflineHours(),
            policy.toolchainCacheMinutes(),
            cache.route(),
            rows.isEmpty() ? null : rows.getLast().verification().verifiedAt(),
            syncing.get(),
            lastSyncAt,
            lastFailures);
    }

    /** 定期复核过期查询。首次部署没有记录时不主动访问外网。 */
    @Scheduled(initialDelay = 5, fixedDelay = 5, timeUnit = TimeUnit.MINUTES)
    public void scheduled() {
        start(false);
    }

    /**
     * 手动刷新缓存，合并同一时间发起的同步请求。
     *
     * @return 异步同步任务和当前缓存状态
     */
    public Status sync() {
        start(true);
        return status();
    }

    private void start(boolean manual) {
        if (!syncing.compareAndSet(false, true)) return;
        executor.execute(() -> {
            try {
                synchronize(manual);
            } finally {
                syncing.set(false);
            }
        });
    }

    void synchronize(boolean manual) {
        cache.retryRevocations();
        List<String> templates = catalog.overview().automaticTemplates();
        List<Entry> entries = cache.entries(templates, cache.policy());
        List<Query> queries = entries
            .stream()
            .filter(entry -> manual || !"FRESH".equals(entry.verification().state()))
            .map(Entry::query)
            .toList();
        if (queries.isEmpty() && !manual) return;
        if (entries.isEmpty() && manual) {
            queries = templates
                .stream()
                .flatMap(template ->
                    List.of("linux/amd64", "linux/arm64")
                        .stream()
                        .map(platform ->
                            new Query(template, platform, List.of())))
                .toList();
        }
        int failures = 0;
        Set<String> unavailable = new HashSet<>();
        for (Query query : queries) {
            if (Thread.currentThread().isInterrupted()) return;
            String source = TrustedToolImages.registry(query.template());
            if (unavailable.contains(source)) {
                failures++;
                continue;
            }
            try {
                catalog.resolve(query, true);
            } catch (BuildException error) {
                failures++;
                if (TrustedToolImages.transientFailure(error)) unavailable.add(source);
            }
        }
        lastFailures = failures;
        lastSyncAt = System.currentTimeMillis();
    }

    /** 平台停止时不再发起后续目录请求。 */
    @PreDestroy
    public void close() {
        executor.shutdownNow();
    }
}
