package com.morningtider.spk.artifact.dto;

import java.util.List;
import java.util.Map;

/**
 * 后台安装包分页数据及审批队列数量。
 */
public record SpkArtifactPageDto(List<SpkArtifactDto> items,
    long total,
    int page,
    int pageSize,
    long awaitingReview,
    long awaitingPublication,
    String runtimeFirmware,
    Map<String, String> runtimeResults,
    Map<String, Long> versionCounts) {}
