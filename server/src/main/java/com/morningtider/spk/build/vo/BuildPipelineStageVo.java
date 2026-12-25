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
    Integer fileMiB,
    String autoToolchain,
    String toolchainLock) {
    /** 兼容手动锁定镜像的旧步骤。 */
    public BuildPipelineStageVo(String name,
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
}
