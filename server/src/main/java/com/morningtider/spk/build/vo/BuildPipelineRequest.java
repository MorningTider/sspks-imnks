package com.morningtider.spk.build.vo;

import com.morningtider.spk.build.dto.BuildPackageIconDto.Mode;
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
    String packageStep,
    String payloadIconPath,
    Integer schemaVersion,
    List<BuildPipelineStageVo> stages,
    PackageIcon packageIcon) {
    /** 图标来源和对应的上传内容或已审批修订。 */
    public record PackageIcon(Mode mode, String upload, String revisionId) {}
}
