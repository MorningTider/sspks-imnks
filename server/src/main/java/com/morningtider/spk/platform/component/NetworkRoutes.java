package com.morningtider.spk.platform.component;

import com.morningtider.spk.build.component.PublicMirrorSockets;
import com.morningtider.spk.build.exception.BuildErrorCode;
import com.morningtider.spk.build.exception.BuildException;
import com.morningtider.spk.build.toolchain.MirrorCatalog;
import com.morningtider.spk.platform.dto.ServicePolicy;
import com.morningtider.spk.platform.service.PlatformSettingsService;
import jakarta.annotation.Resource;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.Proxy;
import java.net.ProxySelector;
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

    // 同步连接检测的重试预算，给反向代理的 120 秒读超时预留余量。
    private static final long RETRY_BUDGET_MILLIS = TimeUnit.SECONDS.toMillis(100);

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

    /**
     * 每次查询按已保存的顺序解析 GitHub API 主备出口。未指定主出口时遵循 JVM 的部署设置。
     *
     * @return 主出口及已授权备用代理，显式直连用 Proxy.NO_PROXY 表示
     */
    public List<Proxy> githubRoutes() {
        ServicePolicy policy = settings.automation().services();
        Proxy primary = Proxy.NO_PROXY;
        if (policy.githubProxy() == null) {
            ProxySelector selector = ProxySelector.getDefault();
            if (selector != null) {
                List<Proxy> defaults = selector.select(URI.create("https://api.github.com"));
                if (defaults.isEmpty()) throw new BuildException(BuildErrorCode.NETWORK_ROUTE_INVALID);
                primary = defaults.getFirst();
                if (primary.type() == Proxy.Type.SOCKS) throw new BuildException(BuildErrorCode.NETWORK_ROUTE_INVALID);
            }
        }
        return proxies.githubRoutes(policy, primary);
    }

    /**
     * 管理台保存后，后续 GitHub 查询立即使用新时限。
     *
     * @return 单次查询的超时秒数
     */
    public int githubTimeoutSeconds() {
        return settings.automation().services().githubTimeoutSeconds();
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
        Check result = probe(test, target(test), null, 3000);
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
        return route(dependencyTest(metadata, id));
    }

    private Test dependencyTest(boolean metadata, String id) {
        String selection = id;
        if ("@inherit".equals(id)) {
            selection = metadata
                ? settings.automation().services().toolchainProxy()
                : settings.automation().services().dependencyProxy();
        }
        return new Test(metadata ? Kind.toolchain : Kind.dependency, selection);
    }

    /**
     * 连接检测与文件验证选择相同的代理，保留其他网络诊断的独立时限。
     *
     * @param endpoint 已登记的仓库基址
     * @param proxyId 已登记的代理、直连或继承策略
     * @param metadata 是否为平台工具元数据
     * @param connectSeconds 每次建连或等候响应头的时限
     * @return 平台侧本次连接结果
     */
    public Check probeDependency(URI endpoint,
        String proxyId,
        boolean metadata,
        int connectSeconds) {
        return probe(dependencyTest(metadata, proxyId),
            new Target(endpoint.getRawAuthority()),
            endpoint,
            connectSeconds * 1000);
    }

    private Check probe(Test test,
        Target target,
        URI endpoint,
        int timeoutMillis) {
        return probe(test, target, endpoint, timeoutMillis, route(test), 2);
    }

    /** 仅供平台后台巡检，目标来自生效目录，不接受浏览器提交的地址。 */
    record Watch(Test test, String host, URI endpoint, Proxy proxy) {}

    Watch watch(Test test, URI endpoint) {
        if (test.kind() == Kind.docker) return null;
        Proxy proxy = route(test);
        if (proxy == null || proxy.type() != Proxy.Type.HTTP) return null;
        if (endpoint != null &&
            (!"https".equals(endpoint.getScheme()) ||
                endpoint.getHost() == null ||
                endpoint.getUserInfo() != null ||
                endpoint.getRawQuery() != null ||
                endpoint.getRawFragment() != null)) return null;
        Target target =
            endpoint == null
                ? target(test)
                : new Target(endpoint.getRawAuthority());
        if (target.managed() || target.host().isBlank()) return null;
        return new Watch(test, target.host(), endpoint, proxy);
    }

    Check inspect(Watch watch) {
        return probe(watch.test(),
            new Target(watch.host()),
            watch.endpoint(),
            2500,
            watch.proxy(),
            1);
    }

    private Check probe(Test test,
        Target target,
        URI endpoint,
        int timeoutMillis,
        Proxy proxy,
        int limit) {
        long started = System.nanoTime();
        String host = target.host();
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
            while (attempts < limit) {
                // 连接和读取分别计时。长时限的重试需要给页面与代理预留响应时间。
                if (attempts > 0 &&
                    TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started) +
                        2L * timeoutMillis >
                        RETRY_BUDGET_MILLIS) break;
                attempts++;
                status = null;
                try {
                    status = connect(uri,
                        proxy,
                        target.managed(),
                        timeoutMillis);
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

    int connect(URI uri,
        Proxy proxy,
        boolean managed,
        int timeoutMillis) throws IOException {
        HttpsURLConnection connection = managed
            ? PublicMirrorSockets.openToolchain(uri, proxy)
            : (HttpsURLConnection) (proxy == null
                  ? uri.toURL().openConnection()
                  : uri.toURL().openConnection(proxy));
        try {
            connection.setConnectTimeout(timeoutMillis);
            connection.setReadTimeout(timeoutMillis);
            connection.setInstanceFollowRedirects(false);
            connection.setUseCaches(false);
            connection.setRequestProperty("Accept", "application/json");
            return connection.getResponseCode();
        } finally {
            connection.disconnect();
        }
    }
}
