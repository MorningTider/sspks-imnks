package com.morningtider.spk.upstream.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.morningtider.spk.upstream.entity.UpstreamWorkflowScheduleDo;
import java.util.List;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

/**
 * 查询定时触发节点并防止并发领取。
 */
@Mapper
public interface UpstreamWorkflowScheduleMapper
    extends BaseMapper<UpstreamWorkflowScheduleDo>
{
    /** 查询已启用且到期的触发节点。 */
    List<UpstreamWorkflowScheduleDo> due(@Param("now") long now);

    /** 仅在触发节点和时间均未改变时推进调度。 */
    int advance(@Param("schedule") UpstreamWorkflowScheduleDo schedule,
        @Param("next") long next);
}
