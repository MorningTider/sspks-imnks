package com.morningtider.spk.platform.component;

import com.morningtider.spk.build.exception.BuildErrorCode;
import com.morningtider.spk.build.exception.BuildException;
import com.morningtider.spk.platform.dto.NetworkCatalog;
import com.morningtider.spk.platform.dto.NetworkCatalog.Gateway;
import com.morningtider.spk.platform.dto.NetworkCatalog.Mirror;
import com.morningtider.spk.platform.dto.ServicePolicy;
import com.morningtider.spk.platform.service.NetworkCatalogService;
import jakarta.annotation.PostConstruct;
import jakarta.annotation.Resource;
import java.net.InetSocketAddress;
import java.net.Proxy;
import java.net.URI;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * 管理出口的统一读入口。部署配置只用于初次导入和兼容旧部署，托管修订完整替代旧名单。
 */
@Component
public class DeploymentProxies {

    @Resource
    private NetworkCatalogService catalogs;

    @Value("${SPK_APPROVED_PROXIES:}")
    private String entries = "";

    @Value("${SPK_TOOLCHAIN_MIRRORS:}")
    private String mirrorEntries = "";

    @Value("${SPK_TOOLCHAIN_MIRROR_FALLBACKS:}")
    private String mirrorFallbacks = "";

    @Value("${SPK_TOOLCHAIN_AUTH_HOSTS:}")
    private String authHosts = "";

    @Value("${SPK_TOOLCHAIN_CDN_HOSTS:}")
    private String downloads = "";

    @Value("${SPK_BUILD_IMAGE_REGISTRIES:}")
    private String registries = "";

    private NetworkCatalog initial;
    private final Map<String, Proxy> initialProxies = new LinkedHashMap<>();

    private static Map<String, String> pairs(String entries) {
        Map<String, String> result = new LinkedHashMap<>();
        if (entries.isBlank()) return result;
        for (String entry : entries.split(",", -1)) {
            if (entry.isBlank()) continue;
            String[] pair = entry.strip().split("=", 2);
            if (pair.length != 2 ||
                !pair[0].matches("[a-zA-Z0-9_-]{1,64}") ||
                pair[1].isEmpty() ||
                result.putIfAbsent(pair[0], pair[1]) != null) throw invalid();
        }
        return result;
    }

    private static String domain(String host) {
        if (!host.matches("[a-z0-9.-]{1,253}") ||
            !host.matches(".*[.][a-z][a-z0-9-]*") ||
            host.endsWith(".localhost") ||
            host.endsWith(".local") ||
            !host.equals(URI.create("https://" + host).getHost())) throw invalid();
        return host;
    }

    /** 解析部署层的原始名单，禁止未经授权的端点、同站回退和歧义。 */
    @PostConstruct
    public void load() {
        Map<String, String> hosts = pairs(mirrorEntries);
        hosts.replaceAll((id, url) -> {
            if (!url.startsWith("https://")) throw invalid();
            return domain(url.substring(8));
        });
        Map<String, String> fallback = pairs(mirrorFallbacks);
        Map<String, String> issuers = pairs(authHosts);
        Map<String, String> cdns = pairs(downloads);
        if (!hosts.keySet().containsAll(fallback.keySet()) ||
            !hosts.keySet().containsAll(fallback.values()) ||
            !hosts.keySet().containsAll(issuers.keySet()) ||
            !hosts.keySet().containsAll(cdns.keySet())) throw invalid();
        issuers.values().forEach(DeploymentProxies::domain);
        cdns.values().forEach(DeploymentProxies::domain);
        Map<String, String> routes = new LinkedHashMap<>();
        fallback.forEach((first, second) -> {
            String host = hosts.get(first);
            if (host.equals(hosts.get(second)) ||
                routes.putIfAbsent(host, second) != null) throw invalid();
        });
        List<Mirror> mirrors = hosts
            .entrySet()
            .stream()
            .map(item -> {
                String id = item.getKey();
                return new Mirror(id,
                    item.getValue(),
                    issuers.get(id),
                    cdns.get(id),
                    fallback.containsKey(id)
                        ? List.of(fallback.get(id))
                        : List.of());
            })
            .toList();
        List<Gateway> proxies = pairs(entries)
            .entrySet()
            .stream()
            .map(row -> {
                initialProxies.put(row.getKey(), address(row.getValue()));
                return new Gateway(row.getKey(), row.getValue());
            })
            .toList();
        initial = new NetworkCatalog(0,
            false,
            Arrays.stream(registries.split(","))
                .map(String::trim)
                .filter(host -> !host.isEmpty())
                .distinct()
                .sorted()
                .toList(),
            mirrors,
            proxies);
    }

    /**
     * 第一次保存前的表单。未授权在线管理时不回显部署代理地址。
     *
     * @param managed 部署是否允许管理本机网络目录
     * @return 初始修订
     */
    public NetworkCatalog initialCatalog(boolean managed) {
        return new NetworkCatalog(0,
            managed,
            initial.registries(),
            initial.mirrors(),
            managed
                ? initial.proxies()
                : initial
                      .proxies()
                      .stream()
                      .map(row -> new Gateway(row.id(), ""))
                      .toList());
    }

    private NetworkCatalog active() {
        NetworkCatalog current = catalogs == null ? null : catalogs.current();
        return current == null ? initial : current;
    }

    /** 获取本次租约要固定的网络目录摘要。旧部署不带摘要。 */
    public String digest() {
        return catalogs == null ? null : catalogs.digest();
    }

    /** 获取原始仓库名单。 */
    public List<String> registries() {
        return active().registries();
    }

    /** 获取已批准的镜像站。 */
    public Map<String, String> mirrors() {
        return active()
            .mirrors()
            .stream()
            .collect(Collectors.toUnmodifiableMap(Mirror::id, Mirror::host));
    }

    private Mirror site(String id) {
        return active()
            .mirrors()
            .stream()
            .filter(row -> row.id().equals(id))
            .findFirst()
            .orElseThrow(DeploymentProxies::invalid);
    }

    /** 解析镜像站标识。 */
    public String mirror(String id) {
        return site(id).host();
    }

    /** 获取授权的候选站点标识。顺序只取当前站点的直接配置。 */
    public List<String> fallbackIds(String id) {
        return site(id).fallbacks();
    }

    /** 只解析直接列出的备用站，不跟随其余站点的备用关系。 */
    public List<String> alternateHosts(String host) {
        NetworkCatalog catalog = active();
        Map<String, String> sites = catalog
            .mirrors()
            .stream()
            .collect(Collectors.toMap(Mirror::id, Mirror::host));
        for (Mirror row : catalog.mirrors()) {
            if (row.host().equals(host)) return row
                .fallbacks()
                .stream()
                .map(sites::get)
                .toList();
        }
        return List.of();
    }

    /** 只允许额外登记的匿名鉴权域名。 */
    public String authHost(String host) {
        for (Mirror row : active().mirrors())
            if (row.host().equals(host) && row.authHost() != null) return row.authHost();
        return null;
    }

    /** 只允许镜像站绑定的下载域名。 */
    public String cdnHost(String id) {
        return site(id).cdnHost();
    }

    /** 仅向出口选择器提供名称。 */
    public Set<String> names() {
        return active()
            .proxies()
            .stream()
            .map(Gateway::id)
            .collect(Collectors.toUnmodifiableSet());
    }

    private static Proxy address(String value) {
        URI url;
        try {
            url = URI.create(value);
        } catch (IllegalArgumentException ex) {
            throw invalid();
        }
        if (!"http".equals(url.getScheme()) ||
            url.getHost() == null ||
            url.getPort() < 1 ||
            url.getPort() > 65535 ||
            url.getUserInfo() != null ||
            !url.getRawPath().isEmpty() ||
            url.getQuery() != null ||
            url.getFragment() != null) throw invalid();
        return new Proxy(Proxy.Type.HTTP,
            InetSocketAddress.createUnresolved(url.getHost(), url.getPort()));
    }

    /** 未指定时沿用部署配置，未知名称禁止直连回退。 */
    public Proxy resolve(String name, Proxy fallback) {
        if (name == null) return fallback;
        if ("@direct".equals(name)) return Proxy.NO_PROXY;
        return gateway(active(), name);
    }

    private Proxy gateway(NetworkCatalog current, String name) {
        if (current == initial && initialProxies.containsKey(name)) return initialProxies.get(name);
        for (Gateway row : current.proxies())
            if (row.id().equals(name)) return address(row.url());
        throw invalid();
    }

    /** 从同一份授权目录解析主备顺序。失效标识与相同地址的别名均不允许参与切换。 */
    List<Proxy> githubRoutes(ServicePolicy policy, Proxy inherited) {
        String primary = policy.githubProxy();
        boolean named = primary != null && !"@direct".equals(primary);
        Proxy fallback = primary == null ? inherited : Proxy.NO_PROXY;
        List<String> backups = policy.githubFallbackProxies();
        if (!named && backups.isEmpty()) return List.of(fallback);
        if (backups.size() > 5) throw invalid();
        NetworkCatalog current = active();
        LinkedHashSet<Proxy> order = new LinkedHashSet<>();
        if (named) order.add(gateway(current, primary));
        for (String name : backups) {
            if (name == null || !order.add(gateway(current, name))) throw invalid();
        }
        // 部署出口可能在保存后切换到某个备用代理，仍然优先使用且只访问一次。
        if (!named) order.addFirst(fallback);
        return List.copyOf(order);
    }

    /** 在服务策略的保存事务中再检查所有引用，防止并发删除。 */
    public void validate(ServicePolicy policy) {
        resolve(policy.gitProxy(), null);
        githubRoutes(policy, Proxy.NO_PROXY);
        resolve(policy.toolchainProxy(), null);
        resolve(policy.dependencyProxy(), null);
        resolve(policy.externalProxy(), null);
        if (policy.imageMirror() != null) mirror(policy.imageMirror());
    }

    private static BuildException invalid() {
        return new BuildException(BuildErrorCode.NETWORK_ROUTE_INVALID);
    }
}
