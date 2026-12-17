package com.morningtider.spk.build.vo;

import java.util.List;

/**
 * 构建步骤及其输入和归档输出配置。
 */
public record BuildPipelineStageVo(String name,
    String image,
    String workDirectory,
    String command,
    String artifactPath,
    String executor,
    String stepKey,
    List<String> inputSteps,
    String dependencyArchiveSha256,
    String dependencyInput,
    Integer timeoutSeconds,
    Integer cpuPercent,
    Integer memoryMiB,
    Integer pids,
    Integer tmpMiB,
    Integer fileMiB) {}
