package com.morningtider.spk.build.dto;

import java.util.Map;

/**
 * 一次构建尝试的输出及按阶段读取的内容。
 */
public record BuildAttemptLogDetailDto(String attemptId,
    String output,
    Map<String, String> phaseOutputs,
    Map<String, ImageEvidence> phaseImages,
    boolean archiveAvailable) {
    /**
     * 执行端观测到的阶段容器镜像。
     */
    public record ImageEvidence(String actualImageId,
        String actualImagePlatform) {}
}
