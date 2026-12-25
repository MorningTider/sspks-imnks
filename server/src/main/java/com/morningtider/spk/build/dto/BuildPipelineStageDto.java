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
    String dependencyArchiveSha256,
    String dependencyInput,
    Integer timeoutSeconds,
    Integer cpuPercent,
    Integer memoryMiB,
    Integer pids,
    Integer tmpMiB,
    Integer fileMiB,
    String autoToolchain,
    String toolchainLock) {
    /** 兼容手动锁定镜像的旧步骤。 */
    public BuildPipelineStageDto(String name,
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
        Integer fileMiB) {
        this(name,
            image,
            workDirectory,
            command,
            artifactPath,
            executor,
            stepKey,
            inputSteps,
            dependencyArchiveSha256,
            dependencyInput,
            timeoutSeconds,
            cpuPercent,
            memoryMiB,
            pids,
            tmpMiB,
            fileMiB,
            null,
            null);
    }

    /** 有独立额度的步骤必须由支持新格式的执行端领取。 */
    public boolean hasLimits() {
        return (timeoutSeconds != null ||
            cpuPercent != null ||
            memoryMiB != null ||
            pids != null ||
            tmpMiB != null ||
            fileMiB != null);
    }

    /** 与容器端检查相同的资源边界。 */
    public boolean validLimits() {
        return ((timeoutSeconds == null ||
                (timeoutSeconds >= 1 && timeoutSeconds <= 3600)) &&
            (cpuPercent == null || (cpuPercent >= 10 && cpuPercent <= 100)) &&
            (memoryMiB == null || (memoryMiB >= 64 && memoryMiB <= 1024)) &&
            (pids == null || (pids >= 16 && pids <= 128)) &&
            (tmpMiB == null || (tmpMiB >= 8 && tmpMiB <= 256)) &&
            (fileMiB == null || (fileMiB >= 1 && fileMiB <= 512)));
    }

    public BuildPipelineStageDto(String name,
        String image,
        String workDirectory,
        String command,
        String artifactPath,
        String executor,
        String stepKey,
        List<String> inputSteps,
        String dependencyArchiveSha256) {
        this(name,
            image,
            workDirectory,
            command,
            artifactPath,
            executor,
            stepKey,
            inputSteps,
            dependencyArchiveSha256,
            null,
            null,
            null,
            null,
            null,
            null,
            null);
    }

    public BuildPipelineStageDto {
        dependencyInput =
            dependencyInput == null || dependencyInput.isBlank()
                ? null
                : dependencyInput.strip();
        command = command == null ? "" : command;
        inputSteps = inputSteps == null ? List.of() : inputSteps;
        executor = executor == null ? "shell" : executor;
        if (dependencyArchiveSha256 != null && dependencyArchiveSha256.isEmpty()) {
            dependencyArchiveSha256 = null;
        }
    }
}
