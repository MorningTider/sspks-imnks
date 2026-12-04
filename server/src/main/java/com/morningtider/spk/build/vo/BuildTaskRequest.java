package com.morningtider.spk.build.vo;

/**
 * 从已检测的上游提交创建构建任务。
 */
public record BuildTaskRequest(String projectId,
    String commitSha,
    String image,
    String pipelineRevisionId,
    String packageVersion,
    String applicationVersion) {}
