package com.morningtider.spk.build.toolchain;

import com.morningtider.spk.build.exception.BuildErrorCode;
import com.morningtider.spk.build.exception.BuildException;
import com.morningtider.spk.build.mapper.ToolchainOriginMapper;
import com.morningtider.spk.build.toolchain.TrustedToolImages.Candidate;
import com.morningtider.spk.platform.component.DeploymentProxies;
import jakarta.annotation.PostConstruct;
import jakarta.annotation.Resource;
import java.net.Proxy;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

/** 管理目录授权。拉取加速配置不自动授予解析版本的权限。 */
@Service
public class MirrorCatalog {

    private static final String OFFICIAL = "@official";

    @Resource
    private DeploymentProxies approved;

    @Resource
    private RegistryIndex registry;

    @Resource
    private ToolchainOriginMapper mapper;

    @Value("${SPK_TOOLCHAIN_CDN_HOSTS:}")
    private String downloads;

    @Value("${SPK_TOOLCHAIN_DEFAULT_SOURCE:}")
    private String initial;

    private final Map<String, String> cdns = new HashMap<>();

    /** 下载配置文件时允许的精确 HTTPS 域名，每个镜像站至多一个。 */
    @PostConstruct
    void configure() {
        for (String pair : downloads.split(",")) {
            if (pair.isBlank()) continue;
            String[] item = pair.trim().split("=", 2);
            if (item.length != 2 ||
                !approved.mirrors().containsKey(item[0]) ||
                !item[1].matches("[a-z0-9.-]{1,240}[.][a-z]{2,15}") ||
                item[1].endsWith(".local") ||
                item[1].endsWith(".localhost") ||
                cdns.putIfAbsent(item[0], item[1]) != null) throw new IllegalArgumentException("SPK_TOOLCHAIN_CDN_HOSTS");
        }
    }

    /** 有效来源和部署登记的可选目录。 */
    public record Options(String selected, Map<String, String> mirrors) {}

    /** 用平台模板确定检查仓库，禁止外部输入地址。 */
    public record Probe(String id, String template, String platform) {}

    /** 分阶段报告已检查的能力。 */
    public record Report(boolean tags,
        boolean architecture,
        boolean digest,
        boolean download,
        String version,
        String failure) {}

    /** 列出允许选择的目录，保留已撤销标识供管理员切回。 */
    public Options options() {
        String id = Objects.requireNonNullElse(mapper.selected(), initial);
        return new Options(id.isBlank() ? OFFICIAL : id, approved.mirrors());
    }

    /** 返回当前生效的 Docker 版本目录主机，仅使用部署授权的地址。 */
    public String origin() {
        String id = options().selected();
        return OFFICIAL.equals(id) ? "hub.docker.com" : approved.mirror(id);
    }

    /** 探测不写状态。显式选择时重新核验并确认路由未变才写入。
     * @param request 选择及目标
     * @param images 当前出口解析器
     * @param actor 仅保存时提供管理员名
     * @return 各阶段检查结果
     */
    public Report probe(Probe request, TrustedToolImages images, String actor) {
        if (OFFICIAL.equals(request.id()) && actor != null) {
            mapper.choose(OFFICIAL, actor, System.currentTimeMillis());
            return new Report(false, false, false, false, null, null);
        }
        if (request.id() == null ||
            request.template() == null ||
            !"docker.io".equals(TrustedToolImages.registry(request.template())) ||
            request.platform() == null ||
            !request.platform().matches("linux/(amd64|arm64)")) throw new BuildException(BuildErrorCode.TOOLCHAIN_REQUIREMENT);
        String host = approved.mirror(request.id());
        TrustedToolImages.Access before = images.routeForOrigin(host);
        RegistryIndex.Result check = registry.check(host,
            cdns.get(request.id()),
            request.template(),
            request.platform(),
            List.of(),
            before.proxy(),
            true);
        if (actor != null && check.download()) {
            if (!before.equals(images.routeForOrigin(host))) throw new BuildException(BuildErrorCode.TOOLCHAIN_ROUTE_CHANGED);
            mapper.choose(request.id(), actor, System.currentTimeMillis());
        }
        return new Report(check.tags(),
            check.architecture(),
            check.digest(),
            check.download(),
            check.candidate() == null ? null : check.candidate().tag(),
            check.failure());
    }

    List<Candidate> resolve(String origin,
        Proxy proxy,
        String template,
        String platform,
        List<ToolRequirement> rules) {
        String id = options().selected();
        if (!origin.equals(approved.mirror(id))) throw new BuildException(BuildErrorCode.TOOLCHAIN_ROUTE_CHANGED);
        RegistryIndex.Result result = registry.check(origin,
            cdns.get(id),
            template,
            platform,
            rules,
            proxy,
            false);
        return List.of(result.candidate());
    }
}
