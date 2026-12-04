package com.morningtider.spk.build.dto;

import com.morningtider.spk.build.entity.BuildTaskDo;

/**
 * 服务层传递的构建任务快照。
 */
public record BuildTaskDto(String id,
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
    Long heartbeatAt,
    String actualImageId,
    String actualImagePlatform) {
    /**
     * 读取任务持久化字段。
     *
     * @param task 当前任务记录
     * @return 构建任务快照
     */
    public static BuildTaskDto from(BuildTaskDo task) {
        return new BuildTaskDto(task.getId(),
            task.getProjectId(),
            task.getRepository(),
            task.getSource(),
            task.getRefName(),
            task.getCommitSha(),
            task.getImage(),
            task.getState(),
            task.getQueuedAt(),
            task.getArtifactId(),
            task.getRecipeSha256(),
            task.getFailureStage(),
            task.getPipelineRevisionId(),
            task.getPackageVersion(),
            task.getArtifactVersion(),
            task.getHeartbeatAt(),
            task.getActualImageId(),
            task.getActualImagePlatform());
    }
}
