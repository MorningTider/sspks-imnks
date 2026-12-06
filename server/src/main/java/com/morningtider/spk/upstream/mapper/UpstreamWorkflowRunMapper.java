package com.morningtider.spk.upstream.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.morningtider.spk.upstream.entity.UpstreamWorkflowRunDo;
import java.util.List;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

/**
 * 保存运行快照并原子领取到期步骤。
 */
@Mapper
public interface UpstreamWorkflowRunMapper
    extends BaseMapper<UpstreamWorkflowRunDo>
{
    /** 查询流水线的最近顶层运行。 */
    List<UpstreamWorkflowRunDo> recent(@Param("projectId") String projectId);

    /** 按固定输入去重，已存在时保留其运行结果。 */
    int enqueue(UpstreamWorkflowRunDo run);

    /** 查询下一条可执行或租约已过期的记录。 */
    UpstreamWorkflowRunDo next(@Param("now") long now);

    /** 领取前重新检查可执行时间，防止同一步骤重复执行。 */
    int claim(@Param("id") String id,
        @Param("now") long now,
        @Param("until") long until);

    /** 读取单次运行持久化的节点进度。 */
    String runtime(@Param("id") String id);

    /** 保存节点状态，与运行的队列状态同时更新。 */
    int saveRuntime(@Param("id") String id, @Param("json") String json);
}
