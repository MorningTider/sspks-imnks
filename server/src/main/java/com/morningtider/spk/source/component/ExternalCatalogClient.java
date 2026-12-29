package com.morningtider.spk.source.component;

import com.morningtider.spk.platform.component.DeploymentProxies;
import com.morningtider.spk.platform.dto.ServicePolicy;
import com.morningtider.spk.platform.service.PlatformSettingsService;
import com.morningtider.spk.source.exception.ExternalSourceErrorCode;
import com.morningtider.spk.source.exception.ExternalSourceException;
import jakarta.annotation.Resource;
import java.io.ByteArrayOutputStream;
import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.InetSocketAddress;
import java.net.Proxy;
import java.net.SocketTimeoutException;
import java.net.URI;
import java.net.URL;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.Duration;
import java.util.Arrays;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;

/**
 * 从部署明确允许的 HTTPS 主机读取 DSM 目录和安装包。
 */
@Component
public class ExternalCatalogClient {

    @Resource
    private PlatformSettingsService platformPolicy;

    private ServicePolicy options() {
        return platformPolicy == null
            ? ServicePolicy.defaults()
            : platformPolicy.automation().services();
    }

    private static final int MAX_BYTES = 2 * 1024 * 1024;
    private static final long MAX_PACKAGE_BYTES = 1024L * 1024 * 1024;
    private static final int PACKAGE_ATTEMPTS = 3;

    @Resource
    private DeploymentProxies proxies;

    @Value("${SPK_EXTERNAL_CATALOG_HOSTS:}")
    private String configuredHosts;

    @Value("${SPK_EXTERNAL_PACKAGE_HOSTS:}")
    private String packageHosts;

    private Proxy proxy;

    @Value("${SPK_EXTERNAL_HTTPS_PROXY:}")
    void configureProxy(String address) {
        if (address.isBlank()) {
            return;
        }
        String message = "SPK_EXTERNAL_HTTPS_PROXY 必须为 http://主机:端口";
        URI uri;
        try {
            uri = URI.create(address);
        } catch (IllegalArgumentException exception) {
            throw new IllegalArgumentException(message);
        }
        if (!"http".equals(uri.getScheme()) ||
            uri.getHost() == null ||
            uri.getPort() < 1 ||
            uri.getPort() > 65535 ||
            uri.getRawUserInfo() != null ||
            uri.getRawQuery() != null ||
            uri.getRawFragment() != null ||
            !uri.getRawPath().isEmpty()) {
            throw new IllegalArgumentException(message);
        }
        proxy = new Proxy(Proxy.Type.HTTP,
            InetSocketAddress.createUnresolved(uri.getHost(), uri.getPort()));
    }

    /**
     * 获取目录快照，限制响应大小、读取时间和访问主机。
     *
     * @param uri 带机型参数的目录地址
     * @return 原始目录 JSON
     * @throws ExternalSourceException 地址不允许或来源无法读取时抛出
     */
    public byte[] fetch(URI uri) {
        return fetch(uri, null);
    }

    /**
     * 获取 HTTPS 目录快照，必要时发送目录令牌。
     *
     * @param uri 带机型参数的目录地址
     * @param token 目录 Bearer 令牌，可为空
     * @return 原始目录 JSON
     */
    public byte[] fetch(URI uri, String token) {
        return fetch(uri, token, "application/json");
    }

    /**
     * 读取允许访问的下载页，沿用目录的大小、超时和连接限制。
     *
     * @param uri 页面地址
     * @return 原始 HTML 字节
     */
    public byte[] fetchPage(URI uri) {
        return fetch(uri, null, "text/html");
    }

    private byte[] fetch(URI uri, String token, String mediaType) {
        validateCatalogUri(uri);
        try {
            return read(uri, token, mediaType, null, Map.of(), 4000);
        } catch (IOException exception) {
            throw new ExternalSourceException(ExternalSourceErrorCode.EXTERNAL_CATALOG_UNAVAILABLE,
                exception);
        }
    }

    /**
     * 将允许来源的 SPK 流式下载至暂存文件。
     *
     * @param uri 目录声明的 HTTPS 文件地址
     * @param target 平台创建的暂存文件
     * @param expectedSize 目录声明的文件大小，可为空
     * @throws ExternalSourceException 地址不受信任或下载失败时抛出
     */
    // prettier-ignore
    public void download(URI uri
            , Path target
            , Long expectedSize) {
        download(uri, target, expectedSize, null);
    }

    /**
     * 使用可选令牌下载经过服务层授权的 SPK。
     *
     * @param uri 安装包地址
     * @param target 暂存文件
     * @param expectedSize 目录声明大小
     * @param token 同源下载令牌，可为空
     */
    public void download(URI uri,
        Path target,
        Long expectedSize,
        String token) {
        validatePackageUri(uri);
        long limit = expectedSize == null ? MAX_PACKAGE_BYTES : expectedSize;
        if (limit <= 0 || limit > MAX_PACKAGE_BYTES) {
            throw new ExternalSourceException(ExternalSourceErrorCode.EXTERNAL_PACKAGE_MISMATCH);
        }
        long started = System.nanoTime();
        long packageLimit = Duration.ofSeconds(options().packageSeconds()).toNanos();
        for (int attempt = 1; attempt <= PACKAGE_ATTEMPTS; attempt++) {
            try {
                long offset = expectedSize == null ? 0 : Files.size(target);
                downloadBody(uri,
                    target,
                    offset < limit ? offset : 0,
                    limit,
                    expectedSize,
                    started,
                    packageLimit,
                    token);
                return;
            } catch (IOException exception) {
                if (attempt == PACKAGE_ATTEMPTS ||
                    System.nanoTime() - started > packageLimit) {
                    throw new ExternalSourceException(ExternalSourceErrorCode.EXTERNAL_PACKAGE_UNAVAILABLE,
                        exception);
                }
            }
        }
    }

    /**
     * 校验地址是否属于可访问的远程目录来源。
     *
     * @param uri 目录地址
     */
    public void validateCatalogUri(URI uri) {
        validateHost(uri, configuredHosts);
    }

    /** 服务端探测与实际下载使用相同的显式安装包主机白名单。 */
    void validatePackageUri(URI uri) {
        validateHost(uri, packageHosts);
    }

    /** 同源下载可直接交给 DSM，跨域下载需显式允许其主机和端口。 */
    public boolean publicDownload(URI source, URI link) {
        if (!"https".equalsIgnoreCase(link.getScheme()) ||
            link.getHost() == null ||
            link.getRawUserInfo() != null ||
            link.getRawFragment() != null) return false;
        return (authority(source).equals(authority(link)) ||
            allowed(link, packageHosts));
    }

    private String authority(URI uri) {
        int port = uri.getPort();
        return (uri.getHost().toLowerCase(Locale.ROOT) +
            (port == -1 || port == 443 ? "" : ":" + port));
    }

    private boolean allowed(URI uri, String hosts) {
        Set<String> allowedHosts = Arrays.stream(hosts.split(","))
            .map(host -> host.strip().toLowerCase(Locale.ROOT))
            .filter(host -> !host.isEmpty())
            .collect(Collectors.toUnmodifiableSet());
        return (allowedHosts.contains(authority(uri)) ||
            ((uri.getPort() == -1 || uri.getPort() == 443) &&
                allowedHosts.contains(authority(uri) + ":443")));
    }

    private void validateHost(URI uri, String hosts) {
        if (!"https".equalsIgnoreCase(uri.getScheme()) ||
            uri.getHost() == null ||
            uri.getUserInfo() != null ||
            uri.getFragment() != null ||
            uri.getPort() == 0 ||
            uri.getPort() > 65535 ||
            !allowed(uri, hosts)) {
            throw new ExternalSourceException(ExternalSourceErrorCode.EXTERNAL_HOST_NOT_ALLOWED);
        }
    }

    /** 将一次核验的出口和时限绑定到同一份服务配置。 */
    record Route(Proxy proxy, int catalogSeconds) {}

    Route route() {
        ServicePolicy policy = options();
        Proxy selected =
            proxies == null
                ? proxy
                : proxies.resolve(policy.externalProxy(), proxy);
        return new Route(selected, policy.catalogSeconds());
    }

    HttpURLConnection connect(URI uri, String mediaType) throws IOException {
        return connect(uri, mediaType, route().proxy());
    }

    HttpURLConnection connect(URI uri,
        String mediaType,
        Proxy selected) throws IOException {
        URL url = uri.toURL();
        HttpURLConnection connection = (HttpURLConnection) (selected == null
                ? url.openConnection()
                : url.openConnection(selected));
        connection.setInstanceFollowRedirects(false);
        connection.setConnectTimeout(4000);
        connection.setReadTimeout(4000);
        connection.setRequestProperty("Accept", mediaType);
        return connection;
    }

    // prettier-ignore
    private void downloadBody(URI uri
            , Path target
            , long offset
            , long limit
            , Long expectedSize
            , long started
            , long packageLimit
            , String token) throws IOException {
        HttpURLConnection connection = connect(uri, "application/octet-stream");
        connection.setRequestProperty("Accept-Encoding", "identity");
        if (token != null) {
            connection.setRequestProperty("Authorization", "Bearer " + token);
        }
        if (offset > 0) {
            connection.setRequestProperty("Range", "bytes=" + offset + "-");
        }
        try {
            int status = readStatus(connection);
            if (status == HttpURLConnection.HTTP_UNAUTHORIZED || status == HttpURLConnection.HTTP_FORBIDDEN) {
                throw new ExternalSourceException(ExternalSourceErrorCode.EXTERNAL_PACKAGE_AUTH_REJECTED);
            }
            if (status == HttpURLConnection.HTTP_OK) {
                offset = 0;
            } else if (status != HttpURLConnection.HTTP_PARTIAL || offset == 0 ||
                    !("bytes " + offset + "-" + (limit - 1) + "/" + limit).equals(connection.getHeaderField("Content-Range"))) {
                throw new ExternalSourceException(ExternalSourceErrorCode.EXTERNAL_PACKAGE_UNAVAILABLE);
            }
            long responseLength = connection.getContentLengthLong();
            if (responseLength > limit - offset ||
                    (expectedSize != null && responseLength >= 0 && responseLength != limit - offset)) {
                throw new ExternalSourceException(ExternalSourceErrorCode.EXTERNAL_PACKAGE_UNAVAILABLE);
            }
            try (InputStream body = connection.getInputStream();
                    OutputStream file = Files.newOutputStream(target, StandardOpenOption.WRITE,
                        offset == 0 ? StandardOpenOption.TRUNCATE_EXISTING : StandardOpenOption.APPEND)) {
                byte[] buffer = new byte[65536];
                long received = offset;
                int read;
                while ((read = body.read(buffer)) != -1) {
                    received += read;
                    if (received > limit || System.nanoTime() - started > packageLimit) {
                        throw new ExternalSourceException(ExternalSourceErrorCode.EXTERNAL_PACKAGE_UNAVAILABLE);
                    }
                    file.write(buffer, 0, read);
                }
                if ((expectedSize != null && received != expectedSize) ||
                        (responseLength >= 0 && received - offset != responseLength)) {
                    throw new EOFException("Incomplete SPK response");
                }
            }
        } finally {
            connection.disconnect();
        }
    }

    private int readStatus(HttpURLConnection connection) throws IOException {
        int status = connection.getResponseCode();
        if (status == HttpStatus.TOO_MANY_REQUESTS.value()) {
            throw new ExternalSourceException(ExternalSourceErrorCode.EXTERNAL_SOURCE_RATE_LIMITED);
        }
        return status;
    }

    /** 受限公开目录请求，不附加令牌，不跟随重定向。 */
    byte[] directory(URI uri,
        String type,
        byte[] form,
        Map<String, String> headers,
        int timeoutMillis) throws IOException {
        validateCatalogUri(uri);
        return read(uri, null, type, form, headers, timeoutMillis);
    }

    private byte[] read(URI uri,
        String token,
        String mediaType,
        byte[] form,
        Map<String, String> headers,
        int timeoutMillis) throws IOException {
        long catalogLimit = Duration.ofSeconds(options().catalogSeconds()).toNanos();
        HttpURLConnection connection = connect(uri, mediaType);
        long started = System.nanoTime();
        try {
            connection.setConnectTimeout(timeoutMillis);
            connection.setReadTimeout(timeoutMillis);
            headers.forEach(connection::setRequestProperty);
            if (form != null) {
                connection.setRequestMethod("POST");
                connection.setDoOutput(true);
                connection.setFixedLengthStreamingMode(form.length);
                connection.setRequestProperty("Content-Type",
                    "application/x-www-form-urlencoded; charset=UTF-8");
                try (OutputStream output = connection.getOutputStream()) {
                    output.write(form);
                }
            }
            if (token != null) {
                connection.setRequestProperty("Authorization",
                    "Bearer " + token);
            }
            int status = readStatus(connection);
            if (status >= 300 && status < 400) {
                throw new ExternalSourceException(ExternalSourceErrorCode.EXTERNAL_ADAPTER_REDIRECT);
            }
            if (status == HttpURLConnection.HTTP_BAD_METHOD) {
                throw new ExternalSourceException(ExternalSourceErrorCode.EXTERNAL_ADAPTER_METHOD);
            }
            if (status == HttpURLConnection.HTTP_UNAUTHORIZED ||
                status == HttpURLConnection.HTTP_FORBIDDEN) {
                throw new ExternalSourceException(ExternalSourceErrorCode.EXTERNAL_CATALOG_AUTH_REJECTED);
            }
            if (status != HttpURLConnection.HTTP_OK) {
                throw new ExternalSourceException(ExternalSourceErrorCode.EXTERNAL_CATALOG_UNAVAILABLE);
            }
            return catalogBody(connection, started + catalogLimit);
        } finally {
            connection.disconnect();
        }
    }

    /** 对目录声明长度和实际字节数同时设限，拒绝超时返回的数据。 */
    static byte[] catalogBody(HttpURLConnection connection,
        long deadline) throws IOException {
        if (connection.getContentLengthLong() > MAX_BYTES) {
            throw new ExternalSourceException(ExternalSourceErrorCode.EXTERNAL_CATALOG_UNAVAILABLE);
        }
        try (InputStream body = connection.getInputStream()) {
            ByteArrayOutputStream bytes = new ByteArrayOutputStream();
            byte[] buffer = new byte[8192];
            while (true) {
                if (deadline - System.nanoTime() <= 0) throw new SocketTimeoutException();
                int read = body.read(buffer);
                if (deadline - System.nanoTime() <= 0) throw new SocketTimeoutException();
                if (read == -1) return bytes.toByteArray();
                if (bytes.size() + read > MAX_BYTES) {
                    throw new ExternalSourceException(ExternalSourceErrorCode.EXTERNAL_CATALOG_UNAVAILABLE);
                }
                bytes.write(buffer, 0, read);
            }
        }
    }
}
