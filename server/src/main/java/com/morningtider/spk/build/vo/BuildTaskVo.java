package com.morningtider.spk.build.vo;

import com.morningtider.spk.build.dto.BuildTaskDto;

/**
 * 管理端展示的构建任务及当前状态。
 */
public record BuildTaskVo(String id,
    String projectId,
    String repository,
    String source,
    String refName,
    String commitSha,
    String image,
    String state,
    String queuedAt,
    String artifactId,
    String recipeSha256,
    String failureStage,
    String pipelineRevisionId,
    String packageVersion,
    String artifactVersion,
    String applicationVersion,
    String spkRevision,
    Long heartbeatAt,
    String actualImageId,
    String actualImagePlatform,
    String targetPlatform,
    boolean scriptRepairable,
    boolean replay) {
    /**
     * 转换构建任务快照。
     *
     * @param task 当前任务快照
     * @return 管理端响应
     */
    public static BuildTaskVo from(BuildTaskDto task) {
        return new BuildTaskVo(task.id(),
            task.projectId(),
            task.repository(),
            task.source(),
            task.refName(),
            task.commitSha(),
            task.image(),
            task.state(),
            task.queuedAt(),
            task.artifactId(),
            task.recipeSha256(),
            task.failureStage(),
            task.pipelineRevisionId(),
            task.packageVersion(),
            task.artifactVersion(),
            task.applicationVersion(),
            task.spkRevision(),
            task.heartbeatAt(),
            task.actualImageId(),
            task.actualImagePlatform(),
            task.targetPlatform(),
            task.scriptRepairable(),
            task.replay());
    }
}
