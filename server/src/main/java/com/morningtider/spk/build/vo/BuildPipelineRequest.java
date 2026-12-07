package com.morningtider.spk.build.vo;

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
    List<BuildPipelineStageVo> stages) {}
