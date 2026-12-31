package com.morningtider.spk.upstream.dto;

/**
 * 可公开给管理员的接入回执，不含项目配置。
 */
public record WorkflowOnboardingDto(String id,
    long submittedAt,
    String state,
    String message) {}
