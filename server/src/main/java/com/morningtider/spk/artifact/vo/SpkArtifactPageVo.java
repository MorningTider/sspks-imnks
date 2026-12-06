package com.morningtider.spk.artifact.vo;

import com.morningtider.spk.artifact.dto.SpkArtifactPageDto;
import java.util.List;
import java.util.Map;

/**
 * 安装包管理分页响应。
 */
public record SpkArtifactPageVo(List<SpkArtifactVo> items,
    long total,
    int page,
    int pageSize,
    long awaitingReview,
    long awaitingPublication,
    String runtimeFirmware,
    Map<String, String> runtimeResults,
    Map<String, Long> versionCounts) {
    /** 将业务记录转换为分页响应。 */
    public static SpkArtifactPageVo from(SpkArtifactPageDto page) {
        return new SpkArtifactPageVo(page.items().stream().map(SpkArtifactVo::from).toList(),
            page.total(),
            page.page(),
            page.pageSize(),
            page.awaitingReview(),
            page.awaitingPublication(),
            page.runtimeFirmware(),
            page.runtimeResults(),
            page.versionCounts());
    }
}
