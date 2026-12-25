package com.morningtider.spk.acceptance.dto;

import java.util.List;

/**
 * 验收任务的公开字段，不传递连接配置摘要或授权密码。
 */
public record AcceptanceTaskDto(String id,
    String projectId,
    String runId,
    String nodeId,
    String artifactId,
    String packageId,
    String version,
    String sha256,
    String deviceId,
    String deviceName,
    String host,
    String model,
    String architecture,
    String dsmVersion,
    String installedVersion,
    String state,
    String message,
    String actor,
    long createdAt,
    Long authorizedAt,
    Long startedAt,
    Long completedAt,
    long deadline,
    long revision,
    AcceptancePolicy policy,
    List<AcceptanceStatus.Check> checks) {}
