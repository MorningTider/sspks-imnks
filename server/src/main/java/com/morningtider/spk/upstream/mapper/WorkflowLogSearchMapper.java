package com.morningtider.spk.upstream.mapper;

import com.morningtider.spk.upstream.dto.WorkflowLogMatch;
import java.util.List;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

/** 在数据库按查询条件过滤和分页运行日志、构建归档匹配项。 */
@Mapper
public interface WorkflowLogSearchMapper {
    /** 统计匹配的节点日志与构建尝试。 */
    long count(@Param("filter") LogFilter filter);

    /** 读取匹配记录的一页，归档结果按构建尝试分组。 */
    List<WorkflowLogMatch> page(@Param("filter") LogFilter filter,
        @Param("offset") long offset,
        @Param("limit") int limit);

    /** 日志内容、所属项目、来源和时间范围。 */
    record LogFilter(String keyword,
        String projectId,
        String source,
        Long from,
        Long to) {}
}
