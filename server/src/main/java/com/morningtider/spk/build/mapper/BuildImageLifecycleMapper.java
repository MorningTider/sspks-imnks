package com.morningtider.spk.build.mapper;

import java.util.List;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

/** 全库镜像引用与回收审计，不能用工具目录的最近五十条作为依据。 */
@Mapper
public interface BuildImageLifecycleMapper {
    /** 跨配置、任务与历史记录的最小引用信息。 */
    record Use(String image,
        String projectId,
        String projectName,
        String reason,
        int locks,
        int currentLocks) {}

    /** 任务逻辑引用和执行端测得的镜像。 */
    record Task(String id,
        String projectId,
        String projectName,
        String image,
        boolean active,
        boolean observed) {}

    /** 已完成准备记录可将仓库摘要关联到本地完整镜像 ID。 */
    record Prepared(String image,
        String actualImageId,
        String state,
        long updatedAt) {}

    /** 同一任务按最新一次留存的构建预览统计，避免同一镜像的多个引用重复累计。 */
    record ProjectCache(String projectId, long hits, long misses) {}

    /** 固定到管理员核对时的主机和镜像。 */
    record Action(String id,
        String pool,
        String hostId,
        String imageId,
        long lastUsedAt,
        String state,
        long updatedAt) {}

    /** 查询所有构建修订及镜像引用。 */
    List<Use> references();
    /** 查询任务及其间接引用，包含可重试的任务。 */
    List<Task> tasks();
    /** 汇总项目各任务中有明确 BuildKit 步骤计数的缓存记录。 */
    List<ProjectCache> projectCaches();
    /** 查询所有镜像准备任务。 */
    List<Prepared> prepared();
    /** 复核快照、脚本和历史模板内嵌的引用。 */
    List<String> referencesTo(String imageId);
    /** 判断是否仍有在途任务或未结束的镜像租约。 */
    boolean busy();
    /** 按镜像取最近一条授权状态。 */
    List<Action> latest();
    /** 清退过期的未执行授权和没有回执的旧派发。 */
    void expire(@Param("before") long before);
    /** 记录已核对的操作和发起人。 */
    void queue(@Param("action") Action action, @Param("actor") String actor);
    /** 取本池待复核的一条请求。 */
    Action pending(@Param("pool") String pool, @Param("host") String host);
    /** 只允许指定的主机按原状态、授权 ID 和镜像 ID 提交一次。 */
    int transition(@Param("pool") String pool,
        @Param("host") String host,
        @Param("id") String id,
        @Param("image") String image,
        @Param("expected") String expected,
        @Param("next") String next,
        @Param("now") long now);
}
