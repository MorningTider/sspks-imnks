package com.morningtider.spk.upstream.service.impl;

import com.fasterxml.jackson.core.io.JsonEOFException;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.JsonNodeType;
import com.morningtider.spk.upstream.exception.UpstreamErrorCode;
import com.morningtider.spk.upstream.exception.UpstreamException;
import com.morningtider.spk.upstream.exception.UpstreamTransientException;
import java.io.ByteArrayInputStream;
import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.zip.GZIPInputStream;
import org.springframework.http.HttpHeaders;
import org.springframework.http.client.ClientHttpResponse;

/**
 * GitHub REST 请求保留原始传输字节用于 ETag 缓存。传输和解压均设上限，
 * 仅对响应体中断安排补查，不从损坏的压缩包或不合规的 JSON 返回版本。
 */
record GithubBody(byte[] wire, boolean gzip) {
    private static final int GZIP_OVERHEAD = 64 * 1024;

    private static boolean compressed(HttpHeaders headers) {
        String encoding = String.join(",",
            headers.getOrEmpty(HttpHeaders.CONTENT_ENCODING)).strip();
        if (encoding.isEmpty() || "identity".equalsIgnoreCase(encoding)) return false;
        if ("gzip".equalsIgnoreCase(encoding)) return true;
        throw invalid();
    }

    static GithubBody read(ClientHttpResponse response, int limit) {
        boolean gzip = compressed(response.getHeaders());
        int max = gzip ? limit + GZIP_OVERHEAD : limit;
        long length = response.getHeaders().getContentLength();
        if (length > max) throw invalid();
        byte[] bytes;
        try {
            bytes = response.getBody().readNBytes(max + 1);
        } catch (IOException failure) {
            throw GithubRequests.bodyFailure(failure);
        }
        if (bytes.length > max || (length >= 0 && bytes.length > length)) throw invalid();
        if (bytes.length < length) throw incomplete(new EOFException());
        return new GithubBody(bytes, gzip);
    }

    // 403 已明确拒绝访问，诊断内容不完整也不得换出口或重发。
    static boolean secondaryLimit(ClientHttpResponse response) {
        try {
            try (InputStream body = compressed(response.getHeaders())
                    ? new GZIPInputStream(response.getBody())
                    : response.getBody()) {
                return new String(body.readNBytes(4096),
                    StandardCharsets.UTF_8).contains("secondary rate limit");
            }
        } catch (IOException | UpstreamException failure) {
            return false;
        }
    }

    byte[] decoded(int limit) {
        if (!gzip) {
            if (wire.length > limit) throw invalid();
            return wire;
        }
        try (GZIPInputStream stream = new GZIPInputStream(new ByteArrayInputStream(wire))) {
            byte[] data = stream.readNBytes(limit + 1);
            if (data.length > limit) throw invalid();
            return data;
        } catch (EOFException failure) {
            throw incomplete(failure);
        } catch (IOException failure) {
            throw new UpstreamException(UpstreamErrorCode.UPSTREAM_UNAVAILABLE,
                failure);
        }
    }

    JsonNode json(ObjectMapper mapper, int limit, JsonNodeType type) {
        byte[] data = decoded(limit);
        try {
            JsonNode payload = mapper
                .reader()
                .with(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
                .readTree(data);
            if (payload == null || payload.getNodeType() != type) throw invalid();
            return payload;
        } catch (JsonEOFException failure) {
            throw incomplete(failure);
        } catch (IOException failure) {
            throw new UpstreamException(UpstreamErrorCode.UPSTREAM_UNAVAILABLE,
                failure);
        }
    }

    private static UpstreamTransientException incomplete(IOException cause) {
        return new UpstreamTransientException(UpstreamErrorCode.GITHUB_TEMPORARY,
            null,
            cause);
    }

    private static UpstreamException invalid() {
        return new UpstreamException(UpstreamErrorCode.UPSTREAM_UNAVAILABLE);
    }
}
