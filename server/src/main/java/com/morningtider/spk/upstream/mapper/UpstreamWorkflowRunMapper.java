package com.morningtider.spk.upstream.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.morningtider.spk.upstream.dto.UpstreamWorkflowDto.CacheSummary;
import com.morningtider.spk.upstream.dto.UpstreamWorkflowDto.MonitorGroup;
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
    /** 发布事务提交时的制品及当前在架、摘要匹配状态。 */
    record PublicationReceipt(String artifactId,
        String sha256,
        boolean active) {}

    /**
     * 查询同一次运行同一个节点已提交的完整制品集合。
     *
     * @param runId 运行标识
     * @param nodeId 发布节点
     * @return 之前提交的逐包回执
     */
    List<PublicationReceipt> receipts(@Param("runId") String runId,
        @Param("nodeId") String nodeId);

    /**
     * 在发布事务内为一个已核验的制品登记回执。
     *
     * @param runId 运行标识
     * @param nodeId 发布节点
     * @param artifact 已发布制品
     * @param sha256 发布事务中的文件摘要
     */
    void receipt(@Param("runId") String runId,
        @Param("nodeId") String nodeId,
        @Param("artifact") String artifact,
        @Param("sha256") String sha256);

    /** 查询本次重发的根运行，构建矩阵下的所有架构共用该标识。 */
    String reissueRoot(@Param("run") String runId,
        @Param("project") String projectId);

    /**
     * 查询同一项目、流程修订、提交和上游修订对应的套件修订号。
     *
     * @param run 当前流程运行
     * @param commit 固定的源码提交
     * @param packageId 套件标识
     * @param base 基础版本
     * @param tagRevision 上游标签的修订号，分支和普通标签取零
     * @param reissueRoot 重发根运行标识，常规构建为空
     * @return 已预约的套件修订号
     */
    // prettier-ignore
    Long reservedRevision(@Param("run") UpstreamWorkflowRunDo run
            , @Param("commit") String commit
            , @Param("packageId") String packageId
            , @Param("base") String base
            , @Param("tagRevision") long tagRevision
            , @Param("reissueRoot") String reissueRoot);

    /**
     * 在构建入队事务内按套件已有版本和预约记录分配下一个修订号。
     *
     * @param run 当前流程运行
     * @param commit 固定的源码提交
     * @param packageId 套件标识
     * @param base 基础版本
     * @param tagRevision 上游标签的修订号，分支和普通标签取零
     * @param reissueRoot 重发根运行标识，常规构建为空
     * @param floor 本次允许分配的最低套件修订号
     */
    // prettier-ignore
    void reserveRevision(@Param("run") UpstreamWorkflowRunDo run
            , @Param("commit") String commit
            , @Param("packageId") String packageId
            , @Param("base") String base
            , @Param("tagRevision") long tagRevision
            , @Param("reissueRoot") String reissueRoot
            , @Param("floor") long floor);

    /**
     * 查找由事件标识创建的、完全相同输入的手动运行。
     *
     * @param projectId 项目标识
     * @param revision 当前流程修订
     * @param entryId 触发入口
     * @param repository 固定仓库
     * @param candidate 规范化的版本、提交及附件
     * @param resourceInputs 按节点和字段排序的跟随资源取件参数，未跟随时为空
     * @return 匹配的运行标识
     */
    String matchingManualRun(@Param("projectId") String projectId,
        @Param("revision") String revision,
        @Param("entryId") String entryId,
        @Param("repository") String repository,
        @Param("candidate") String candidate,
        @Param("resourceInputs") String resourceInputs);

    /**
     * 判断同仓库同入口是否已有更新的有效运行或同输入的后续操作，防止自动恢复旧版本。
     *
     * @param run 原运行
     * @return 有效的新运行是否存在
     */
    boolean hasNewerRun(@Param("run") UpstreamWorkflowRunDo run);

    /**
     * 查询同一入口同一仓库中已成功或正在执行的版本。
     *
     * @param projectId 项目标识
     * @param entryId 入口标识
     * @param repository 仓库地址
     * @param ref 上游引用
     * @param commit 固定提交，仅跟踪标签时为空
     * @param source 版本来源
     * @param resourceInputs 按节点和字段排序的跟随资源取件参数，未跟随时为空
     * @return 已有运行标识，无匹配时为空
     */
    public String existingVersionRun(@Param("projectId") String projectId,
        @Param("entryId") String entryId,
        @Param("repository") String repository,
        @Param("ref") String ref,
        @Param("commit") String commit,
        @Param("source") String source,
        @Param("resourceInputs") String resourceInputs);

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
    List<MonitorGroup> monitorGroups(@Param("filter") MonitorFilter filter);

    /** 按任务去重，统计有可识别缓存记录的构建。 */
    CacheSummary monitorCache(@Param("filter") MonitorFilter filter);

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

    /** 为当前运行及其活动后代登记取消请求。 */
    int requestCancellation(@Param("id") String id,
        @Param("actor") String actor,
        @Param("now") long now);

    /** 查询已经登记的取消请求时间。 */
    Long cancellation(@Param("id") String id);

    /** 选择租约已经释放且可关闭的运行。 */
    UpstreamWorkflowRunDo nextCancellation(@Param("now") long now);

    /** 已领取节点在执行边界释放租约并保存产物链接。 */
    int yieldCancellation(@Param("id") String id,
        @Param("until") long until,
        @Param("now") long now,
        @Param("artifact") String artifact,
        @Param("build") String build);

    /** 检查同一构建是否还被其他活动运行使用。 */
    boolean activeBuildConsumer(@Param("id") String id,
        @Param("projectId") String projectId,
        @Param("buildId") String buildId);

    /** 等待 Worker 退出后再检查取消状态。 */
    void deferCancellation(@Param("id") String id,
        @Param("retryAt") long retryAt);

    /** 关闭仍有效的取消请求，记录数据保留给运行跟踪。 */
    int closeCancellation(@Param("id") String id, @Param("now") long now);

    /** 保存用户可见的取消完成时间。 */
    void completeCancellation(@Param("id") String id, @Param("now") long now);

    /** 撤销仍未投递的待审批通知。 */
    void dropApprovalNotifications(@Param("id") String id,
        @Param("now") long now);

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
