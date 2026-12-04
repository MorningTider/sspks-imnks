package com.morningtider.spk.upstream.dto;

/**
 * 已保存项目的检测结果与相对上次成功查询的变化。
 */
public record UpstreamCheckDto(UpstreamCandidateDto candidate,
    String change,
    String checkedAt,
    String repository,
    String credentialId) {
    /**
     * 创建无需仓库快照的检测结果。
     *
     * @param candidate 版本候选
     * @param change 相对上次查询的变化
     * @param checkedAt 检测时间
     */
    public UpstreamCheckDto(UpstreamCandidateDto candidate,
        String change,
        String checkedAt) {
        this(candidate, change, checkedAt, null, null);
    }
}
