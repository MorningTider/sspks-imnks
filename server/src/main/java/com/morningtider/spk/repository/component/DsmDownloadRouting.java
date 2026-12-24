package com.morningtider.spk.repository.component;

import com.morningtider.spk.artifact.exception.ArtifactErrorCode;
import com.morningtider.spk.artifact.exception.ArtifactException;
import jakarta.annotation.PostConstruct;
import jakarta.annotation.Resource;
import jakarta.servlet.http.HttpServletRequest;
import java.math.BigInteger;
import java.net.InetAddress;
import java.net.URI;
import java.net.UnknownHostException;
import java.util.Arrays;
import java.util.Enumeration;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.cloud.CloudPlatform;
import org.springframework.core.env.Environment;
import org.springframework.stereotype.Component;

/**
 * 仅为公开 DSM 目录中的本地制品选择下载入口。
 * 直连使用连接对端，指定代理必须把单个真实地址写入 X-Forwarded-For。
 */
@Component
public class DsmDownloadRouting {

    private static final String FORWARDED_FOR = "X-Forwarded-For";

    @Resource
    private Environment environment;

    @Value("${platform.repository-base-url}")
    private String publicBase;

    @Value("${SPK_LAN_BASE_URL:}")
    private String lanBase;

    @Value("${SPK_LAN_CLIENT_CIDRS:}")
    private String clients;

    @Value("${SPK_DOWNLOAD_TRUSTED_PROXIES:}")
    private String proxies;

    private List<Network> networks = List.of();
    private Set<InetAddress> trusted = Set.of();

    /**
     * 校验入口和白名单，避免容器改写连接地址后再次信任转发头。
     *
     * @throws ArtifactException 启用分流时入口或来源配置无效
     */
    @PostConstruct
    public void configure() {
        if (lanBase.isBlank() && clients.isBlank() && proxies.isBlank()) return;
        String strategy = environment.getProperty("server.forward-headers-strategy");
        if ((strategy == null
                ? CloudPlatform.getActive(environment) != null
                : !"none".equalsIgnoreCase(strategy)) ||
            environment.containsProperty("server.tomcat.remoteip.remote-ip-header") ||
            environment.containsProperty("server.tomcat.remoteip.protocol-header")) {
            throw invalid();
        }
        try {
            if (base(publicBase).equals(base(lanBase))) throw invalid();
            networks = Arrays.stream(clients.split(",", -1))
                .map(String::strip)
                .map(Network::parse)
                .toList();
            if (!proxies.isBlank()) {
                trusted = Arrays.stream(proxies.split(",", -1))
                    .map(String::strip)
                    .map(DsmDownloadRouting::requireAddress)
                    .collect(Collectors.toUnmodifiableSet());
            }
        } catch (IllegalArgumentException exception) {
            throw invalid();
        }
    }

    /**
     * 从请求的连接对端选取预配置地址。多跳、缺失及格式错误的代理值均使用公开入口。
     *
     * @param request 读取公开套件目录的请求
     * @return 不包含下载路径的入口
     */
    public String baseFor(HttpServletRequest request) {
        if (networks.isEmpty()) return publicBase;
        InetAddress peer = address(request.getRemoteAddr());
        if (peer == null) return publicBase;
        InetAddress client = peer;
        if (trusted.contains(peer)) {
            Enumeration<String> chain = request.getHeaders(FORWARDED_FOR);
            if (!chain.hasMoreElements()) return publicBase;
            client = address(chain.nextElement().strip());
            if (client == null ||
                chain.hasMoreElements() ||
                trusted.contains(client)) return publicBase;
        } else if (request.getHeader(FORWARDED_FOR) != null ||
            request.getHeader("Forwarded") != null ||
            request.getHeader("X-Real-IP") != null) {
            return publicBase;
        }
        for (Network network : networks) {
            if (network.includes(client)) return lanBase;
        }
        return publicBase;
    }

    private static String base(String raw) {
        URI url = URI.create(raw);
        if (url.getHost() == null ||
            url.getRawUserInfo() != null ||
            url.getPort() == 0 ||
            url.getPort() > 65535 ||
            url.getRawAuthority().endsWith(":") ||
            !("http".equals(url.getScheme()) ||
                "https".equals(url.getScheme())) ||
            url.getRawQuery() != null ||
            url.getRawFragment() != null ||
            !url.getRawPath().matches("(?:/[a-zA-Z0-9._~-]+)*/?") ||
            !url.normalize().equals(url) ||
            url.getRawPath().contains("/../") ||
            url.getRawPath().endsWith("/..")) {
            throw invalid();
        }
        return raw.replaceFirst("/$", "");
    }

    private static InetAddress requireAddress(String value) {
        InetAddress item = address(value);
        if (item == null ||
            item.isAnyLocalAddress() ||
            item.isMulticastAddress()) throw invalid();
        return item;
    }

    private static InetAddress address(String value) {
        if (value == null || value.length() > 45) return null;
        if (value.contains(":")) {
            if (!value.matches("[0-9a-fA-F:.]+")) return null;
        } else {
            String[] octets = value.split("[.]", -1);
            if (octets.length != 4) return null;
            for (String part : octets) {
                if (!part.matches("0|[1-9][0-9]{0,2}") ||
                    Integer.parseInt(part) > 255) return null;
            }
        }
        try {
            // 限定为 IP 字面量，避免将客户端输入交给 DNS 解析。
            return InetAddress.getByName(value);
        } catch (UnknownHostException exception) {
            return null;
        }
    }

    private static ArtifactException invalid() {
        return new ArtifactException(ArtifactErrorCode.SPK_DOWNLOAD_ROUTES_INVALID);
    }

    private record Network(int bytes, int hostBits, BigInteger prefix) {
        private static Network parse(String entry) {
            String[] parts = entry.split("/", -1);
            if (parts.length != 2 || !parts[1].matches("[1-9][0-9]{0,2}")) throw invalid();
            InetAddress address = requireAddress(parts[0]);
            byte[] bytes = address.getAddress();
            int bits = bytes.length * 8 - Integer.parseInt(parts[1]);
            BigInteger value = new BigInteger(1, bytes);
            if (bits < 0 ||
                value.getLowestSetBit() < bits ||
                address.isLoopbackAddress()) throw invalid();
            return new Network(bytes.length, bits, value.shiftRight(bits));
        }

        private boolean includes(InetAddress client) {
            byte[] value = client.getAddress();
            return (value.length == bytes &&
                !client.isLoopbackAddress() &&
                prefix.equals(new BigInteger(1, value).shiftRight(hostBits)));
        }
    }
}
