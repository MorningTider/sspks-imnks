package com.morningtider.spk.build.dto;

import com.morningtider.spk.build.entity.BuildTaskDo;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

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
    String applicationVersion,
    String spkRevision,
    Long heartbeatAt,
    String actualImageId,
    String actualImagePlatform,
    String targetPlatform,
    boolean scriptRepairable,
    boolean replay) {
    private static final Pattern REVISION = Pattern.compile("[0-9]+(?:[._][0-9]+)*-([0-9]+)");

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
            applicationVersion(task),
            spkRevision(task),
            task.getHeartbeatAt(),
            task.getActualImageId(),
            task.getActualImagePlatform(),
            task.getTargetPlatform(),
            task.isScriptRepairable(),
            task.isReplay());
    }

    private static String applicationVersion(BuildTaskDo task) {
        if (task.getApplicationVersion() != null) {
            return task.getApplicationVersion();
        }
        return "TAG".equals(task.getSource()) ||
            "RELEASE".equals(task.getSource())
            ? task.getRefName()
            : null;
    }

    private static String spkRevision(BuildTaskDo task) {
        String version =
            task.getArtifactVersion() == null
                ? task.getPackageVersion()
                : task.getArtifactVersion();
        if (version == null) {
            return null;
        }
        Matcher revision = REVISION.matcher(version);
        return revision.matches() ? revision.group(1) : null;
    }
}
