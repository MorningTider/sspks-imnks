package com.morningtider.spk.build.vo;

import com.morningtider.spk.build.component.ImageMirrorRoutes;
import com.morningtider.spk.build.dto.BuildImageDto;
import com.morningtider.spk.platform.dto.ResourceFetchSettings;
import java.util.List;
import java.util.Set;

/**
 * 管理端镜像缓存列表与提交结果。
 */
public record BuildImageVo(String id,
    String image,
    String state,
    String actualImageId,
    String failure,
    String targetPlatform,
    long updatedAt) {
    /**
     * 映射管理端显示字段。
     *
     * @param task 缓存任务
     * @return 可显示的缓存信息
     */
    public static BuildImageVo from(BuildImageDto task) {
        return new BuildImageVo(task.id(),
            task.image(),
            task.state(),
            task.actualImageId(),
            task.failure(),
            task.targetPlatform(),
            task.updatedAt());
    }

    /**
     * 管理台可用仓库及近期缓存任务。
     */
    public record Settings(Set<String> registries,
        List<BuildImageVo> images,
        boolean offlineEnabled,
        long maxArchiveBytes,
        List<ImageMirrorRoutes.Route> mirrorRoutes) {}

    /**
     * 管理员提交的版本标签、固定摘要引用或离线镜像 ID。
     */
    public record Request(String image, String targetPlatform) {}

    /**
     * 执行端领取所用的镜像引用和租约。
     */
    public record Claim(String id,
        String image,
        String leaseId,
        ResourceFetchSettings resourceFetchSettings) {}
}
