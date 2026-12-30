package com.morningtider.spk.build.toolchain;

import com.morningtider.spk.build.entity.ToolchainMirrorDo;
import com.morningtider.spk.build.exception.BuildErrorCode;
import com.morningtider.spk.build.exception.BuildException;
import com.morningtider.spk.build.mapper.ToolchainOriginMapper;
import com.morningtider.spk.build.toolchain.TrustedToolImages.Candidate;
import com.morningtider.spk.build.vo.ToolchainMirrorVo;
import com.morningtider.spk.platform.component.DeploymentProxies;
import jakarta.annotation.PostConstruct;
import jakarta.annotation.Resource;
import java.net.Proxy;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

/** 管理目录授权。拉取加速配置不自动授予解析版本的权限。 */
@Service
public class MirrorCatalog {

    private static final String MANAGED = "@managed:";
    private static final String DEPLOYED = "@deployed:";

    /** 一次读取绑定到同一地址、下载域名和授权修订。 */
    public record Endpoint(String host,
        String cdn,
        long revision,
        List<Endpoint> fallbacks) {
        /** 单站探测和平台动态登记的来源不继承备用授权。 */
        public Endpoint(String host, String cdn, long revision) {
            this(host, cdn, revision, List.of());
        }

        /** 页面登记的站点仅可直连公网。 */
        public boolean managed() {
            return revision > 0;
        }
    }

    private static final String OFFICIAL = "@official";

    @Resource
    private DeploymentProxies approved;

    @Resource
    private RegistryIndex registry;

    @Resource
    private ToolchainOriginMapper mapper;

    @Value("${SPK_TOOLCHAIN_DEFAULT_SOURCE:}")
    private String initial;

    @PostConstruct
    void configure() {
        if (initial != null && initial.startsWith(MANAGED)) throw new IllegalArgumentException("SPK_TOOLCHAIN_DEFAULT_SOURCE");
    }

    /** 兼容已有的候选主机映射，另列出可在平台维护的站点。 */
    public record Options(String selected,
        Map<String, String> mirrors,
        List<ToolchainMirrorVo> managed) {}

    /** 用平台模板确定检查仓库，禁止外部输入地址。 */
    public record Probe(String id,
        String template,
        String platform,
        long revision) {
        /** 旧客户端只允许选择部署登记的站点。 */
        public Probe(String id, String template, String platform) {
            this(id, template, platform, 0);
        }
    }

    /** 分阶段报告已检查的能力。 */
    public record Report(boolean tags,
        boolean architecture,
        boolean digest,
        boolean download,
        String version,
        String failure) {}

    private String selection() {
        String saved = Objects.requireNonNullElse(mapper.selected(), initial);
        return saved.isBlank() ? OFFICIAL : saved;
    }

    /** 列出可选目录。部署撤销某标识后，不允许同名站点自动接替。 */
    public Options options() {
        String selected = selection();
        boolean managed = selected.startsWith(MANAGED);
        String id = managed ? selected.substring(MANAGED.length()) : selected;
        Map<String, String> hosts = new LinkedHashMap<>(approved.mirrors());
        List<ToolchainMirrorVo> entries = mapper
            .entries()
            .stream()
            .map(row ->
                new ToolchainMirrorVo(row.id(),
                    row.host(),
                    row.cdn(),
                    row.revision()))
            .toList();
        for (ToolchainMirrorVo entry : entries) {
            // 重启时部署配置可能新增与平台记录同名的站点。保留两个选项，禁止改变现有来源。
            String other = hosts.put(entry.id(), entry.host());
            if (other != null) {
                hosts.put(DEPLOYED + entry.id(), other);
                if (selected.equals(entry.id())) id = DEPLOYED + entry.id();
            }
        }
        return new Options(id, hosts, entries);
    }

    /**
     * 返回当前获准使用的来源。数据库在标识前保留来源类型，防止启用状态跨授权边界迁移。
     *
     * @return 当前目录和下载域名
     */
    public Endpoint current() {
        String selected = selection();
        if (OFFICIAL.equals(selected)) return new Endpoint("hub.docker.com",
            null,
            0);
        if (selected.startsWith(MANAGED)) return managed(selected.substring(MANAGED.length()));

        return new Endpoint(approved.mirror(selected),
            approved.cdnHost(selected),
            0,
            approved.fallbackIds(selected).stream().map(this::deployed).toList());
    }

    private Endpoint managed(String id) {
        ToolchainMirrorDo entry = mapper.entry(id);
        if (entry == null) throw new BuildException(BuildErrorCode.TOOLCHAIN_ENTRY_CONFLICT);
        return new Endpoint(entry.host(), entry.cdn(), entry.revision());
    }

    // 手动预热只允许使用随部署登记的仓库及下载域名，不继承工作台临时来源。
    String downloadHost(String host) {
        return approved
            .mirrors()
            .entrySet()
            .stream()
            .filter(entry -> entry.getValue().equals(host))
            .map(entry -> approved.cdnHost(entry.getKey()))
            .filter(Objects::nonNull)
            .findFirst()
            .orElse(null);
    }

    private Endpoint deployed(String id) {
        return new Endpoint(approved.mirror(id), approved.cdnHost(id), 0);
    }

    /** 切换网络策略前识别需要公网直连的来源。 */
    public boolean usesManagedSite() {
        return selection().startsWith(MANAGED);
    }

    /** 返回当前生效的 Docker 版本目录主机。 */
    public String origin() {
        return current().host();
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
            request.revision() < 0 ||
            request.template() == null ||
            !"docker.io".equals(TrustedToolImages.registry(request.template())) ||
            request.platform() == null ||
            !request.platform().matches("linux/(amd64|arm64)")) throw new BuildException(BuildErrorCode.TOOLCHAIN_REQUIREMENT);
        String id = request.id();
        if (request.revision() == 0 && id.startsWith(DEPLOYED)) id =
            id.substring(DEPLOYED.length());
        Endpoint endpoint =
            request.revision() == 0 ? deployed(id) : managed(id);
        if (request.revision() != endpoint.revision()) throw new BuildException(BuildErrorCode.TOOLCHAIN_ENTRY_CONFLICT);
        TrustedToolImages.Access before = images.routeForOrigin(endpoint.host());
        RegistryIndex.Result check = check(endpoint,
            request.template(),
            request.platform(),
            List.of(),
            before.proxy(),
            true);
        if (actor != null && check.download()) {
            if (!before.equals(images.routeForOrigin(endpoint.host()))) throw new BuildException(BuildErrorCode.TOOLCHAIN_ROUTE_CHANGED);
            if (endpoint.managed()) {
                if (mapper.activate(request.id(),
                        endpoint.revision(),
                        actor,
                        System.currentTimeMillis()) != 1) throw new BuildException(BuildErrorCode.TOOLCHAIN_ENTRY_CONFLICT);
            } else {
                mapper.choose(id, actor, System.currentTimeMillis());
            }
        }
        return new Report(check.tags(),
            check.architecture(),
            check.digest(),
            check.download(),
            check.candidate() == null ? null : check.candidate().tag(),
            check.failure());
    }

    private RegistryIndex.Result check(Endpoint endpoint,
        String template,
        String platform,
        List<ToolRequirement> rules,
        Proxy proxy,
        boolean probe) {
        if (endpoint.managed()) return registry.checkPublic(endpoint.host(),
            endpoint.cdn(),
            template,
            platform,
            rules,
            proxy,
            probe);
        if (!probe && !endpoint.fallbacks().isEmpty()) return registry.checkSites(endpoint,
            template,
            platform,
            rules,
            proxy);
        return registry.check(endpoint.host(),
            endpoint.cdn(),
            template,
            platform,
            rules,
            proxy,
            probe);
    }

    /** 批量同步仅收录当前授权站点中指定架构的子清单，返回前再确认授权未变。 */
    List<Candidate> directory(TrustedToolImages.Access access,
        String template,
        String platform,
        List<ToolRequirement> rules) {
        Endpoint endpoint = current();
        if (!endpoint.host().equals(access.origin()) ||
            endpoint.revision() != access.revision() ||
            !Objects.equals(endpoint.fallbacks(), access.fallbacks())) throw new BuildException(BuildErrorCode.TOOLCHAIN_ROUTE_CHANGED);
        if (endpoint.managed() && access.proxy() != Proxy.NO_PROXY) throw new BuildException(BuildErrorCode.TOOLCHAIN_PUBLIC_DIRECT);
        if (platform == null || !platform.matches("linux/(amd64|arm64)")) throw new BuildException(BuildErrorCode.TOOLCHAIN_REQUIREMENT);
        List<Candidate> rows = registry.directory(endpoint,
            template,
            platform,
            rules,
            access.proxy());
        if (!endpoint.equals(current())) throw new BuildException(BuildErrorCode.TOOLCHAIN_ROUTE_CHANGED);
        return rows;
    }

    List<Candidate> resolve(TrustedToolImages.Access access,
        String template,
        String platform,
        List<ToolRequirement> rules) {
        Endpoint endpoint = current();
        if (!endpoint.host().equals(access.origin()) ||
            endpoint.revision() != access.revision() ||
            !Objects.equals(endpoint.fallbacks(), access.fallbacks())) throw new BuildException(BuildErrorCode.TOOLCHAIN_ROUTE_CHANGED);
        return List.of(check(endpoint,
                template,
                platform,
                rules,
                access.proxy(),
                false).candidate());
    }
}
