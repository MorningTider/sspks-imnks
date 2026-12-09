package com.morningtider.spk.upstream.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.morningtider.spk.upstream.dto.UpstreamWorkflowDto.PendingApproval;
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

    /** 统计匹配条件的顶层运行。 */
    long countHistory(@Param("projectId") String projectId,
        @Param("keyword") String keyword,
        @Param("state") String state,
        @Param("trigger") String trigger,
        @Param("entry") String entry);

    /** 读取当前页的顶层运行。 */
    List<UpstreamWorkflowRunDo> history(@Param("projectId") String projectId,
        @Param("keyword") String keyword,
        @Param("state") String state,
        @Param("trigger") String trigger,
        @Param("entry") String entry,
        @Param("offset") long offset,
        @Param("limit") int limit);

    /** 统计全局运行监控中匹配筛选条件的顶层运行。 */
    long countMonitored(@Param("filter") MonitorFilter filter);

    /** 对全局运行监控使用数据库排序和分页。 */
    List<UpstreamWorkflowRunDo> monitored(@Param("filter") MonitorFilter filter,
        @Param("offset") long offset,
        @Param("limit") int limit);

    /** 查询一页运行对应的待审批节点。 */
    List<PendingApproval> pendingForRuns(@Param("ids") List<String> ids);

    /** 统计当前账号待审项目。 */
    long countAssigned(@Param("actor") String actor,
        @Param("keyword") String keyword);

    /** 按最早等待时间分页读取当前账号的待审节点。 */
    List<PendingApproval> assigned(@Param("actor") String actor,
        @Param("keyword") String keyword,
        @Param("offset") long offset,
        @Param("limit") int limit);

    /** 管理台筛选参数，日期边界采用毫秒级时间戳。 */
    record MonitorFilter(String projectId,
        String keyword,
        String state,
        String trigger,
        Long from,
        Long to) {}

    /** 删除已结束的顶层运行及其子运行。 */
    int deleteFinished(@Param("projectId") String projectId,
        @Param("id") String id);

    /** 查找与顶层运行一起清理的运行标识。 */
    List<String> familyIds(@Param("projectId") String projectId,
        @Param("id") String id);

    /** 查询项目的全部运行标识。 */
    List<String> projectRunIds(@Param("projectId") String projectId);

    /** 检测显式事件创建的运行是否已被管理员删除。 */
    boolean wasDeleted(@Param("id") String id);

    /** 按固定输入去重，已存在时保留其运行结果。 */
    int enqueue(UpstreamWorkflowRunDo run);

    /** 查询下一条可执行或租约已过期的记录。 */
    UpstreamWorkflowRunDo next(@Param("now") long now);

    /** 领取前重新检查可执行时间，防止同一步骤重复执行。 */
    int claim(@Param("id") String id,
        @Param("now") long now,
        @Param("until") long until);

    /** 读取运行状态和已记录的计时。 */
    UpstreamWorkflowRunDo withTiming(@Param("id") String id);

    /** 记录第一次领取并开始或继续当前执行期间。 */
    void startTiming(@Param("id") String id,
        @Param("now") long now,
        @Param("first") boolean first);

    /** 更新审批等待区间，并在完成时封存本段计时。 */
    void updateTiming(@Param("id") String id,
        @Param("now") long now,
        @Param("approval") boolean approval,
        @Param("finished") boolean finished);

    /** 读取单次运行持久化的节点进度。 */
    String runtime(@Param("id") String id);

    /** 保存节点状态，与运行的队列状态同时更新。 */
    int saveRuntime(@Param("id") String id, @Param("json") String json);
}
