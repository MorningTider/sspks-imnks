package com.morningtider.spk.upstream.entity;

/**
 * 最近一次接入的持久化任务。只有待处理状态含请求正文。
 */
public record WorkflowOnboardingDo(String projectId,
    String id,
    String actor,
    long submittedAt,
    String requestJson,
    String state,
    String message) {}
