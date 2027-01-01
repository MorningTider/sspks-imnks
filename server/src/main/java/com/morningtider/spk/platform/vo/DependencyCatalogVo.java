package com.morningtider.spk.platform.vo;

import com.morningtider.spk.platform.dto.DependencyCatalog;
import com.morningtider.spk.platform.dto.DependencyCatalog.Entry;
import com.morningtider.spk.platform.dto.DependencySources.Group;
import jakarta.validation.constraints.NotNull;
import java.util.List;

/**
 * 管理端完整目录，包括暂时停用的候选来源。
 */
public record DependencyCatalogVo(@NotNull Long revision,
    @NotNull Boolean managed,
    @NotNull String catalog,
    @NotNull List<Entry> repositories,
    @NotNull Integer format,
    @NotNull Long policyRevision,
    @NotNull List<Group> groups) {
    /**
     * 生成展示所需的目录。
     *
     * @param value 已保存清单
     * @return 当前目录
     */
    public static DependencyCatalogVo from(DependencyCatalog value) {
        return new DependencyCatalogVo(value.revision(),
            value.managed(),
            value.catalog(),
            value.repositories(),
            value.format(),
            value.policyRevision(),
            value.groups());
    }

    /**
     * 保留提交时的修订和授权摘要。
     *
     * @return 待校验的表单
     */
    public DependencyCatalog request() {
        return new DependencyCatalog(revision,
            managed,
            catalog,
            repositories,
            format,
            policyRevision,
            groups);
    }
}
