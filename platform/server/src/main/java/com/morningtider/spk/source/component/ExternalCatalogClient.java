package com.morningtider.spk.source.component;

import com.morningtider.spk.source.exception.ExternalSourceErrorCode;
import com.morningtider.spk.source.exception.ExternalSourceException;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URI;
import java.time.Duration;
import java.util.Arrays;
import java.util.Locale;
import java.util.Set;
import java.util.stream.Collectors;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * 从部署明确允许的 HTTPS 主机读取 DSM 目录。
 */
@Component
public class ExternalCatalogClient {

    private static final int MAX_BYTES = 2 * 1024 * 1024;
    private static final Duration DEADLINE = Duration.ofSeconds(15);

    @Value("${SPK_EXTERNAL_CATALOG_HOSTS:}")
    private String configuredHosts;

    /**
     * 获取目录快照，限制响应大小、读取时间和访问主机。
     *
     * @param uri 带机型参数的目录地址
     * @return 原始目录 JSON
     * @throws ExternalSourceException 地址不允许或来源无法读取时抛出
     */
    public byte[] fetch(URI uri) {
        Set<String> allowedHosts = Arrays.stream(configuredHosts.split(","))
            .map(host -> host.strip().toLowerCase(Locale.ROOT))
            .filter(host -> !host.isEmpty())
            .collect(Collectors.toUnmodifiableSet());
        if (!"https".equalsIgnoreCase(uri.getScheme()) ||
            uri.getHost() == null ||
            !allowedHosts.contains(uri.getHost().toLowerCase(Locale.ROOT)) ||
            uri.getUserInfo() != null ||
            uri.getFragment() != null ||
            (uri.getPort() != -1 && uri.getPort() != 443)) {
            throw new ExternalSourceException(ExternalSourceErrorCode.EXTERNAL_HOST_NOT_ALLOWED);
        }
        try {
            return read(uri);
        } catch (IOException exception) {
            throw new ExternalSourceException(ExternalSourceErrorCode.EXTERNAL_CATALOG_UNAVAILABLE,
                exception);
        }
    }

    private byte[] read(URI uri) throws IOException {
        HttpURLConnection connection = (HttpURLConnection) uri
            .toURL()
            .openConnection();
        connection.setInstanceFollowRedirects(false);
        connection.setConnectTimeout(4000);
        connection.setReadTimeout(4000);
        connection.setRequestProperty("Accept", "application/json");
        long started = System.nanoTime();
        try {
            if (connection.getResponseCode() != HttpURLConnection.HTTP_OK ||
                connection.getContentLengthLong() > MAX_BYTES) {
                throw new ExternalSourceException(ExternalSourceErrorCode.EXTERNAL_CATALOG_UNAVAILABLE);
            }
            try (InputStream body = connection.getInputStream()) {
                ByteArrayOutputStream bytes = new ByteArrayOutputStream();
                byte[] buffer = new byte[8192];
                int read;
                while ((read = body.read(buffer)) != -1) {
                    if (bytes.size() + read > MAX_BYTES ||
                        System.nanoTime() - started > DEADLINE.toNanos()) {
                        throw new ExternalSourceException(ExternalSourceErrorCode.EXTERNAL_CATALOG_UNAVAILABLE);
                    }
                    bytes.write(buffer, 0, read);
                }
                return bytes.toByteArray();
            }
        } finally {
            connection.disconnect();
        }
    }
}
