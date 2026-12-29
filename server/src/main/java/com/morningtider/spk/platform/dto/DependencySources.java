package com.morningtider.spk.platform.dto;

import java.util.List;

/**
 * 由平台填入可信租约的依赖下载策略。只下发来源与代理标识。
 */
public record DependencySources(long revision,
    String catalog,
    List<Group> groups) {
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
        Boolean credential) {}
}
