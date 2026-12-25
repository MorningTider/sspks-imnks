package com.morningtider.spk.build.vo;

import com.morningtider.spk.build.dto.BuildPipelineDto;
import com.morningtider.spk.build.dto.BuildUpgradePolicyDto;
import java.util.List;

/**
 * 平台保存的流水线修订及审批状态。
 */
public record BuildPipelineVo(String id,
    String projectId,
    String template,
    String image,
    String workDirectory,
    String artifactPath,
    String packageInfo,
    String serviceScript,
    String approvedBy,
    String preUpgrade,
    String postUpgrade,
    Boolean cleanupAfterUpgrade,
    BuildUpgradePolicyDto upgradePolicy,
    String packageStep,
    Integer schemaVersion,
    List<BuildPipelineStageVo> stages,
    String packageIconSource,
    String payloadIconPath,
    String packageInfoSource) {
    /**
     * 转换流水线修订。
     *
     * @param revision 已读取的修订
     * @return 当前层使用的修订
     */
    public static BuildPipelineVo from(BuildPipelineDto revision) {
        return new BuildPipelineVo(revision.id(),
            revision.projectId(),
            revision.template(),
            revision.image(),
            revision.workDirectory(),
            revision.artifactPath(),
            revision.packageInfo(),
            revision.serviceScript(),
            revision.approvedBy(),
            revision.preUpgrade(),
            revision.postUpgrade(),
            revision.cleanupAfterUpgrade(),
            revision.upgradePolicy(),
            revision.packageStep(),
            revision.schemaVersion(),
            revision
                .stages()
                .stream()
                .map(stage ->
                    new BuildPipelineStageVo(stage.name(),
                        stage.image(),
                        stage.workDirectory(),
                        stage.command(),
                        stage.artifactPath(),
                        stage.executor(),
                        stage.stepKey(),
                        stage.inputSteps(),
                        stage.dependencyArchiveSha256(),
                        stage.dependencyInput(),
                        stage.timeoutSeconds(),
                        stage.cpuPercent(),
                        stage.memoryMiB(),
                        stage.pids(),
                        stage.tmpMiB(),
                        stage.fileMiB(),
                        stage.autoToolchain(),
                        stage.toolchainLock()))
                .toList(),
            revision.packageIconSource(),
            revision.payloadIconPath(),
            revision.packageInfoSource());
    }
}
