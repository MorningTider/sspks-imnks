package com.morningtider.spk.upstream.dto;

import java.util.List;

/**
 * 已解析到固定提交的上游版本候选。
 */
public record UpstreamCandidateDto(String source,
    String ref,
    String commitSha,
    List<UpstreamAssetDto> assets) {
    public static final String WORKSPACE = "WORKSPACE";
    public static final String EMPTY_WORKSPACE = "0".repeat(40);

    /** 创建无仓库运行快照使用的工作区标识。 */
    public static UpstreamCandidateDto workspace() {
        return new UpstreamCandidateDto(WORKSPACE,
            "空白工作区",
            EMPTY_WORKSPACE);
    }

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
