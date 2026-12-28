package com.morningtider.spk.build.component;

import com.morningtider.spk.build.dto.BuildDependencyArchiveDto.Mirror;
import com.morningtider.spk.build.exception.BuildErrorCode;
import com.morningtider.spk.build.exception.BuildException;
import com.morningtider.spk.platform.component.DeploymentProxies;
import com.morningtider.spk.platform.dto.AutomationSettings;
import com.morningtider.spk.platform.dto.RuntimePolicy;
import com.morningtider.spk.platform.mapper.DependencyMirrorMapper.Binding;
import com.morningtider.spk.platform.service.DependencyMirrorService;
import com.morningtider.spk.platform.service.PlatformSettingsService;
import jakarta.annotation.PostConstruct;
import jakarta.annotation.Resource;
import java.io.FilterInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.Proxy;
import java.net.SocketException;
import java.net.SocketTimeoutException;
import java.net.URI;
import java.net.UnknownHostException;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.BiFunction;
import javax.net.ssl.HttpsURLConnection;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * 从明确允许的 HTTPS 镜像读取依赖归档，归档验证仍由存储服务负责。
 */
@Component
public class BuildDependencyMirrorClient {

    @Resource
    private PlatformSettingsService settings;

    @Resource
    private DependencyMirrorService managed;

    private final Map<String, Binding> targets = new LinkedHashMap<>();
    private final Map<String, String> unlocked = new LinkedHashMap<>();

    /** 有部署白名单或独立代理时，保留原有出口限制。 */
    public boolean acceptsPublicMirrors() {
        return tokensByOrigin.isEmpty() && !usesProxy();
    }

    /** 新增的镜像只能作为锁文件的映射目标，禁止地址字面量和非标准端口。 */
    public void validateMirror(String address) {
        URI uri = parse(address);
        if (!acceptsPublicMirrors() ||
            !address.equals(origin(uri)) ||
            uri.getPort() != -1 ||
            !uri.getHost().matches("[a-z0-9.-]+[.][a-z]{2,63}") ||
            RuntimePolicy.PUBLIC_ORIGINS.contains(address)) {
            throw new BuildException(BuildErrorCode.BUILD_MIRROR_ADDRESS);
        }
    }

    private RuntimePolicy policy = RuntimePolicy.defaults();
    private long startedAt;
    private final Map<String, RuntimePolicy.Route> routes =
        new LinkedHashMap<>();

    @Value("${SPK_BUILD_DEPENDENCY_MIRROR_ORIGINS:}")
    private String allowedOrigins;

    @Value("${SPK_BUILD_DEPENDENCY_MIRROR_TOKENS:}")
    private String tokenConfiguration;

    @Value("${SPK_BUILD_DEPENDENCY_HTTPS_PROXY:}")
    private String proxyAddress;

    private final Map<String, String> tokensByOrigin = new LinkedHashMap<>();

    @Resource
    private DeploymentProxies proxies;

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

    /** 检查规范化后是否有重复源、未授权目标或凭证跨域。 */
    public void validateRoutes(RuntimePolicy runtime) {
        snapshot(runtime);
    }

    /** 同一次批量下载共用固定策略。 */
    public BuildDependencyMirrorClient snapshot() {
        if (settings == null) return this;
        AutomationSettings snapshot = settings.automation();
        BuildDependencyMirrorClient client = snapshot(snapshot.runtime());
        if (snapshot.services().dependencyProxy() != null) {
            if (snapshot.services().usesDependencyProxy() &&
                !client.targets.isEmpty()) throw new BuildException(BuildErrorCode.BUILD_DEPENDENCY_MIRROR_FORBIDDEN);
            client.proxy = proxies.resolve(snapshot.services().dependencyProxy(),
                proxy);
        }
        return client;
    }

    BuildDependencyMirrorClient snapshot(RuntimePolicy runtime) {
        BuildDependencyMirrorClient copy = new BuildDependencyMirrorClient();
        copy.tokensByOrigin.putAll(tokensByOrigin);
        copy.managed = managed;
        if (managed != null && acceptsPublicMirrors()) {
            for (Binding item : managed.bindings()) {
                validateMirror(item.origin());
                copy.targets.put(item.origin(), item);
            }
        }
        copy.proxy = proxy;
        copy.policy = runtime;
        copy.startedAt = System.nanoTime();
        for (RuntimePolicy.Route route : runtime.routes()) {
            String source = origin(parse(route.source()));
            String destination = origin(parse(route.destination()));
            if (source == null ||
                !source.equals(route.source()) ||
                destination == null ||
                !destination.equals(route.destination()) ||
                !(RuntimePolicy.PUBLIC_ORIGINS.contains(source) ||
                    tokensByOrigin.containsKey(source)) ||
                !(source.equals(destination) ||
                    tokensByOrigin.containsKey(destination) ||
                    copy.targets.containsKey(destination)) ||
                copy.routes.putIfAbsent(source, route) != null) {
                throw new BuildException(BuildErrorCode.BUILD_DEPENDENCY_MIRROR_FORBIDDEN);
            }
        }
        return copy;
    }

    /** 返回该批次统一的单调时钟截止时间。 */
    public long deadline() {
        return ((startedAt == 0 ? System.nanoTime() : startedAt) +
            Duration.ofSeconds(policy.batchSeconds()).toNanos());
    }

    private boolean enabled(String origin) {
        RuntimePolicy.Route rule = routes.get(origin);
        return rule == null || rule.enabled();
    }

    /** 保留原始编码路径，认证仅按最终目的地查找。 */
    URI destination(String address, boolean registry) {
        URI uri = parse(address);
        String source = origin(uri);
        if (source == null ||
            uri.getRawPath().length() < 2 ||
            !enabled(source) ||
            (!tokensByOrigin.containsKey(source) &&
                (!registry || !RuntimePolicy.PUBLIC_ORIGINS.contains(source)))) {
            throw new BuildException(BuildErrorCode.BUILD_DEPENDENCY_MIRROR_FORBIDDEN);
        }
        RuntimePolicy.Route route = routes.get(source);
        if (!registry || route == null) return uri;
        if (!enabled(route.destination())) throw new BuildException(BuildErrorCode.BUILD_DEPENDENCY_MIRROR_FORBIDDEN);
        return URI.create(route.destination() + uri.getRawPath());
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
        return snapshot().read(address, read, false);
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
        return snapshot().read(address, read, true);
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
            RuntimePolicy.PUBLIC_ORIGINS.contains(registry) &&
            enabled(registry) &&
            (!routes.containsKey(registry) ||
                routes.get(registry).destination().equals(registry)) &&
            tokensByOrigin.get(registry) == null);
    }

    private HttpsURLConnection open(URI target,
        long expires) throws IOException {
        String allowed = origin(target);
        Binding item = targets.get(allowed);
        String token = tokensByOrigin.get(allowed);
        if (item != null) {
            if (!managed.bindings().contains(item)) throw new BuildException(BuildErrorCode.BUILD_DEPENDENCY_MIRROR_FORBIDDEN);
            for (InetAddress address : InetAddress.getAllByName(target.getHost())) {
                PublicMirrorSockets.requirePublic(address);
            }
            if (item.ciphertext() != null) token = unlocked.computeIfAbsent(allowed,
                id -> managed.token(item));
        }
        HttpsURLConnection connection = (HttpsURLConnection) target
            .toURL()
            .openConnection(proxy);
        if (item != null) connection.setSSLSocketFactory(PublicMirrorSockets.INSTANCE);
        connection.setInstanceFollowRedirects(false);
        connection.setUseCaches(false);
        connection.setConnectTimeout(timeout(policy.connectSeconds(), expires));
        connection.setReadTimeout(timeout(policy.readSeconds(), expires));
        if (token != null) connection.setRequestProperty("Authorization",
            "Bearer " + token);
        return connection;
    }

    /** 仅探测已登记的 HTTPS 根路径，不跟随跳转或读取响应正文。 */
    public int probe(String address) {
        if (!address.equals(origin(parse(address))) ||
            !enabled(address) ||
            !(targets.containsKey(address) ||
                tokensByOrigin.containsKey(address) ||
                RuntimePolicy.PUBLIC_ORIGINS.contains(address))) {
            throw new BuildException(BuildErrorCode.BUILD_DEPENDENCY_MIRROR_FORBIDDEN);
        }
        HttpsURLConnection connection = null;
        try {
            connection = open(URI.create(address + "/"),
                Math.min(deadline(),
                    System.nanoTime() + Duration.ofSeconds(10).toNanos()));
            connection.setRequestMethod("HEAD");
            return connection.getResponseCode();
        } catch (IOException error) {
            throw new BuildException(BuildErrorCode.BUILD_DEPENDENCY_MIRROR_UNAVAILABLE,
                error);
        } finally {
            if (connection != null) connection.disconnect();
        }
    }

    private <T> T read(String address,
        BiFunction<InputStream, Long, T> read,
        boolean registry) {
        URI uri = destination(address, registry);
        long expires = Math.min(deadline(),
            System.nanoTime() +
                Duration.ofSeconds(policy.fileSeconds()).toNanos());
        for (int attempt = 1; ; attempt++) {
            HttpsURLConnection connection = null;
            boolean consuming = false;
            long delay = 250L * attempt;
            try {
                connection = open(uri, expires);
                connection.setRequestProperty("Accept",
                    "application/gzip, application/octet-stream");
                connection.setRequestProperty("Accept-Encoding", "identity");
                connection.connect();
                connection.setReadTimeout(timeout(policy.readSeconds(), expires));
                int status = connection.getResponseCode();
                if (status == 401 || status == 403 || status == 407) {
                    throw new BuildException(BuildErrorCode.BUILD_DEPENDENCY_MIRROR_AUTH);
                }
                if (status == 200) {
                    String encoding = connection.getContentEncoding();
                    long size = connection.getContentLengthLong();
                    if (size <= 0 ||
                        (encoding != null &&
                            !"identity".equalsIgnoreCase(encoding))) {
                        throw new BuildException(BuildErrorCode.BUILD_DEPENDENCY_MIRROR_UNAVAILABLE);
                    }
                    try (InputStream response = new MirrorInput(connection.getInputStream(),
                            expires,
                            size)) {
                        // 回调可能已写入归档，后续任何异常均不得重放。
                        consuming = true;
                        return read.apply(response, size);
                    }
                }
                if (attempt >= 3 || !transientStatus(status)) {
                    throw new BuildException(BuildErrorCode.BUILD_DEPENDENCY_MIRROR_UNAVAILABLE);
                }
                delay = retryDelay(connection, delay);
            } catch (IOException error) {
                if (consuming ||
                    attempt >= 3 ||
                    !(error instanceof SocketException ||
                        error instanceof SocketTimeoutException ||
                        error instanceof UnknownHostException)) {
                    throw new BuildException(BuildErrorCode.BUILD_DEPENDENCY_MIRROR_UNAVAILABLE,
                        error);
                }
            } finally {
                if (connection != null) connection.disconnect();
            }
            if (delay >= (expires - System.nanoTime()) / 1_000_000) {
                throw new BuildException(BuildErrorCode.BUILD_DEPENDENCY_LOCK_TIMEOUT);
            }
            try {
                Thread.sleep(delay);
            } catch (InterruptedException error) {
                Thread.currentThread().interrupt();
                throw new BuildException(BuildErrorCode.BUILD_DEPENDENCY_MIRROR_UNAVAILABLE,
                    error);
            }
        }
    }

    private static boolean transientStatus(int status) {
        return switch (status) {
            case 408, 429, 500, 502, 503, 504 -> true;
            default -> false;
        };
    }

    private static long retryDelay(HttpsURLConnection connection,
        long minimum) {
        String header = connection.getHeaderField("Retry-After");
        if (header == null) return minimum;
        try {
            long seconds = Long.parseLong(header.trim());
            if (seconds >= 0) return Math.max(minimum,
                Math.multiplyExact(seconds, 1000));
        } catch (ArithmeticException | NumberFormatException ignored) {
            long date = connection.getHeaderFieldDate("Retry-After", -1);
            if (date >= 0) return Math.max(minimum,
                date - System.currentTimeMillis());
        }
        throw new BuildException(BuildErrorCode.BUILD_DEPENDENCY_MIRROR_UNAVAILABLE);
    }

    private static int timeout(int seconds, long expires) {
        long remaining = (expires - System.nanoTime()) / 1_000_000;
        if (remaining < 1) throw new BuildException(BuildErrorCode.BUILD_DEPENDENCY_LOCK_TIMEOUT);
        return (int) Math.min(seconds * 1000L, remaining);
    }

    private static final class MirrorInput extends FilterInputStream {

        private final long expires;
        private long remaining;

        private MirrorInput(InputStream input, long expires, long size) {
            super(input);
            this.expires = expires;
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
            if (System.nanoTime() - expires >= 0) throw new BuildException(BuildErrorCode.BUILD_DEPENDENCY_LOCK_TIMEOUT);
            if (read > remaining || (read == -1 && remaining != 0)) {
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
