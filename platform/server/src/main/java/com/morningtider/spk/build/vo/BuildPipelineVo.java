package com.morningtider.spk.build.vo;

import com.morningtider.spk.build.dto.BuildPipelineDto;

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
    String postUpgrade) {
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
            revision.postUpgrade());
    }
}
