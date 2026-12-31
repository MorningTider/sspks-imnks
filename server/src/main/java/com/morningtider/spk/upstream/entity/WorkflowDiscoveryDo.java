package com.morningtider.spk.upstream.entity;

/**
 * 领取时比对项目设置，重启后按原请求继续识别。
 */
public record WorkflowDiscoveryDo(String projectId,
    String id,
    String actor,
    long submittedAt,
    String projectJson,
    String mode) {}
