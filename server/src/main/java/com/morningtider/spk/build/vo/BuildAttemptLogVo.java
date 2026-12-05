package com.morningtider.spk.build.vo;

import com.morningtider.spk.build.dto.BuildAttemptLogDetailDto;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 管理端可读取的构建尝试输出。
 */
public record BuildAttemptLogVo(String attemptId,
    String output,
    Map<String, String> phaseOutputs,
    Map<String, ImageEvidence> phaseImages,
    boolean archiveAvailable) {
    /**
     * 阶段创建容器时实际使用的镜像标识及平台。
     */
    public record ImageEvidence(String actualImageId,
        String actualImagePlatform) {}

    /**
     * 映射日志及阶段镜像至工作台响应。
     *
     * @param log 一次构建尝试的输出
     * @return 工作台日志响应
     */
    public static BuildAttemptLogVo from(BuildAttemptLogDetailDto log) {
        Map<String, ImageEvidence> images = new LinkedHashMap<>();
        log.phaseImages().forEach((stage, image) ->
            images.put(stage,
                new ImageEvidence(image.actualImageId(),
                    image.actualImagePlatform())));
        return new BuildAttemptLogVo(log.attemptId(),
            log.output(),
            log.phaseOutputs(),
            images,
            log.archiveAvailable());
    }
}
