package com.morningtider.spk.build.vo;

/**
 * 自定义构建阶段及其归档输出配置。
 */
public record BuildPipelineStageVo(String name,
    String image,
    String workDirectory,
    String command,
    String artifactPath) {}
