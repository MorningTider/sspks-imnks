package com.morningtider.spk.build.dto;

import com.morningtider.spk.build.entity.BuildPipelineDo;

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
    String postUpgrade) {
    /**
     * 转换流水线修订。
     *
     * @param revision 已读取的修订
     * @return 当前层使用的修订
     */
    public static BuildPipelineDto from(BuildPipelineDo revision) {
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
            revision.postUpgrade());
    }
}
