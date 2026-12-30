package com.morningtider.spk.build.vo;

import java.util.List;

/** 统计全库修订与构建，并将有时效的主机测量值和逻辑引用分开展示。 */
public record BuildImageLifecycleVo(int retentionDays,
    List<Image> images,
    List<Project> projects,
    List<Pool> pools) {
    /** 镜像大小可能与其他镜像共用存储层，不代表可释放量。 */
    public record Image(String image,
        String actualImageId,
        int projects,
        int locks,
        int currentLocks,
        int activeTasks,
        Long preparedAt,
        List<String> protectedBy,
        boolean eligible,
        Long bytes,
        Long backupBytes,
        String state) {}

    /** 仅公开归属于项目的容器身份、状态和任务，不包含脚本参数和挂载路径。 */
    public record ContainerDetail(String id,
        String imageId,
        String state,
        String role,
        String taskId) {}

    /** 容器明细来自实时采样，缓存命中和未命中来自已留存的 BuildKit 步骤。缺测返回 null。 */
    public record Project(String projectId,
        String projectName,
        List<String> images,
        int tasks,
        int activeTasks,
        List<String> observedImages,
        int locks,
        int currentLocks,
        Integer containers,
        Integer runningContainers,
        Integer residualContainers,
        Long imageBytes,
        Long backupBytes,
        List<ContainerDetail> containerDetails,
        Long cacheHits,
        Long cacheMisses) {}

    /** 禁止将失效的测量值解释成零占用。 */
    public record Pool(String pool,
        String hostId,
        Long sampledAt,
        String status,
        Long cacheBytes,
        Integer containers) {}

    /** 管理员仅能确认一条预览中的不可变镜像和最后使用时间。 */
    public record Request(String image,
        String actualImageId,
        long preparedAt) {}

    /** 排队并不说明已执行，最终状态由主机回执确定。 */
    public record Reply(String state, String message) {}

    /** 短期单次授权，仅发往有归属证据的池管理进程。 */
    public record Command(String id,
        String imageId,
        String reference,
        long lastUsedAt,
        long expiresAt) {}
}
