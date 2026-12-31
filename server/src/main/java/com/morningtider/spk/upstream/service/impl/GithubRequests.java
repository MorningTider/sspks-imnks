package com.morningtider.spk.upstream.service.impl;

import com.morningtider.spk.upstream.exception.UpstreamErrorCode;
import com.morningtider.spk.upstream.exception.UpstreamException;
import com.morningtider.spk.upstream.exception.UpstreamTransientException;
import java.io.EOFException;
import java.net.SocketException;
import java.net.SocketTimeoutException;
import java.net.URI;
import java.net.UnknownHostException;
import java.net.http.HttpTimeoutException;
import java.time.DateTimeException;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.ThreadLocalRandom;
import java.util.function.Supplier;
import javax.net.ssl.SSLException;
import org.springframework.http.HttpHeaders;
import org.springframework.web.client.ResourceAccessException;

/**
 * 单个 GitHub 认证身份的查询状态。只缓存带 ETag 的响应，服务端确认未变化后才复用。
 */
final class GithubRequests {

    static final int MAX_BYTES = 8 * 1024 * 1024;
    private final Map<URI, Cached> cache = new LinkedHashMap<>();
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

    record Cached(String etag, byte[] json) {}

    // 仅重发当前只读请求，保持同一凭证、出口及 ETag，不重跑整个上游检查。
    <T> T read(Supplier<T> request) {
        for (int attempt = 0; ; attempt++) {
            check();
            if (Thread.currentThread().isInterrupted()) {
                throw new UpstreamException(UpstreamErrorCode.UPSTREAM_UNAVAILABLE);
            }
            try {
                return request.get();
            } catch (UpstreamTransientException failure) {
                if (SCHEDULED.get() != null ||
                    attempt > 0 ||
                    failure.getRetryAfter() != null ||
                    !UpstreamErrorCode.GITHUB_TEMPORARY.getCode().equals(failure.getErrorCode())) throw failure;
            } catch (ResourceAccessException failure) {
                if (!temporary(failure)) {
                    throw new UpstreamException(UpstreamErrorCode.UPSTREAM_UNAVAILABLE,
                        failure);
                }
                if (SCHEDULED.get() != null || attempt > 0) {
                    throw new UpstreamTransientException(UpstreamErrorCode.GITHUB_TEMPORARY,
                        null);
                }
            }
            try {
                Thread.sleep(ThreadLocalRandom.current().nextLong(250, 501));
            } catch (InterruptedException cancelled) {
                Thread.currentThread().interrupt();
                throw new UpstreamException(UpstreamErrorCode.UPSTREAM_UNAVAILABLE,
                    cancelled);
            }
        }
    }

    private static boolean temporary(ResourceAccessException error) {
        boolean network = false;
        for (Throwable cause = error; cause != null; cause = cause.getCause()) {
            if (cause instanceof SSLException ||
                cause instanceof InterruptedException) return false;
            if (cause instanceof HttpTimeoutException ||
                cause instanceof SocketTimeoutException ||
                cause instanceof SocketException ||
                cause instanceof UnknownHostException ||
                cause instanceof EOFException) network = true;
        }
        return network;
    }

    synchronized Cached cached(URI uri) {
        return cache.get(uri);
    }

    synchronized void save(URI uri, String etag, byte[] json) {
        Cached old = cache.remove(uri);
        if (old != null) bytes -= old.json().length;
        if (etag == null || etag.isBlank() || json.length > MAX_BYTES) return;
        while (cache.size() >= 128 || bytes + json.length > MAX_BYTES) {
            bytes -= cache
                .remove(cache.keySet().iterator().next())
                .json()
                .length;
        }
        cache.put(uri, new Cached(etag, json));
        bytes += json.length;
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
