package com.morningtider.spk.platform.vo;

import com.morningtider.spk.platform.dto.DependencyDirectoryDto;
import com.morningtider.spk.platform.dto.DependencySources.Ecosystem;
import com.morningtider.spk.platform.dto.DependencySources.Group;
import com.morningtider.spk.platform.dto.DependencySources.Repository;
import java.util.List;

/**
 * 管理员可选依赖源、当前优先级和部署授权变动提示。
 */
public record DependencySourcesVo(long revision,
    String catalog,
    List<Group> groups,
    List<Ecosystem> ecosystems,
    List<Repository> repositories,
    List<String> proxies,
    boolean requiresReview,
    List<DependencyDirectoryDto.Activity> activity,
    List<Repository> defaults) {
    /**
     * 提取页面可见的部署目录与策略。
     *
     * @param data 生效目录和当前设置
     * @return 管理页面数据
     */
    public static DependencySourcesVo from(DependencyDirectoryDto data) {
        return new DependencySourcesVo(data.revision(),
            data.catalog(),
            data.groups(),
            data.ecosystems(),
            data.repositories(),
            data.proxies(),
            data.requiresReview(),
            data.activity(),
            data.defaults());
    }

    /** 仅选择已授权的来源，不接收地址或认证信息。 */
    public record Probe(String catalog,
        String ecosystem,
        String source,
        String proxy) {}

    /**
     * 保存时只接收修订、摘要和有序标识。
     */
    public record Request(long revision, String catalog, List<Group> groups) {}
}
