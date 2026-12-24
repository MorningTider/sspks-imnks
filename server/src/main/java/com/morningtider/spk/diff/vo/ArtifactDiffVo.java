package com.morningtider.spk.diff.vo;

import com.morningtider.spk.diff.dto.ArtifactDiffDto;
import java.util.List;

/**
 * 供版本详情和审批页面展示的摘要差异。
 */
public record ArtifactDiffVo(String baseSha256,
    String currentSha256,
    List<ArtifactDiffDto.Change> changes,
    List<String> changedInfoFields,
    List<String> addedDependencies,
    List<String> removedDependencies,
    boolean dependencyNamesComplete) {
    /**
     * 将静态比较结果转换为管理接口响应。
     *
     * @param diff 两个已校验安装包之间的差异
     * @return 不含存储路径和文件正文的结果
     */
    public static ArtifactDiffVo from(ArtifactDiffDto diff) {
        return new ArtifactDiffVo(diff.baseSha256(),
            diff.currentSha256(),
            diff.changes(),
            diff.changedInfoFields(),
            diff.addedDependencies(),
            diff.removedDependencies(),
            diff.dependencyNamesComplete());
    }
}
