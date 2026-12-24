package com.morningtider.spk.source.component;

import com.morningtider.spk.artifact.support.DsmTarget;
import com.morningtider.spk.source.component.PublicFeedParser.Directory;
import com.morningtider.spk.source.exception.ExternalSourceErrorCode;
import com.morningtider.spk.source.exception.ExternalSourceException;
import com.morningtider.spk.source.mapper.ExternalSourceConfigMapper.Feed;
import jakarta.annotation.PreDestroy;
import jakarta.annotation.Resource;
import java.time.Duration;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * 每次刷新都查询远端。同一来源只共享在途请求，故障备用数据仅驻留内存。
 */
@Component
public class LiveDirectoryReader {

    private static final long MAX_AGE = Duration.ofHours(24).toMillis();
    private static final Directory EMPTY = new Directory(List.of(), 0, 0, 0);

    @Resource
    private FeedAdapter adapter;

    @Resource
    private PublicFeedParser parser;

    @Value("${platform.feed-timeout-ms:3500}")
    private int timeoutMillis;

    private final ThreadPoolExecutor pool = new ThreadPoolExecutor(8,
        8,
        30,
        TimeUnit.SECONDS,
        new ArrayBlockingQueue<>(16),
        Thread.ofPlatform().daemon().name("dsm-feed-", 0).factory());
    private final Map<String, CompletableFuture<Read>> active =
        new ConcurrentHashMap<>();
    private final Map<String, Snapshot> backups = Collections.synchronizedMap(new LinkedHashMap<>());

    private record Snapshot(String revision,
        long fetchedAt,
        Directory directory) {}

    /** 当前来源的可用目录和读取状态。 */
    public record Read(Directory directory,
        String outcome,
        String message,
        Long fetchedAt) {}

    /** 停止接收新的远端查询。 */
    @PreDestroy
    public void close() {
        pool.shutdownNow();
    }

    /**
     * 并发请求共享一个等待期限，单个上游异常不阻塞其它源。
     *
     * @param feeds 已启用的来源
     * @param target 设备机型和芯片
     * @param language DSM 请求语言
     * @return 以来源标识索引的结果
     */
    public Map<String, Read> read(List<Feed> feeds,
        DsmTarget target,
        String language) {
        int budget = Math.clamp(timeoutMillis, 100, 10000);
        long deadline =
            System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(budget);
        Map<Feed, CompletableFuture<Read>> requests = new LinkedHashMap<>();
        for (Feed feed : feeds) {
            requests.put(feed, start(feed, language, target, deadline));
        }
        try {
            CompletableFuture.allOf(requests.values().toArray(CompletableFuture[]::new)).get(Math.max(0, deadline - System.nanoTime()),
                TimeUnit.NANOSECONDS);
        } catch (TimeoutException | ExecutionException ignored) {
            // 每个来源独立决定是否采用备用目录。
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
        }
        Map<String, Read> results = new LinkedHashMap<>();
        requests.forEach((feed, request) -> {
            Read result = request.isCompletedExceptionally()
                ? null
                : request.getNow(null);
            results.put(feed.id(),
                result == null
                    ? failure(feed, language, target, "目录请求超时")
                    : result);
        });
        return results;
    }

    private CompletableFuture<Read> start(Feed feed,
        String language,
        DsmTarget target,
        long deadline) {
        String key =
            feed.revision() +
            ":" +
            language +
            ":" +
            target.unique() +
            ":" +
            target.arch();
        CompletableFuture<Read> task = new CompletableFuture<>();
        CompletableFuture<Read> running = active.putIfAbsent(key, task);
        if (running != null) return running;
        try {
            pool.execute(() -> {
                Read result;
                try {
                    result =
                        System.nanoTime() >= deadline
                            ? failure(feed, language, target, "请求排队超时")
                            : fetch(feed, language, target);
                } catch (RuntimeException invalid) {
                    result = failure(feed,
                        language,
                        target,
                        "无法解析第三方目录");
                } finally {
                    active.remove(key, task);
                }
                task.complete(result);
            });
        } catch (RejectedExecutionException busy) {
            active.remove(key, task);
            task.complete(failure(feed, language, target, "实时目录请求繁忙"));
        }
        return task;
    }

    private Read fetch(Feed feed, String language, DsmTarget target) {
        String key =
            feed.id() +
            ":" +
            language +
            ":" +
            target.unique() +
            ":" +
            target.arch();
        try {
            Directory directory = parser.parse(feed,
                adapter.read(feed, language, target).entries(),
                target);
            long now = System.currentTimeMillis();
            if (feed.fallback()) {
                synchronized (backups) {
                    backups.remove(key);
                    if (backups.size() >= 16) backups.remove(backups.keySet().iterator().next());
                    backups.put(key,
                        new Snapshot(feed.revision(), now, directory));
                }
            }
            return new Read(directory, "LIVE", "", now);
        } catch (ExternalSourceException error) {
            if (ExternalSourceErrorCode.EXTERNAL_HOST_NOT_ALLOWED.getCode().equals(error.getErrorCode()) ||
                ExternalSourceErrorCode.EXTERNAL_CATALOG_AUTH_REJECTED.getCode().equals(error.getErrorCode())) {
                backups.remove(key);
                return new Read(EMPTY, "FAILED", error.getMessage(), null);
            }
            return failure(feed, language, target, error.getMessage());
        }
    }

    private Read failure(Feed feed,
        String language,
        DsmTarget target,
        String cause) {
        Snapshot previous = backups.get(feed.id() +
                ":" +
                language +
                ":" +
                target.unique() +
                ":" +
                target.arch());
        if (feed.fallback() &&
            previous != null &&
            previous.revision().equals(feed.revision()) &&
            System.currentTimeMillis() - previous.fetchedAt() < MAX_AGE) {
            return new Read(previous.directory(),
                "FALLBACK",
                cause,
                previous.fetchedAt());
        }
        return new Read(EMPTY, "FAILED", cause, null);
    }
}
