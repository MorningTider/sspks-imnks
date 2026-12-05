package com.morningtider.spk.upstream.vo;

/**
 * 工作台回读的仓库分析结果。
 */
public record UpstreamAnalysisReportVo(UpstreamAnalysisVo analysis,
    String analyzedAt,
    long attemptedAt,
    String errorCode,
    String errorMessage) {}
