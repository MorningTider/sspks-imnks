package com.morningtider.spk.upstream.entity;

/**
 * 上游项目当前固定提交的报告和最近一次尝试。
 */
public record UpstreamAnalysisReportDo(String projectId,
    String repository,
    String commitSha,
    String credentialId,
    String reportJson,
    String analyzedAt,
    long attemptedAt,
    String errorCode,
    String errorMessage) {}
