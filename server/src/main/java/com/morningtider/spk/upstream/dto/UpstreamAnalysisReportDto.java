package com.morningtider.spk.upstream.dto;

/**
 * 固定提交最近可读的分析报告和本次尝试状态。
 */
public record UpstreamAnalysisReportDto(UpstreamAnalysisDto analysis,
    String analyzedAt,
    long attemptedAt,
    String errorCode,
    String errorMessage) {}
