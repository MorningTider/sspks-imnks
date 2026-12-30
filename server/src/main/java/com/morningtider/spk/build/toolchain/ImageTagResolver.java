package com.morningtider.spk.build.toolchain;

import com.morningtider.spk.build.component.ImageMirrorRoutes;
import com.morningtider.spk.build.exception.BuildErrorCode;
import com.morningtider.spk.build.exception.BuildException;
import jakarta.annotation.Resource;
import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;
import org.springframework.stereotype.Component;

/**
 * 仅在管理员主动预热时解析公开标签。队列、租约、环境预设和重试仍使用固定摘要。
 */
@Component
public class ImageTagResolver {

    private static final Pattern REGISTRY = Pattern.compile("(?:[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?[.])+[a-z][a-z0-9-]{0,62}(?::[1-9][0-9]{0,4})?");
    private static final Pattern COMPONENT = Pattern.compile("[a-z0-9]+(?:(?:[.]|_{1,2}|-+)[a-z0-9]+)*");
    private static final Pattern TAG = Pattern.compile("[a-zA-Z0-9_][a-zA-Z0-9._-]{0,127}");

    @Resource
    private RegistryIndex registry;

    @Resource
    private MirrorCatalog mirrors;

    @Resource
    private ImageMirrorRoutes routes;

    @Resource
    private TrustedToolImages images;

    private record Tag(String host, String repository, String version) {}

    private static Tag parse(String reference, Set<String> allowed) {
        int separator = reference.lastIndexOf(':');
        if (separator <= 0 ||
            reference.length() > 512 ||
            reference.startsWith("sha256:")) throw forbidden();
        String version = reference.substring(separator + 1);
        if (!TAG.matcher(version).matches()) throw forbidden();
        String repository = reference.substring(0, separator);
        String host = "docker.io";
        int slash = repository.indexOf('/');
        if (slash >= 0) {
            String first = repository.substring(0, slash);
            if (first.contains(".") ||
                first.contains(":") ||
                "localhost".equals(first)) {
                host = first;
                repository = repository.substring(slash + 1);
            }
        }
        if (!allowed.contains(host) || !REGISTRY.matcher(host).matches()) throw forbidden();
        int port = host.indexOf(':');
        if (port >= 0 && Integer.parseInt(host.substring(port + 1)) > 65535) throw forbidden();
        if (host.equals("docker.io") && !repository.contains("/")) repository =
            "library/" + repository;
        if (host.length() + 1 + repository.length() > 255) throw forbidden();
        for (String part : repository.split("/", -1)) {
            if (!COMPONENT.matcher(part).matches()) throw forbidden();
        }
        return new Tag(host, repository, version);
    }

    private static BuildException forbidden() {
        return new BuildException(BuildErrorCode.BUILD_IMAGE_REFERENCE_FORBIDDEN);
    }

    /**
     * 固定一个平台对应的清单摘要。备用站只参与读取，保存的仓库身份不变。
     *
     * @param reference 带有显式版本标签的镜像名
     * @param platform 已验证的目标架构
     * @param allowed 部署允许预热的仓库集合
     * @return 规范仓库、路径和平台清单摘要
     */
    public String resolve(String reference,
        String platform,
        Set<String> allowed) {
        Tag tag = parse(reference, allowed);
        List<String> hosts = routes.hosts(tag.host(), tag.repository());
        List<MirrorCatalog.Endpoint> endpoints = hosts
            .stream()
            .map(host ->
                new MirrorCatalog.Endpoint(host, mirrors.downloadHost(host), 0))
            .toList();
        TrustedToolImages.Access access = images.routeForOrigin(hosts.getFirst());
        String digest = registry.pinTag(endpoints,
            tag.repository(),
            tag.version(),
            platform,
            access.proxy());
        if (!hosts.equals(routes.hosts(tag.host(), tag.repository())) ||
            !access.equals(images.routeForOrigin(hosts.getFirst()))) throw new BuildException(BuildErrorCode.TOOLCHAIN_ROUTE_CHANGED);
        return tag.host() + "/" + tag.repository() + "@" + digest;
    }
}
