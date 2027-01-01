package com.morningtider.spk.upstream.service;

import com.morningtider.spk.common.vo.ListPage;
import com.morningtider.spk.upstream.dto.UpstreamCheckDto;
import com.morningtider.spk.upstream.dto.UpstreamMonitorDto;
import com.morningtider.spk.upstream.dto.UpstreamProjectDto;
import com.morningtider.spk.upstream.dto.UpstreamWorkflowCalendarDto;
import com.morningtider.spk.upstream.dto.UpstreamWorkflowDto;
import com.morningtider.spk.upstream.dto.UpstreamWorkflowDto.AdaptationScope;
import com.morningtider.spk.upstream.dto.UpstreamWorkflowDto.ApprovalDecision;
import com.morningtider.spk.upstream.dto.UpstreamWorkflowDto.ApprovalTask;
import com.morningtider.spk.upstream.dto.UpstreamWorkflowDto.ChildRun;
import com.morningtider.spk.upstream.dto.UpstreamWorkflowDto.MonitorPage;
import com.morningtider.spk.upstream.dto.UpstreamWorkflowDto.PendingApproval;
import com.morningtider.spk.upstream.dto.UpstreamWorkflowDto.Run;
import com.morningtider.spk.upstream.dto.UpstreamWorkflowDto.RunSummary;
import com.morningtider.spk.upstream.dto.UpstreamWorkflowDto.ScheduleCheck;
import com.morningtider.spk.upstream.dto.UpstreamWorkflowSetupDto;
import com.morningtider.spk.upstream.mapper.UpstreamWorkflowRunMapper.MonitorFilter;
import java.io.InputStream;
import java.util.List;
import java.util.UUID;

/**
 * 保存项目编排，固定版本输入，并驱动每个更新节点。
 */
public interface UpstreamWorkflowService {
    /**
     * 按画布草稿预览新提交的适配范围，不派生修订。
     *
     * @param projectId 项目标识
     * @param draft 待保存的画布
     * @return 按构建节点和修订分列的适配范围
     */
    List<AdaptationScope> adaptationCoverage(String projectId,
        UpstreamWorkflowDto draft);

    /**
     * 在同一事务内切换应用配方和调度去重记录，保留原流水线的其他配置。
     *
     * @param projectId 流水线所属项目
     * @param expectedRevision 当前流程修订
     * @param fromRevision 已绑定的应用构建配方
     * @param toRevision 已审批的新配方或上一次迁移前的配方
     * @param actor 管理员账号
     * @return 切换后的流程配置
     */
    public UpstreamWorkflowDto migrateToolchain(String projectId,
        String expectedRevision,
        String fromRevision,
        String toRevision,
        String actor);

    /**
     * 预览触发节点未来三次计划，不保存或执行任务。
     *
     * @param draft 触发时间草稿
     * @return 按时间升序排列的 Unix 毫秒时间
     */
    List<Long> previewSchedule(UpstreamWorkflowCalendarDto draft);

    /**
     * 原子创建公开仓库项目与只读取版本的定时流水线。
     *
     * @param request 版本来源、附件规则和每小时检查的分钟数
     * @param actor 操作账号
     * @return 新建的上游项目
     */
    UpstreamProjectDto monitor(UpstreamMonitorDto request, String actor);

    /**
     * 在同一事务内校验接入配置并启用定时发布。
     *
     * @param projectId 项目标识
     * @param setup 已确认的版本、配方或发行附件和触发设置
     * @param actor 操作人
     * @return 已保存的流水线
     */
    UpstreamWorkflowDto initialize(String projectId,
        UpstreamWorkflowSetupDto setup,
        String actor);

    /**
     * 为旧版检测项目生成可编辑的发布流程草稿。
     *
     * @param projectId 项目标识
     * @return 保留检测计划且未绑定构建配方的草稿
     */
    UpstreamWorkflowDto completionTemplate(String projectId);

    /** 删除已保存的编排配置与触发入口。 */
    public void deleteConfiguration(String projectId);

    /**
     * 删除已结束的顶层运行及其子流水线记录。
     *
     * @param projectId 项目标识
     * @param runId 运行标识
     */
    void deleteRun(String projectId, String runId);
    /** 读取项目的流程配置。 */
    UpstreamWorkflowDto configuration(String projectId);

    /** 校验节点参数并保存新修订。 */
    UpstreamWorkflowDto save(String projectId,
        UpstreamWorkflowDto workflow,
        String actor);

    /** 使用与保存一致的规则预检草稿，省略调度并且不写入数据库。 */
    UpstreamWorkflowDto previewDraft(String projectId,
        UpstreamWorkflowDto workflow);

    /**
     * 项目已采用新编排时接管此次检测，按配置提交一次自动运行。
     *
     * @param projectId 项目标识
     * @param check 本次检测到的候选
     * @return 存在编排配置时返回真
     */
    boolean enqueueScheduled(String projectId, UpstreamCheckDto check);

    /**
     * 触发已到期的独立流水线周期任务。
     *
     * @param now 本轮调度时间
     */
    public void dispatchWorkspaceSchedules(long now);

    /**
     * 领取并触发到期的日历调度。
     *
     * @param now 当前 Unix 毫秒时间
     */
    public void dispatchCalendarSchedules(long now);

    /** 解析资源候选，保留下载安装包为运行时动作。 */
    UpstreamWorkflowDto.ResourcePreview previewResource(String projectId,
        UpstreamWorkflowDto.Step source);

    /** 立即检测，并运行已保存的流程。 */
    Run start(String projectId);

    /** 固定配置修订，只运行构建至校验的依赖链，同一请求重复提交返回原运行。 */
    Run startVerification(String projectId, String revision, UUID requestId);

    /** 使用已认证调用方的去重标识启动默认流程。 */
    Run startIntegration(String projectId, String event);

    /** 校验本地构建产物并将归档和套件版本固定到本次运行。 */
    Run startApplication(String projectId,
        String packageVersion,
        String expectedSha256,
        InputStream content,
        long size);

    /**
     * 处理已认证并带去重标识的外部触发。
     *
     * @param projectId 项目标识
     * @param event 外部事件去重标识
     * @return 已固定输入的运行
     */
    Run startForEvent(String projectId, String event);

    /** 运行指定触发入口。 */
    Run startEntry(String projectId,
        String entryId,
        String event,
        boolean webhook);

    /** 读取指定的运行及节点状态。 */
    Run readRun(String projectId, String runId);

    /** 查询最近运行及其固定的节点和状态。 */
    List<Run> recent(String projectId);

    /** 按数据库条件查询顶层运行。 */
    ListPage<RunSummary> history(String projectId,
        String keyword,
        String state,
        String trigger,
        String entry,
        int page,
        int pageSize);

    /** 查询满足管理端条件的跨项目运行页。 */
    MonitorPage monitored(MonitorFilter filter, int page, int size);

    /** 查询当前登录账号的待审批节点。 */
    ListPage<PendingApproval> assigned(String actor,
        String keyword,
        int page,
        int size);

    /** 记录平台轮询对已启用流水线的定时检查。 */
    boolean checkPlatformSchedule(String projectId, long scheduledAt);

    /** 按数据库条件读取所选入口的历次调度检查。 */
    ListPage<ScheduleCheck> scheduleHistory(String projectId,
        String entry,
        String keyword,
        String outcome,
        int page,
        int pageSize);

    /** 保留原触发记录并重新执行失败的调度检查。 */
    void retrySchedule(String projectId, String checkId);

    /** 请求取消整次运行及其活动子流程。 */
    Run cancel(String projectId, String runId, String actor);

    /** 从失败节点重新运行。 */
    Run retry(String projectId, String runId, String nodeId);

    /** 查询一个批量或调用节点的子运行状态。 */
    List<ChildRun> children(String projectId, String runId, String nodeId);

    /** 提交等待中的人工审批并恢复流程。 */
    Run decide(String projectId,
        String runId,
        String nodeId,
        String actor,
        ApprovalDecision decision);

    /** 尝试领取并执行一个到期的流程节点。 */
    void executeNext();

    /** 读取已分配给当前账号的具体审批。 */
    ApprovalTask approvalTask(String projectId,
        String runId,
        String nodeId,
        String actor);

    /** 由所指定的平台账号处理审批。 */
    void decideAssigned(String projectId,
        String runId,
        String nodeId,
        String actor,
        ApprovalDecision decision);
}
