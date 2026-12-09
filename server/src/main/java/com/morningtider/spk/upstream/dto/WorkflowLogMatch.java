package com.morningtider.spk.upstream.dto;

/** 一条跨运行日志搜索结果，附带对应流程或构建归档标识。 */
public record WorkflowLogMatch(String id,
    String source,
    String projectId,
    String projectName,
    String runId,
    String nodeId,
    String buildId,
    String attemptId,
    long occurredAt,
    boolean archiveAvailable,
    String snippet) {}
