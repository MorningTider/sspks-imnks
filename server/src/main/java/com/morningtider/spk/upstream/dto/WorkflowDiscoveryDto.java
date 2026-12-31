package com.morningtider.spk.upstream.dto;

/**
 * 提交检测与声明识别的只读回执，未获得任何审批或执行权限。
 */
public record WorkflowDiscoveryDto(String id,
    String state,
    String commitSha,
    String message,
    long submittedAt,
    String mode) {}
