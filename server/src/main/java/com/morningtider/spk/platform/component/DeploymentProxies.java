package com.morningtider.spk.platform.component;

import com.morningtider.spk.build.exception.BuildErrorCode;
import com.morningtider.spk.build.exception.BuildException;
import jakarta.annotation.PostConstruct;
import java.net.InetSocketAddress;
import java.net.Proxy;
import java.net.URI;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/** 只接受部署授权的出口，浏览器只能选择标识。 */
@Component
public class DeploymentProxies {

    @Value("${SPK_APPROVED_PROXIES:}")
    private String entries;

    @Value("${SPK_TOOLCHAIN_MIRRORS:}")
    private String mirrorEntries = "";

    private final Map<String, String> mirrors = new LinkedHashMap<>();
    private final Map<String, Proxy> proxies = new LinkedHashMap<>();

    /** 解析名称与代理地址的绑定，拒绝凭据、路径、重复名。 */
    @PostConstruct
    public void load() {
        for (String entry : mirrorEntries.split(",")) {
            if (entry.isBlank()) continue;
            String[] pair = entry.strip().split("=", 2);
            if (pair.length != 2 ||
                !pair[0].matches("[a-zA-Z0-9_-]{1,64}") ||
                !pair[1].matches("https://[a-z0-9.-]{1,253}")) throw invalid();
            String host = URI.create(pair[1]).getHost();
            if (host == null ||
                !host.matches(".*[.][a-z][a-z0-9-]*") ||
                host.endsWith(".localhost") ||
                host.endsWith(".local") ||
                mirrors.putIfAbsent(pair[0], host) != null) throw invalid();
        }
        for (String entry : entries.split(",")) {
            if (entry.isBlank()) continue;
            String[] pair = entry.strip().split("=", 2);
            if (pair.length != 2 || !pair[0].matches("[a-zA-Z0-9_-]{1,64}")) throw invalid();
            URI url;
            try {
                url = URI.create(pair[1]);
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
                url.getFragment() != null ||
                proxies.containsKey(pair[0])) throw invalid();
            proxies.put(pair[0],
                new Proxy(Proxy.Type.HTTP,
                    InetSocketAddress.createUnresolved(url.getHost(),
                        url.getPort())));
        }
    }

    /** 返回部署批准的镜像源标识及主机名，目录准入与拉取策略分别管理。 */
    public Map<String, String> mirrors() {
        return Map.copyOf(mirrors);
    }

    /** 只允许使用已登记的镜像源。 */
    public String mirror(String id) {
        String host = mirrors.get(id);
        if (host == null) throw invalid();
        return host;
    }

    /** 获取授权名称。 */
    public Set<String> names() {
        return Set.copyOf(proxies.keySet());
    }

    /** 未指定时沿用部署配置，未知名称禁止直连回退。 */
    public Proxy resolve(String name, Proxy fallback) {
        if (name == null) return fallback;
        if ("@direct".equals(name)) return Proxy.NO_PROXY;
        if (!proxies.containsKey(name)) throw invalid();
        return proxies.get(name);
    }

    private BuildException invalid() {
        return new BuildException(BuildErrorCode.NETWORK_ROUTE_INVALID);
    }
}
