package com.morningtider.spk.platform.component;

import com.morningtider.spk.build.component.PublicMirrorSockets;
import com.morningtider.spk.build.exception.BuildErrorCode;
import com.morningtider.spk.build.exception.BuildException;
import com.morningtider.spk.build.toolchain.MirrorCatalog;
import com.morningtider.spk.platform.service.PlatformSettingsService;
import jakarta.annotation.Resource;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.Proxy;
import java.net.SocketTimeoutException;
import java.net.URI;
import java.net.UnknownHostException;
import java.time.Instant;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import javax.net.ssl.HttpsURLConnection;
import javax.net.ssl.SSLException;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * 将已保存的业务策略解析为授权出口。检测使用业务通道固定地址或当前版本目录。
 */
@Component
public class NetworkRoutes {

    @Resource
    private DeploymentProxies proxies;

    @Resource
    private MirrorCatalog catalog;

    @Resource
    private PlatformSettingsService settings;

    @Value("${SPK_GIT_HTTPS_PROXY:}")
    private String gitDefault;

    @Value("${SPK_TOOLCHAIN_HTTPS_PROXY:${SPK_BUILD_DEPENDENCY_HTTPS_PROXY:}}")
    private String catalogDefault;

    @Value("${SPK_BUILD_DEPENDENCY_HTTPS_PROXY:}")
    private String dependencyDefault;

    @Value("${SPK_EXTERNAL_HTTPS_PROXY:}")
    private String externalDefault;

    @Value("${SPK_EXTERNAL_CATALOG_HOSTS:}")
    private String externalHosts;

    private record ProbeResult(String digest, Check check) {}

    private final Map<Kind, ProbeResult> checks = new ConcurrentHashMap<>();

    /** 管理员可测试的六个业务通道。 */
    public enum Kind {
        git,
        github,
        toolchain,
        docker,
        dependency,
        external,
    }

    /** 草稿只携带部署标识。 */
    public record Test(@NotNull Kind kind, @Size(max = 64) String selection) {}

    /** 每个业务仅保留最近一次检测，禁止回显连接错误原文、证书或响应头。 */
    public record Check(Kind kind,
        String selection,
        String target,
        String result,
        Integer status,
        long elapsedMillis,
        int attempts,
        Instant at) {}

    /**
     * 切换网络策略时保留工作台目录的公网直连边界。
     *
     * @param selection 新的工具目录出口标识，空值沿用部署设置
     */
    public void validateToolchain(String selection) {
        proxies.resolve(selection, null);
        if (catalog.usesManagedSite() &&
            !"@direct".equals(selection) &&
            (selection != null || !catalogDefault.isBlank())) throw new BuildException(BuildErrorCode.TOOLCHAIN_PUBLIC_DIRECT);
    }

    /** 工具链目录在每次请求时重读策略。 */
    public Proxy toolchain(Proxy fallback) {
        if (!settings.operations().toolchainPublicEnabled()) throw new BuildException(BuildErrorCode.TOOLCHAIN_UNAVAILABLE);
        return proxies.resolve(settings.automation().services().toolchainProxy(),
            fallback);
    }

    /** 代理切换后，缓存必须按实际出口隔离。 */
    public String toolchainRoute() {
        String id = settings.automation().services().toolchainProxy();
        if (id == null) return "deployment";
        return "@direct".equals(id) ? "direct" : "proxy:" + id;
    }

    /** 未指定出口时保留 Git 命令原有部署参数。 */
    public String git(String fallback) {
        String id = settings.automation().services().gitProxy();
        if (id == null) return fallback;
        Proxy selected = proxies.resolve(id, Proxy.NO_PROXY);
        if (selected == Proxy.NO_PROXY) return "";
        InetSocketAddress address = (InetSocketAddress) selected.address();
        return "http://" + address.getHostString() + ":" + address.getPort();
    }

    /** GitHub API 与发行附件下载使用同一策略。未指定时保留 JVM 出口。 */
    public Proxy github() {
        return proxies.resolve(settings.automation().services().githubProxy(),
            null);
    }

    /** 启动以来各通道最近一次手动检测，按业务顺序返回。 */
    public List<Check> recent() {
        String digest = proxies.digest();
        return checks
            .values()
            .stream()
            .filter(entry -> Objects.equals(entry.digest(), digest))
            .map(ProbeResult::check)
            .filter(this::current)
            .sorted(Comparator.comparing(Check::kind))
            .toList();
    }

    private boolean current(Check check) {
        if (check.kind() != Kind.toolchain) return true;
        try {
            return check.target().equals(catalog.current().host());
        } catch (BuildException revoked) {
            // 撤销目录授权后仍须能打开设置页并改选出口。
            return false;
        }
    }

    private record Target(String host, boolean managed) {
        Target(String host) {
            this(host, false);
        }
    }

    private Target target(Test test) {
        return switch (test.kind()) {
            case git -> new Target("github.com");
            case github -> new Target("api.github.com");
            case toolchain -> {
                MirrorCatalog.Endpoint endpoint = catalog.current();
                yield new Target(endpoint.host(), endpoint.managed());
            }
            case docker -> new Target(test.selection() == null
                    ? "registry-1.docker.io"
                    : proxies.mirror(test.selection()));
            case dependency -> new Target("registry.npmjs.org");
            case external -> new Target(externalHosts.split(",", -1)[0].strip());
        };
    }

    private Proxy route(Test test) {
        if (test.kind() == Kind.docker) return Proxy.NO_PROXY;
        if (test.selection() != null) return proxies.resolve(test.selection(),
            null);
        String address = switch (test.kind()) {
            case git -> gitDefault;
            case toolchain -> catalogDefault;
            case dependency -> dependencyDefault;
            case external -> externalDefault;
            default -> "";
        };
        if (address == null || address.isBlank()) return switch (test.kind()) {
            case github, external -> null;
            default -> Proxy.NO_PROXY;
        };
        URI uri;
        try {
            uri = URI.create(address);
        } catch (IllegalArgumentException ex) {
            throw new BuildException(BuildErrorCode.NETWORK_ROUTE_INVALID);
        }
        if (!"http".equals(uri.getScheme()) ||
            uri.getHost() == null ||
            uri.getUserInfo() != null ||
            uri.getPort() < 1 ||
            uri.getPort() > 65535 ||
            !uri.getRawPath().isEmpty() ||
            uri.getRawQuery() != null ||
            uri.getRawFragment() != null) throw new BuildException(BuildErrorCode.NETWORK_ROUTE_INVALID);
        return new Proxy(Proxy.Type.HTTP,
            InetSocketAddress.createUnresolved(uri.getHost(), uri.getPort()));
    }

    /** 真实 HTTPS 检测，只对瞬时失败重试一次。Docker 401 只代表服务可达。 */
    public Check probe(Test test) {
        String digest = proxies.digest();
        Check result = probe(test, target(test), null);
        if (!Objects.equals(digest, proxies.digest())) throw new BuildException(BuildErrorCode.TOOLCHAIN_ROUTE_CHANGED);
        checks.put(test.kind(), new ProbeResult(digest, result));
        return result;
    }

    /**
     * 解析验证文件时使用的代理，遵循元数据查询和依赖下载各自的继承设置。
     *
     * @param metadata 是否为平台工具元数据
     * @param id 代理标识或继承选项
     * @return 已批准的网络出口
     */
    Proxy dependencyProbeProxy(boolean metadata, String id) {
        String selection = id;
        if ("@inherit".equals(id)) {
            selection = metadata
                ? settings.automation().services().toolchainProxy()
                : settings.automation().services().dependencyProxy();
        }
        return route(new Test(metadata ? Kind.toolchain : Kind.dependency, selection));
    }

    /**
     * 测试服务端从部署目录选出的依赖仓库，不使用 Worker 凭据，也不覆盖通用出口检测。
     *
     * @param endpoint 已登记的仓库基址
     * @param proxyId 已登记的代理、直连或继承策略
     * @return 平台侧本次连接结果
     */
    public Check probeDependency(URI endpoint, String proxyId) {
        String selection = "@inherit".equals(proxyId)
            ? settings.automation().services().dependencyProxy()
            : proxyId;
        return probe(new Test(Kind.dependency, selection),
            new Target(endpoint.getRawAuthority()),
            endpoint);
    }

    /**
     * 按工具目录的代理策略检测元数据服务，不改变镜像站选择。
     * @param endpoint 经过目录校验的服务地址
     * @param proxyId 授权出口或继承标识
     * @return 连接结果
     */
    public Check probeMetadata(URI endpoint, String proxyId) {
        String selection = "@inherit".equals(proxyId)
            ? settings.automation().services().toolchainProxy()
            : proxyId;
        return probe(new Test(Kind.toolchain, selection),
            new Target(endpoint.getRawAuthority()),
            endpoint);
    }

    private Check probe(Test test, Target target, URI endpoint) {
        long started = System.nanoTime();
        String host = target.host();
        Proxy proxy = route(test);
        int attempts = 0;
        String result = "未登记第三方目录主机";
        Integer status = null;
        if (host.matches("[a-zA-Z0-9.-]+(:[0-9]{1,5})?")) {
            String path = switch (test.kind()) {
                case docker -> "/v2/";
                case github -> "/rate_limit";
                case toolchain -> "hub.docker.com".equals(host)
                    ? "/v2/namespaces/library/repositories/golang/tags?page_size=1"
                    : "/v2/library/golang/tags/list";
                default -> "/";
            };
            URI uri =
                endpoint == null
                    ? URI.create("https://" + host + path)
                    : endpoint;
            while (attempts < 2) {
                attempts++;
                status = null;
                try {
                    status = connect(uri, proxy, target.managed());
                    if (status >= 200 && status < 300) result = "可达";
                    else if (status == 401 || status == 403 || status == 407) result = "可达，需核对授权";
                    else if (status == 429) result = "请求受限，请稍后重试";
                    else if (status >= 300 && status < 400) result =
                        "可达，未跟随重定向";
                    else result = "上游响应异常";
                    if (status != 408 && status < 500) break;
                } catch (SSLException failure) {
                    result = "TLS 校验失败";
                    break;
                } catch (UnknownHostException failure) {
                    result = "域名解析失败";
                } catch (SocketTimeoutException failure) {
                    result = "连接或读取超时";
                } catch (IOException failure) {
                    result = "连接失败";
                }
            }
        } else host = "";
        return new Check(test.kind(),
            test.selection(),
            host,
            result,
            status,
            TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started),
            attempts,
            Instant.now());
    }

    int connect(URI uri, Proxy proxy, boolean managed) throws IOException {
        HttpsURLConnection connection = managed
            ? PublicMirrorSockets.openToolchain(uri, proxy)
            : (HttpsURLConnection) (proxy == null
                  ? uri.toURL().openConnection()
                  : uri.toURL().openConnection(proxy));
        try {
            connection.setConnectTimeout(3000);
            connection.setReadTimeout(3000);
            connection.setInstanceFollowRedirects(false);
            connection.setUseCaches(false);
            connection.setRequestProperty("Accept", "application/json");
            return connection.getResponseCode();
        } finally {
            connection.disconnect();
        }
    }
}
