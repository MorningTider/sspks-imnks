package com.morningtider.spk.upstream.vo;

import com.morningtider.spk.upstream.dto.UpstreamCandidateDto;
import com.morningtider.spk.upstream.dto.UpstreamCheckDto;
import java.util.List;

/**
 * 上游版本预览结果。没有正式发行版时提交和引用为空。
 */
public record UpstreamCandidateVo(
    String source,
    String ref,
    String commitSha,
    List<UpstreamAssetVo> assets,
    String change,
    String checkedAt
) {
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
            candidate.commitSha(),
            candidate.assets().stream().map(UpstreamAssetVo::from).toList(),
            null,
            null
        );
    }

    /**
     * 转换含检测时间和变化状态的候选。
     *
     * @param result 已保存项目的检测结果
     * @return 管理端检测结果
     */
    public static UpstreamCandidateVo from(UpstreamCheckDto result) {
        UpstreamCandidateDto candidate = result.candidate();
        return new UpstreamCandidateVo(
            candidate.source(),
            candidate.ref(),
            candidate.commitSha(),
            candidate.assets().stream().map(UpstreamAssetVo::from).toList(),
            result.change(),
            result.checkedAt()
        );
    }
}
