package com.morningtider.spk.upstream.dto;

import java.util.List;

/**
 * 已解析到固定提交的上游版本候选。
 */
public record UpstreamCandidateDto(
    String source,
    String ref,
    String commitSha,
    List<UpstreamAssetDto> assets
) {
    /**
     * 创建没有发行附件的候选。
     *
     * @param source 版本来源
     * @param ref Git 引用
     * @param commitSha 固定提交
     */
    public UpstreamCandidateDto(String source, String ref, String commitSha) {
        this(source, ref, commitSha, List.of());
    }
}
