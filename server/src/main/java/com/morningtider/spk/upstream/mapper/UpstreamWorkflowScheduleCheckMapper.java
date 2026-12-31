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

    /** 入队前确认本次检查仍有效，未被补查接替。 */
    boolean checking(@Param("id") String id);

    /** 记录上游检查及入队的最终结果。 */
    int finish(@Param("id") String id,
        @Param("outcome") String outcome,
        @Param("detail") String detail,
        @Param("ref") String ref,
        @Param("run") String run);

    /**
     * 仅在确有调度首跑记录时扣除首跑。旧版直接入队的运行没有相应的检查记录。
     *
     * @param runId 运行标识
     * @param scheduled 是否定时首跑
     * @param createdAt 运行创建时间
     * @return 已消耗的调度补试次数
     */
    int recoveries(@Param("runId") String runId,
        @Param("scheduled") boolean scheduled,
        @Param("createdAt") long createdAt);

    /**
     * 检查同一入口是否已有更新的调度，避免迟到的旧结果再次入队。
     *
     * @param id 检查标识
     * @return 已有更新调度时返回真
     */
    boolean superseded(@Param("id") String id);

    /** 读取项目范围内的失败记录，过期检查也可补查。 */
    RetrySource retrySource(@Param("project") String project,
        @Param("id") String id,
        @Param("cutoff") long cutoff);

    /** 将新记录关联到原失败记录，防止重复补查。 */
    int attachRetry(@Param("id") String id, @Param("original") String original);

    /** 保留补查来源的原定触发时间与入口。 */
    record RetrySource(String entryId, String entryName, long scheduledAt) {}

    /** 调度器领取的补查记录。 */
    record Pending(String checkId,
        String projectId,
        int attempt,
        String revision) {}

    /** 仅为没有更新触发记录的失败检查安排一次补查。 */
    int defer(@Param("checkId") String checkId,
        @Param("due") long due,
        @Param("attempt") int attempt,
        @Param("revision") String revision);

    /** 按时间读取待补查记录。 */
    List<Pending> due(@Param("now") long now);

    /** 领取时保存配置指纹和已用补查额度。 */
    void track(@Param("id") String id,
        @Param("revision") String revision,
        @Param("attempt") int attempt);

    /** 只恢复有输入指纹且未完成交接的检查。 */
    List<Pending> interrupted(@Param("cutoff") long cutoff);

    /** 手动补查、自动领取或调度失效后移除待办。 */
    int removePending(@Param("checkId") String checkId);

    /** 新一轮正常调度覆盖同入口尚未领取的旧补查。 */
    void supersede(@Param("project") String project,
        @Param("entry") String entry,
        @Param("scheduled") long scheduled);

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
