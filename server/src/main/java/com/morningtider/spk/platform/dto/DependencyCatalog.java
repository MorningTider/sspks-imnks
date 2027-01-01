package com.morningtider.spk.platform.dto;

import com.morningtider.spk.platform.dto.DependencySources.Group;
import com.morningtider.spk.platform.dto.DependencySources.Repository;
import java.util.List;

/**
 * 可编辑的依赖源授权清单。接口使用有效目录摘要，Worker 副本绑定部署指纹。
 */
public record DependencyCatalog(long revision,
    boolean managed,
    String catalog,
    List<Entry> repositories,
    int format,
    long policyRevision,
    List<Group> groups) {
    /**
     * 预置标记用于追溯来源，目录保存后以当前行的地址为准。需要私仓认证时仅声明凭据要求，凭据保留在 Worker。
     */
    public record Entry(String id,
        String ecosystem,
        String base,
        String kind,
        Boolean credential,
        Boolean builtin,
        Boolean enabled) {
        /**
         * 转换成下载选项，启用状态由调用端先行校验。
         *
         * @return 无凭据的授权记录
         */
        public Repository repository() {
            return new Repository(id, ecosystem, kind, base, credential);
        }
    }
}
