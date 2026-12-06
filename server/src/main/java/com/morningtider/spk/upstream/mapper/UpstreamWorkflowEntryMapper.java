package com.morningtider.spk.upstream.mapper;

import com.morningtider.spk.upstream.entity.UpstreamWorkflowEntryDo;
import java.util.List;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

/**
 * 维护同一流水线下的触发节点及领取状态。
 */
@Mapper
public interface UpstreamWorkflowEntryMapper {
    /** 查询项目的所有入口。 */
    List<UpstreamWorkflowEntryDo> list(@Param("projectId") String projectId);

    /** 查询指定入口。 */
    UpstreamWorkflowEntryDo read(@Param("projectId") String projectId,
        @Param("id") String id);

    /** 保存一个入口。 */
    void save(UpstreamWorkflowEntryDo entry);

    /** 删除一个入口。 */
    void remove(@Param("projectId") String projectId, @Param("id") String id);

    /** 查询到期的日历入口。 */
    List<UpstreamWorkflowEntryDo> due(@Param("now") long now);

    /** 条件更新领取时间，防止重复运行。 */
    int advance(@Param("entry") UpstreamWorkflowEntryDo entry,
        @Param("next") long next,
        @Param("now") long now);
}
