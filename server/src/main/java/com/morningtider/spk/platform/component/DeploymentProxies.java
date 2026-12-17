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

    private final Map<String, Proxy> proxies = new LinkedHashMap<>();

    /** 解析名称与代理地址的绑定，拒绝凭据、路径、重复名。 */
    @PostConstruct
    public void load() {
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

    /** 获取授权名称。 */
    public Set<String> names() {
        return Set.copyOf(proxies.keySet());
    }

    /** 未指定时沿用部署配置，未知名称禁止直连回退。 */
    public Proxy resolve(String name, Proxy fallback) {
        if (name == null) return fallback;
        if (!proxies.containsKey(name)) throw invalid();
        return proxies.get(name);
    }

    private BuildException invalid() {
        return new BuildException(BuildErrorCode.BUILD_POLICY_LIMIT);
    }
}
