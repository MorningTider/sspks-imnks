package com.morningtider.spk.build.dto;

import java.util.List;

/**
 * 构建步骤及其输入和归档输出配置。
 */
public record BuildPipelineStageDto(String name,
    String image,
    String workDirectory,
    String command,
    String artifactPath,
    String executor,
    String stepKey,
    List<String> inputSteps,
    String dependencyArchiveSha256) {
    public BuildPipelineStageDto {
        command = command == null ? "" : command;
        inputSteps = inputSteps == null ? List.of() : inputSteps;
        executor = executor == null ? "shell" : executor;
        if (dependencyArchiveSha256 != null && dependencyArchiveSha256.isEmpty()) {
            dependencyArchiveSha256 = null;
        }
    }
}
