package com.morningtider.spk.upstream.service.impl;

import com.morningtider.spk.upstream.exception.UpstreamErrorCode;
import com.morningtider.spk.upstream.exception.UpstreamTransientException;
import java.net.URI;
import java.time.DateTimeException;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;
import org.springframework.http.HttpHeaders;

/**
 * 单个 GitHub 认证身份的查询状态。只缓存带 ETag 的响应，服务端确认未变化后才复用。
 */
final class GithubRequests {

    static final int MAX_BYTES = 8 * 1024 * 1024;
    private final Map<URI, Cached> cache = new LinkedHashMap<>();
    private int bytes;
    private Instant retryAt = Instant.EPOCH;

    record Cached(String etag, byte[] json) {}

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
