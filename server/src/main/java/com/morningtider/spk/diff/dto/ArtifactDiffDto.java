package com.morningtider.spk.diff.dto;

import java.util.List;

/**
 * 按路径排序的安装包差异。保留可审计的文件属性，不返回归档正文。
 */
public record ArtifactDiffDto(String baseSha256,
    String currentSha256,
    List<Change> changes,
    List<String> changedInfoFields,
    List<String> addedDependencies,
    List<String> removedDependencies,
    boolean dependencyNamesComplete) {
    /** 归档内的文件或链接，链接仅摘要其目标字符串。 */
    public record Entry(String type,
        String mode,
        long uid,
        long gid,
        long size,
        String sha256) {}

    /** 同一路径在基准包和当前包中的条目，缺失的一侧为空。 */
    public record Change(String path,
        String group,
        Entry before,
        Entry after) {}
}
