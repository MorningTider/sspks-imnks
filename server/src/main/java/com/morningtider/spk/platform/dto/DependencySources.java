package com.morningtider.spk.platform.dto;

import com.fasterxml.jackson.annotation.JsonInclude;
import java.util.List;

/**
 * 由平台填入可信租约的依赖下载策略。只下发来源与代理标识。
 */
public record DependencySources(long revision,
    String catalog,
    List<Group> groups,
    @JsonInclude(JsonInclude.Include.NON_NULL) String managedCatalog) {
    /**
     * 旧部署和管理页仅携带原有的三个字段。
     *
     * @param revision 策略修订
     * @param catalog 授权摘要
     * @param groups 已选出口
     */
    public DependencySources(long revision,
        String catalog,
        List<Group> groups) {
        this(revision, catalog, groups, null);
    }

    /**
     * 单个下载出口。
     */
    public record Route(String source, String proxy) {}

    /**
     * 同一生态按顺序尝试的一组出口。
     */
    public record Group(String ecosystem, List<Route> routes) {}

    /**
     * 识别锁文件中的规范仓库路径。
     */
    public record Ecosystem(String id,
        String label,
        String origin,
        String prefix) {}

    /**
     * 部署授权，不包含凭据内容。
     */
    public record Repository(String id,
        String ecosystem,
        String kind,
        String base,
        Boolean credential) {
        /** 后台巡检只接受不需要凭证的公共镜像。 */
        public boolean anonymousMirror() {
            return "DOMESTIC".equals(kind) && Boolean.FALSE.equals(credential);
        }
    }
}
