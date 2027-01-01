package com.morningtider.spk.upstream.service.impl;

import com.morningtider.spk.upstream.exception.UpstreamErrorCode;
import com.morningtider.spk.upstream.exception.UpstreamException;
import com.morningtider.spk.upstream.exception.UpstreamTransientException;
import java.io.EOFException;
import java.io.IOException;
import java.net.Proxy;
import java.net.SocketException;
import java.net.SocketTimeoutException;
import java.net.URI;
import java.net.UnknownHostException;
import java.net.http.HttpTimeoutException;
import java.nio.channels.ClosedChannelException;
import java.security.cert.CertificateException;
import java.time.DateTimeException;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.TimeoutException;
import java.util.function.Function;
import java.util.function.Supplier;
import javax.net.ssl.SSLException;
import org.springframework.http.HttpHeaders;
import org.springframework.web.client.ResourceAccessException;

/**
 * 单个 GitHub 认证身份的查询状态。只缓存带 ETag 的响应，服务端确认未变化后才复用。
 */
final class GithubRequests {

    static final int MAX_BYTES = 8 * 1024 * 1024;
    private final Map<Key, Cached> cache = new LinkedHashMap<>(16, 0.75f, true);
    private int bytes;
    private Instant retryAt = Instant.EPOCH;
    // 调度已有持久化补查额度。只在当前同步调用链内关闭请求层的额外重发。
    private static final ThreadLocal<Boolean> SCHEDULED = new ThreadLocal<>();

    static <T> T scheduled(Supplier<T> check) {
        if (SCHEDULED.get() != null) return check.get();
        SCHEDULED.set(true);
        try {
            return check.get();
        } finally {
            SCHEDULED.remove();
        }
    }

    record Key(Proxy route, URI uri) {}

    record Cached(String etag, GithubBody body, boolean more) {}

    // 多出口每个最多一次。只有单一出口的手动检查可原地重发一次，定时检查另有持久化补查队列。
    <T> T read(List<Proxy> routes, Function<Proxy, T> request) {
        if (routes.isEmpty()) throw new UpstreamException(UpstreamErrorCode.UPSTREAM_UNAVAILABLE);
        int attempts =
            routes.size() == 1 && SCHEDULED.get() == null ? 2 : routes.size();
        for (int attempt = 0; ; attempt++) {
            check();
            if (Thread.currentThread().isInterrupted()) {
                throw new UpstreamException(UpstreamErrorCode.UPSTREAM_UNAVAILABLE);
            }
            try {
                return request.apply(routes.get(routes.size() == 1 ? 0 : attempt));
            } catch (UpstreamTransientException failure) {
                if (attempt + 1 >= attempts ||
                    failure.getRetryAfter() != null ||
                    !UpstreamErrorCode.GITHUB_TEMPORARY.getCode().equals(failure.getErrorCode())) throw failure;
            } catch (ResourceAccessException failure) {
                if (!temporary(failure, false)) {
                    throw new UpstreamException(UpstreamErrorCode.UPSTREAM_UNAVAILABLE,
                        failure);
                }
                if (attempt + 1 >= attempts) {
                    throw new UpstreamTransientException(UpstreamErrorCode.GITHUB_TEMPORARY,
                        null,
                        failure);
                }
            }
            if (routes.size() > 1) continue;
            try {
                Thread.sleep(ThreadLocalRandom.current().nextLong(250, 501));
            } catch (InterruptedException cancelled) {
                Thread.currentThread().interrupt();
                throw new UpstreamException(UpstreamErrorCode.UPSTREAM_UNAVAILABLE,
                    cancelled);
            }
        }
    }

    // JDK 在已收到 HTTP 头后取消超时请求可能仅留下响应流的 IOException("closed")。
    static UpstreamException bodyFailure(IOException failure) {
        return temporary(failure, true)
            ? new UpstreamTransientException(UpstreamErrorCode.GITHUB_TEMPORARY,
                  null,
                  failure)
            : new UpstreamException(UpstreamErrorCode.UPSTREAM_UNAVAILABLE,
                  failure);
    }

    private static boolean temporary(Throwable error, boolean network) {
        if (Thread.currentThread().isInterrupted()) return false;
        for (Throwable cause = error; cause != null; cause = cause.getCause()) {
            if (cause instanceof SSLException ||
                cause instanceof CertificateException ||
                cause instanceof InterruptedException) return false;
            if (cause instanceof HttpTimeoutException ||
                cause instanceof TimeoutException ||
                cause instanceof ClosedChannelException ||
                cause instanceof SocketTimeoutException ||
                cause instanceof SocketException ||
                cause instanceof UnknownHostException ||
                cause instanceof EOFException) network = true;
        }
        return network;
    }

    synchronized Cached cached(Key key) {
        return cache.get(key);
    }

    synchronized void save(Key key, Cached value) {
        Cached old = cache.remove(key);
        if (old != null) bytes -= old.body().wire().length;
        if (value == null || value.etag() == null || value.etag().isBlank()) return;
        int size = value.body().wire().length;
        if (size > MAX_BYTES) return;
        while (cache.size() >= 128 || bytes + size > MAX_BYTES) {
            bytes -= cache
                .remove(cache.keySet().iterator().next())
                .body()
                .wire()
                .length;
        }
        cache.put(key, value);
        bytes += size;
    }

    synchronized void check() {
        if (Instant.now().isBefore(retryAt)) {
            throw new UpstreamTransientException(UpstreamErrorCode.UPSTREAM_RATE_LIMITED,
                retryAt);
        }
    }

    synchronized Instant pause(HttpHeaders headers) {
        Instant now = Instant.now();
        Instant next = retryAfter(headers, now);
        if ("0".equals(headers.getFirst("X-RateLimit-Remaining"))) {
            long reset = seconds(headers.getFirst("X-RateLimit-Reset"));
            if (reset > now.getEpochSecond() &&
                reset < Long.MAX_VALUE / 1000 - 1) {
                Instant window = Instant.ofEpochSecond(reset + 1);
                if (window.isAfter(next)) next = window;
            }
        }
        if (next.isAfter(retryAt)) retryAt = next;
        return retryAt;
    }

    static Instant retryAfter(HttpHeaders headers, Instant now) {
        long delay = seconds(headers.getFirst(HttpHeaders.RETRY_AFTER));
        if (delay >= 0 && delay < Long.MAX_VALUE / 1000 - now.getEpochSecond()) {
            return now.plusSeconds(delay);
        }
        try {
            long date = headers.getFirstDate(HttpHeaders.RETRY_AFTER);
            if (date > now.toEpochMilli()) return Instant.ofEpochMilli(date);
        } catch (IllegalArgumentException | DateTimeException ignored) {
            // 无效响应头使用缺省退避时间。
        }
        return now.plusSeconds(60);
    }

    private static long seconds(String value) {
        try {
            return Long.parseLong(value);
        } catch (NumberFormatException ignored) {
            return -1;
        }
    }
}
