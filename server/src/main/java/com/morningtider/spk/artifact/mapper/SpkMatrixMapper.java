package com.morningtider.spk.artifact.mapper;

import com.morningtider.spk.upstream.entity.UpstreamWorkflowRunDo;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

/**
 * 多架构首次审批和晋级范围。回传和放行分别在各自的事务内提交。
 */
@Mapper
public interface SpkMatrixMapper {
    /**
     * 查找本次子构建所属的多架构运行。
     *
     * @param child 子运行标识
     * @return 父运行，没有多架构节点时为空
     */
    UpstreamWorkflowRunDo parent(String child);

    /**
     * 首次入库标记制品所需目标，重新回传不能削减目标集合。
     *
     * @param scope 制品及必需目标
     */
    void remember(Scope scope);

    /**
     * 查询候选是否受整组发布约束。
     *
     * @param id 制品标识
     * @return 架构、必需目标以及最近一次整组批准记录
     */
    Scope scope(String id);

    /**
     * 同一制品曾成功公开后允许使用既有下架与恢复机制。
     *
     * @param id 制品标识
     * @return 历史是否已成功发布
     */
    boolean published(String id);

    /**
     * 在整组事务中登记允许的审批或发布运行，任一变更失败会整组回滚。
     *
     * @param id 制品标识
     * @param runId 父流程标识
     * @param release 本次为发布操作
     */
    void grant(@Param("id") String id,
        @Param("runId") String runId,
        @Param("release") boolean release);

    /**
     * 制品首次回传时固定的架构范围及整组晋级记录。
     */
    record Scope(String artifactId,
        String projectId,
        String architecture,
        String targetsJson,
        String approvedRun,
        String releasedRun) {}
}
