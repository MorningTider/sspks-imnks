package com.morningtider.spk.build.component;

import com.morningtider.spk.build.dto.BuildDependencyArchiveDto.Mirror;
import com.morningtider.spk.build.exception.BuildErrorCode;
import com.morningtider.spk.build.exception.BuildException;
import jakarta.annotation.PostConstruct;
import java.io.FilterInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.InetSocketAddress;
import java.net.Proxy;
import java.net.URI;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.function.BiFunction;
import javax.net.ssl.HttpsURLConnection;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * 从明确允许的 HTTPS 镜像读取依赖归档，归档验证仍由存储服务负责。
 */
@Component
public class BuildDependencyMirrorClient {

    private static final Duration DEADLINE = Duration.ofSeconds(90);
    private static final int CONNECTION_TIMEOUT_MS = 5_000;
    private static final Set<String> REGISTRIES = Set.of("https://registry.npmjs.org",
        "https://files.pythonhosted.org");

    @Value("${SPK_BUILD_DEPENDENCY_MIRROR_ORIGINS:}")
    private String allowedOrigins;

    @Value("${SPK_BUILD_DEPENDENCY_MIRROR_TOKENS:}")
    private String tokenConfiguration;

    @Value("${SPK_BUILD_DEPENDENCY_HTTPS_PROXY:}")
    private String proxyAddress;

    private final Map<String, String> tokensByOrigin = new LinkedHashMap<>();
    private Proxy proxy = Proxy.NO_PROXY;

    /**
     * 校验部署配置并建立独立的镜像访问与认证范围。
     */
    @PostConstruct
    public void configure() {
        for (String entry : allowedOrigins.split(",")) {
            if (!entry.isBlank()) {
                tokensByOrigin.put(configuredOrigin(entry), null);
            }
        }
        for (String entry : tokenConfiguration.split(",")) {
            if (entry.isBlank()) {
                continue;
            }
            String[] pair = entry.strip().split("=", 2);
            if (pair.length != 2 ||
                pair[1].length() > 2048 ||
                !pair[1].matches("[A-Za-z0-9._~+/-]+=*")) {
                throw invalidConfiguration("SPK_BUILD_DEPENDENCY_MIRROR_TOKENS");
            }
            String origin = configuredOrigin(pair[0]);
            if (!tokensByOrigin.containsKey(origin) ||
                tokensByOrigin.get(origin) != null) {
                throw invalidConfiguration("SPK_BUILD_DEPENDENCY_MIRROR_TOKENS");
            }
            tokensByOrigin.put(origin, pair[1]);
        }
        if (!proxyAddress.isBlank()) {
            URI uri = parse(proxyAddress);
            if (uri == null ||
                !"http".equalsIgnoreCase(uri.getScheme()) ||
                !cleanAuthority(uri) ||
                uri.getPort() < 1 ||
                !uri.getRawPath().isEmpty()) {
                throw invalidConfiguration("SPK_BUILD_DEPENDENCY_HTTPS_PROXY");
            }
            proxy = new Proxy(Proxy.Type.HTTP,
                InetSocketAddress.createUnresolved(uri.getHost(), uri.getPort()));
        }
    }

    /**
     * 展示可用镜像及是否绑定认证。
     *
     * @return 镜像来源和认证状态
     */
    public List<Mirror> mirrors() {
        return tokensByOrigin
            .entrySet()
            .stream()
            .map(entry -> new Mirror(entry.getKey(), entry.getValue() != null))
            .toList();
    }

    /**
     * 报告镜像请求是否使用独立代理。
     *
     * @return 代理是否启用
     */
    public boolean usesProxy() {
        return proxy != Proxy.NO_PROXY;
    }

    /**
     * 访问受信来源并将原始归档流交给调用方。
     *
     * @param address 归档的 HTTPS 地址
     * @param read 读取并校验归档流的操作
     * @param <T> 校验成功后返回的业务结果
     * @return 调用方读取的结果
     */
    public <T> T read(String address, BiFunction<InputStream, Long, T> read) {
        return read(address, read, false);
    }

    /**
     * 为锁文件读取精确的包文件。默认仅访问公共包存储和经部署授权的镜像。
     *
     * @param address 包文件 HTTPS 地址
     * @param read 读取并核验下载内容的操作
     * @param <T> 调用返回类型
     * @return 经读取处理的结果
     */
    public <T> T readRegistry(String address,
        BiFunction<InputStream, Long, T> read) {
        return read(address, read, true);
    }

    /**
     * 判断锁定依赖是否来自无需认证的公共包存储。
     *
     * @param address 包文件 HTTPS 地址
     * @return 当前允许离线复用该来源的内容时返回 true
     */
    public boolean isUnauthenticatedRegistry(String address) {
        String registry = origin(parse(address));
        return (registry != null &&
            REGISTRIES.contains(registry) &&
            tokensByOrigin.get(registry) == null);
    }

    private <T> T read(String address,
        BiFunction<InputStream, Long, T> read,
        boolean registry) {
        URI uri = parse(address);
        String allowed = origin(uri);
        if (allowed == null ||
            uri.getRawPath().isEmpty() ||
            "/".equals(uri.getRawPath()) ||
            (!tokensByOrigin.containsKey(allowed) &&
                (!registry || !REGISTRIES.contains(allowed)))) {
            throw new BuildException(BuildErrorCode.BUILD_DEPENDENCY_MIRROR_FORBIDDEN);
        }
        HttpsURLConnection connection = null;
        long started = System.nanoTime();
        try {
            connection = (HttpsURLConnection) uri.toURL().openConnection(proxy);
            connection.setInstanceFollowRedirects(false);
            connection.setConnectTimeout(CONNECTION_TIMEOUT_MS);
            connection.setReadTimeout(CONNECTION_TIMEOUT_MS);
            connection.setRequestProperty("Accept",
                "application/gzip, application/octet-stream");
            connection.setRequestProperty("Accept-Encoding", "identity");
            String token = tokensByOrigin.get(allowed);
            if (token != null) {
                connection.setRequestProperty("Authorization",
                    "Bearer " + token);
            }
            int status = connection.getResponseCode();
            if (status == 401 || status == 403 || status == 407) {
                throw new BuildException(BuildErrorCode.BUILD_DEPENDENCY_MIRROR_AUTH);
            }
            String encoding = connection.getContentEncoding();
            long size = connection.getContentLengthLong();
            if (status != 200 ||
                size <= 0 ||
                (encoding != null && !"identity".equalsIgnoreCase(encoding))) {
                throw new BuildException(BuildErrorCode.BUILD_DEPENDENCY_MIRROR_UNAVAILABLE);
            }
            try (InputStream response = new MirrorInput(connection.getInputStream(),
                    started,
                    size)) {
                return read.apply(response, size);
            }
        } catch (IOException error) {
            throw new BuildException(BuildErrorCode.BUILD_DEPENDENCY_MIRROR_UNAVAILABLE,
                error);
        } finally {
            if (connection != null) {
                connection.disconnect();
            }
        }
    }

    private static final class MirrorInput extends FilterInputStream {

        private final long started;
        private long remaining;

        private MirrorInput(InputStream input, long started, long size) {
            super(input);
            this.started = started;
            this.remaining = size;
        }

        @Override
        public int read() {
            try {
                int value = in.read();
                count(value < 0 ? -1 : 1);
                return value;
            } catch (IOException error) {
                throw new BuildException(BuildErrorCode.BUILD_DEPENDENCY_MIRROR_UNAVAILABLE,
                    error);
            }
        }

        @Override
        public int read(byte[] bytes, int offset, int count) {
            try {
                int read = in.read(bytes, offset, count);
                count(read);
                return read;
            } catch (IOException error) {
                throw new BuildException(BuildErrorCode.BUILD_DEPENDENCY_MIRROR_UNAVAILABLE,
                    error);
            }
        }

        private void count(int read) {
            if (System.nanoTime() - started > DEADLINE.toNanos() ||
                read > remaining ||
                (read == -1 && remaining != 0)) {
                throw new BuildException(BuildErrorCode.BUILD_DEPENDENCY_MIRROR_UNAVAILABLE);
            }
            if (read > 0) {
                remaining -= read;
            }
        }
    }

    private static URI parse(String address) {
        if (address == null || address.length() > 2048) {
            return null;
        }
        try {
            return URI.create(address.strip());
        } catch (IllegalArgumentException error) {
            return null;
        }
    }

    private static String configuredOrigin(String address) {
        URI uri = parse(address);
        String origin = origin(uri);
        if (origin == null ||
            (!uri.getRawPath().isEmpty() && !"/".equals(uri.getRawPath()))) {
            throw invalidConfiguration("SPK_BUILD_DEPENDENCY_MIRROR_ORIGINS");
        }
        return origin;
    }

    private static String origin(URI uri) {
        if (uri == null ||
            !"https".equalsIgnoreCase(uri.getScheme()) ||
            !cleanAuthority(uri)) {
            return null;
        }
        String host = uri.getHost().toLowerCase(Locale.ROOT);
        return ("https://" +
            host +
            (uri.getPort() == -1 || uri.getPort() == 443
                ? ""
                : ":" + uri.getPort()));
    }

    private static boolean cleanAuthority(URI uri) {
        return (uri.getHost() != null &&
            uri.getPort() != 0 &&
            uri.getPort() <= 65535 &&
            uri.getRawUserInfo() == null &&
            uri.getRawFragment() == null &&
            uri.getRawQuery() == null);
    }

    private static IllegalArgumentException invalidConfiguration(String key) {
        return new IllegalArgumentException(key + " 的 HTTPS 依赖镜像配置无效");
    }
}
