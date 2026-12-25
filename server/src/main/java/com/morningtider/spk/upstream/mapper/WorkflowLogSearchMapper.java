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
        Long to,
        boolean suppressSecrets) {
        /**
         * 创建管理员在工作台使用的日志搜索条件。
         *
         * @param keyword 检索关键词
         * @param projectId 限定项目，可为空
         * @param source 日志来源
         * @param from 起始时间
         * @param to 截止时间
         */
        public LogFilter(String keyword,
            String projectId,
            String source,
            Long from,
            Long to) {
            this(keyword, projectId, source, from, to, false);
        }
    }
}
