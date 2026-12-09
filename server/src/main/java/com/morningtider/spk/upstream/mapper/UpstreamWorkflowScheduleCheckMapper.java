package com.morningtider.spk.upstream.mapper;

import com.morningtider.spk.upstream.dto.UpstreamWorkflowDto.ScheduleCheck;
import java.util.List;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

/** 保存每次调度触发检查及其关联运行。 */
@Mapper
public interface UpstreamWorkflowScheduleCheckMapper {
    /** 随调度领取一起写入检查开始记录。 */
    int begin(@Param("id") String id,
        @Param("project") String project,
        @Param("entry") String entry,
        @Param("name") String name,
        @Param("scheduled") long scheduled,
        @Param("now") long now);

    /** 记录上游检查及入队的最终结果。 */
    int finish(@Param("id") String id,
        @Param("outcome") String outcome,
        @Param("detail") String detail,
        @Param("ref") String ref,
        @Param("run") String run);

    /** 读取项目范围内的失败记录，过期检查也可补查。 */
    RetrySource retrySource(@Param("project") String project,
        @Param("id") String id,
        @Param("cutoff") long cutoff);

    /** 将新记录关联到原失败记录，防止重复补查。 */
    int attachRetry(@Param("id") String id, @Param("original") String original);

    /** 保留补查来源的原定触发时间与入口。 */
    record RetrySource(String entryId, String entryName, long scheduledAt) {}

    /** 统计所选入口的检查结果及其历史运行。 */
    long count(@Param("project") String project,
        @Param("entry") String entry,
        @Param("keyword") String keyword,
        @Param("outcome") String outcome,
        @Param("cutoff") long cutoff);

    /** 查询当前页的检查结果。 */
    List<ScheduleCheck> page(@Param("project") String project,
        @Param("entry") String entry,
        @Param("keyword") String keyword,
        @Param("outcome") String outcome,
        @Param("cutoff") long cutoff,
        @Param("offset") long offset,
        @Param("limit") int limit);
}
