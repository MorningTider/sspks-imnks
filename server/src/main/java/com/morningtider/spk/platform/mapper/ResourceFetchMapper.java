package com.morningtider.spk.platform.mapper;

import com.morningtider.spk.platform.entity.ResourceFetchLayerDo;
import java.util.List;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

/**
 * 按项目和已保存的流水线节点维护资源获取策略。
 */
@Mapper
public interface ResourceFetchMapper {
    /**
     * 检查范围是否存在，节点需能产生 Worker 任务。
     *
     * @param projectId 项目标识
     * @param nodeId 可选的节点标识
     * @return 是否可配置
     */
    boolean exists(@Param("projectId") String projectId,
        @Param("nodeId") String nodeId);

    /**
     * 查找运行中实际生成此构建的节点。
     *
     * @param projectId 项目标识
     * @param taskId 构建任务
     * @return 节点标识，无覆盖时为空
     */
    String taskNode(@Param("projectId") String projectId,
        @Param("taskId") String taskId);

    /**
     * 获取本级的显式配置。
     *
     * @param projectId 项目标识，全局为空
     * @param nodeId 节点标识，非节点时为空
     * @return JSON 对象或空
     */
    String settings(@Param("projectId") String projectId,
        @Param("nodeId") String nodeId);

    /**
     * 原子替换本级字段。
     *
     * @param layer 指定范围的显式设置
     */
    void replace(ResourceFetchLayerDo layer);

    /**
     * 清除指定项目或节点的覆盖。
     *
     * @param projectId 项目标识
     * @param nodeId 节点标识，项目时为空
     */
    void clear(@Param("projectId") String projectId,
        @Param("nodeId") String nodeId);

    /**
     * 查询受上级策略变动影响的下级覆盖，项目层排在节点层之前。
     *
     * @param projectId 限定的项目，全局更新时为空
     * @return 下级覆盖
     */
    List<ResourceFetchLayerDo> descendants(@Param("projectId") String projectId);

    /**
     * 删除已从项目流水线移除的节点配置。
     *
     * @param projectId 变更的项目
     */
    void pruneNodes(@Param("projectId") String projectId);
}
