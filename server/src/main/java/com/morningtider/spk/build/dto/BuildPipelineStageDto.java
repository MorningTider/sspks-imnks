package com.morningtider.spk.build.dto;

/**
 * 自定义构建阶段及其归档输出配置。
 */
public record BuildPipelineStageDto(String name,
    String image,
    String workDirectory,
    String command,
    String artifactPath) {}
