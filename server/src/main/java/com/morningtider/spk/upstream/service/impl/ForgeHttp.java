package com.morningtider.spk.upstream.service.impl;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.morningtider.spk.platform.component.NetworkRoutes;
import com.morningtider.spk.upstream.dto.UpstreamAssetDto;
import com.morningtider.spk.upstream.exception.UpstreamErrorCode;
import com.morningtider.spk.upstream.exception.UpstreamException;
import jakarta.annotation.Resource;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.Proxy;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.util.HexFormat;
import javax.net.ssl.HttpsURLConnection;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/** 公开发行 API 使用 Git 出口和 JVM 根证书，全程不传 Git 凭据，不跨站跟随重定向。 */
@Component
class ForgeHttp {

    @Resource
    private ObjectMapper objectMapper;

    @Resource
    private NetworkRoutes routes;

    @Value("${SPK_GIT_HTTPS_PROXY:}")
    private String fallbackProxy;

    HttpsURLConnection open(URI uri, boolean head) throws IOException {
        String selected = routes.git(fallbackProxy);
        Proxy proxy = Proxy.NO_PROXY;
        if (!selected.isBlank()) {
            URI address = URI.create(selected);
            if (!"http".equals(address.getScheme()) ||
                address.getHost() == null ||
                address.getRawUserInfo() != null) throw new IOException("Git proxy unavailable");
            proxy = new Proxy(Proxy.Type.HTTP,
                InetSocketAddress.createUnresolved(address.getHost(),
                    address.getPort() == -1 ? 80 : address.getPort()));
        }
        HttpsURLConnection request = (HttpsURLConnection) uri
            .toURL()
            .openConnection(proxy);
        request.setInstanceFollowRedirects(false);
        request.setConnectTimeout(5000);
        request.setReadTimeout(12000);
        request.setUseCaches(false);
        if (head) request.setRequestMethod("HEAD");
        return request;
    }

    JsonNode releases(URI uri) {
        try {
            JsonNode result = objectMapper.readTree(read(uri, 2 * 1024 * 1024));
            if (result == null || !result.isArray()) throw new IOException("Release list unavailable");
            return result;
        } catch (IOException exception) {
            throw new UpstreamException(UpstreamErrorCode.UPSTREAM_UNAVAILABLE,
                exception);
        }
    }

    private byte[] read(URI uri, int limit) throws IOException {
        HttpsURLConnection request = open(uri, false);
        try {
            if (request.getResponseCode() != 200 ||
                request.getContentLengthLong() > limit) throw new IOException("Invalid response");
            try (InputStream input = request.getInputStream()) {
                long started = System.nanoTime();
                ByteArrayOutputStream data = new ByteArrayOutputStream();
                byte[] buffer = new byte[Math.min(8192, limit + 1)];
                int count;
                while ((count = input.read(buffer)) != -1) {
                    if (data.size() + count > limit ||
                        System.nanoTime() - started >
                            Duration.ofSeconds(15).toNanos()) throw new IOException("Release response exceeded limits");
                    data.write(buffer, 0, count);
                }
                return data.toByteArray();
            }
        } finally {
            request.disconnect();
        }
    }

    String checksum(URI uri) throws IOException {
        return new String(read(uri, 512), StandardCharsets.US_ASCII).strip();
    }

    long size(URI uri) throws IOException {
        HttpsURLConnection request = open(uri, true);
        try {
            return request.getResponseCode() == 200
                ? request.getContentLengthLong()
                : -1;
        } finally {
            request.disconnect();
        }
    }

    void download(UpstreamAssetDto asset, Path target) throws IOException {
        MessageDigest digest;
        try {
            digest = MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException(exception);
        }
        long started = System.nanoTime();
        HttpsURLConnection request = open(URI.create(asset.downloadUrl()),
            false);
        try {
            if (request.getResponseCode() != 200) throw new IOException("Download unavailable");
            try (InputStream input = request.getInputStream();
                OutputStream output = Files.newOutputStream(target)) {
                byte[] buffer = new byte[65536];
                long count = 0;
                int read;
                while ((read = input.read(buffer)) != -1) {
                    count += read;
                    if (count > asset.size() ||
                        System.nanoTime() - started >
                            Duration.ofMinutes(10).toNanos()) throw new UpstreamException(UpstreamErrorCode.UPSTREAM_ASSET_INTEGRITY);
                    digest.update(buffer, 0, read);
                    output.write(buffer, 0, read);
                }
                if (count != asset.size() ||
                    !("sha256:" + HexFormat.of().formatHex(digest.digest())).equalsIgnoreCase(asset.digest())) throw new UpstreamException(UpstreamErrorCode.UPSTREAM_ASSET_INTEGRITY);
            }
        } finally {
            request.disconnect();
        }
    }
}
