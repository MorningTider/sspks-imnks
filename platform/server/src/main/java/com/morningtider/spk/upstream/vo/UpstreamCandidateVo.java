package com.morningtider.spk.upstream.vo;

import com.morningtider.spk.upstream.dto.UpstreamCandidateDto;

/**
 * 上游版本预览结果。没有正式发行版时提交和引用为空。
 */
public record UpstreamCandidateVo(String source, String ref, String commitSha) {
    /**
     * 转换版本候选。
     *
     * @param candidate 业务层的候选版本
     * @return 管理端预览结果
     */
    public static UpstreamCandidateVo from(UpstreamCandidateDto candidate) {
        return new UpstreamCandidateVo(
            candidate.source(),
            candidate.ref(),
            candidate.commitSha()
        );
    }
}
