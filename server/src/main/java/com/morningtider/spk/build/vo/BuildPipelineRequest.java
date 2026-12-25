package com.morningtider.spk.build.vo;

import com.morningtider.spk.build.dto.BuildPackageIconDto.Mode;
import com.morningtider.spk.build.dto.BuildPipelineDto;
import com.morningtider.spk.build.dto.BuildPipelineStageDto;
import com.morningtider.spk.build.dto.BuildUpgradePolicyDto;
import java.util.List;

/**
 * 由管理员提交的单阶段构建模板及套件配置。
 */
public record BuildPipelineRequest(String template,
    String image,
    String workDirectory,
    String artifactPath,
    String packageInfo,
    String serviceScript,
    String preUpgrade,
    String postUpgrade,
    Boolean cleanupAfterUpgrade,
    BuildUpgradePolicyDto upgradePolicy,
    String packageStep,
    String payloadIconPath,
    Integer schemaVersion,
    List<BuildPipelineStageVo> stages,
    PackageIcon packageIcon) {
    /**
     * 转换工作台提交的构建步骤。
     *
     * @param projectId 项目标识
     * @return 未批准的配方
     */
    public BuildPipelineDto toDraft(String projectId) {
        return new BuildPipelineDto(null,
            projectId,
            template(),
            image(),
            workDirectory(),
            artifactPath(),
            packageInfo(),
            serviceScript(),
            null,
            preUpgrade(),
            postUpgrade(),
            cleanupAfterUpgrade(),
            upgradePolicy(),
            packageStep(),
            schemaVersion(),
            stages() == null
                ? List.of()
                : stages()
                      .stream()
                      .map(stage ->
                          stage == null
                              ? null
                              : new BuildPipelineStageDto(stage.name(),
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
            null,
            payloadIconPath(),
            null);
    }

    /** 图标来源和对应的上传内容或已审批修订。 */
    public record PackageIcon(Mode mode, String upload, String revisionId) {}
}
