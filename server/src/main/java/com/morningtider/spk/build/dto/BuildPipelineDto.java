package com.morningtider.spk.build.dto;

import com.morningtider.spk.build.entity.BuildPipelineDo;
import java.util.List;

/**
 * 服务层使用的流水线修订。
 */
public record BuildPipelineDto(String id,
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
    List<BuildPipelineStageDto> stages,
    String packageIconSource,
    String payloadIconPath,
    String packageInfoSource) {
    public static final int STEP_SCHEMA_VERSION = 4;
    public static final int COMPOSE_INPUT_SCHEMA_VERSION = 5;
    public static final int TEST_STEP_SCHEMA_VERSION = 7;
    public static final int DEPENDENCY_ARCHIVE_SCHEMA_VERSION = 8;
    public static final int AUTOMATIC_TOOLS = 17;
    // 18 是能分别运行普通自动步骤和 BuildKit 的旧 Worker 能力值。
    public static final int SCRIPT_TOOLS = 19;
    public static final int BUILDKIT_TOOLS = 20;
    public static final int LIMITED_STEPS = 15;
    public static final int LIMITED_BUILDKIT = 16;
    public static final int BUILDKIT_SCHEMA_VERSION = 14;
    public static final int NODE_SCRIPT_SCHEMA_VERSION = 9;
    public static final int PAYLOAD_ICON_SCHEMA_VERSION = 10;
    public static final int MAX_STEPS = 12;

    /**
     * 转换流水线修订。
     *
     * @param revision 已读取的修订
     * @param stages 已保存的自定义阶段
     * @return 当前层使用的修订
     */
    public static BuildPipelineDto from(BuildPipelineDo revision,
        List<BuildPipelineStageDto> stages) {
        String iconSource = revision.packageIcon();
        String payloadIconPath = null;
        if (iconSource != null &&
            iconSource.startsWith(BuildPipelineDo.PAYLOAD_ICON_PREFIX)) {
            payloadIconPath = iconSource.substring(BuildPipelineDo.PAYLOAD_ICON_PREFIX.length());
            iconSource = "PAYLOAD";
        } else if (iconSource != null &&
            iconSource.startsWith(BuildPipelineDo.UPLOADED_ICON_PREFIX)) {
            iconSource = "UPLOAD";
        }
        return new BuildPipelineDto(revision.id(),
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
            revision.upgradePaths() == null
                ? null
                : BuildUpgradePolicyDto.restore(revision.upgradePaths(),
                      revision.healthPort(),
                      revision.healthPath(),
                      revision.upgradeRulesJson()),
            revision.packageStep(),
            revision.schemaVersion(),
            stages,
            iconSource,
            payloadIconPath,
            revision.packageInfoSource());
    }
}
