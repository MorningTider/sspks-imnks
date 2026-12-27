package com.morningtider.spk.build.dto;

import com.morningtider.spk.build.entity.BuildImageDo;
import com.morningtider.spk.platform.dto.ResourceFetchSettings;

/**
 * 构建镜像缓存状态及执行端结果。
 */
public record BuildImageDto(String id,
    String image,
    String state,
    String actualImageId,
    String failure,
    String targetPlatform,
    long updatedAt) {
    /**
     * 转换持久层任务，隐藏租约。
     *
     * @param task 缓存任务
     * @return 可供管理端读取的状态
     */
    public static BuildImageDto from(BuildImageDo task) {
        return new BuildImageDto(task.getId(),
            task.getImage(),
            task.getState(),
            task.getActualImageId(),
            task.getFailure(),
            task.getTargetPlatform(),
            task.getUpdatedAt());
    }

    /**
     * 分配给执行端的一次缓存任务。
     */
    public record Claim(String id,
        String image,
        String leaseId,
        ResourceFetchSettings resourceFetchSettings) {}

    /**
     * 执行端实际验证的镜像标识，或者受限的失败原因。
     */
    public record Outcome(String actualImageId, String failure) {}
}
