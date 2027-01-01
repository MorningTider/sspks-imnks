package com.morningtider.spk.upstream.service.impl;

import com.morningtider.spk.build.dto.BuildTaskDto;
import com.morningtider.spk.build.service.BuildTaskService;
import com.morningtider.spk.common.component.ServiceException;
import com.morningtider.spk.common.vo.ListPage;
import com.morningtider.spk.platform.dto.AutomationSettings;
import com.morningtider.spk.platform.mapper.DeliveryHealthMapper;
import com.morningtider.spk.platform.service.PlatformSettingsService;
import com.morningtider.spk.upstream.component.UpstreamWorkflowCalendar;
import com.morningtider.spk.upstream.component.UpstreamWorkflowGraph;
import com.morningtider.spk.upstream.component.UpstreamWorkflowGraph.Binding;
import com.morningtider.spk.upstream.component.WorkflowRecovery;
import com.morningtider.spk.upstream.dto.UpstreamCandidateDto;
import com.morningtider.spk.upstream.dto.UpstreamCheckDto;
import com.morningtider.spk.upstream.dto.UpstreamProjectDto;
import com.morningtider.spk.upstream.dto.UpstreamWorkflowDto.Kind;
import com.morningtider.spk.upstream.dto.UpstreamWorkflowDto.ScheduleCheck;
import com.morningtider.spk.upstream.dto.UpstreamWorkflowDto.Step;
import com.morningtider.spk.upstream.dto.UpstreamWorkflowEntryDto;
import com.morningtider.spk.upstream.entity.UpstreamScheduleDo;
import com.morningtider.spk.upstream.entity.UpstreamWorkflowDo;
import com.morningtider.spk.upstream.entity.UpstreamWorkflowEntryDo;
import com.morningtider.spk.upstream.entity.UpstreamWorkflowRunDo;
import com.morningtider.spk.upstream.entity.UpstreamWorkflowScheduleDo;
import com.morningtider.spk.upstream.exception.UpstreamErrorCode;
import com.morningtider.spk.upstream.exception.UpstreamException;
import com.morningtider.spk.upstream.exception.UpstreamTransientException;
import com.morningtider.spk.upstream.mapper.UpstreamScheduleMapper;
import com.morningtider.spk.upstream.mapper.UpstreamWorkflowEntryMapper;
import com.morningtider.spk.upstream.mapper.UpstreamWorkflowMapper;
import com.morningtider.spk.upstream.mapper.UpstreamWorkflowRunMapper;
import com.morningtider.spk.upstream.mapper.UpstreamWorkflowScheduleCheckMapper;
import com.morningtider.spk.upstream.mapper.UpstreamWorkflowScheduleCheckMapper.Pending;
import com.morningtider.spk.upstream.mapper.UpstreamWorkflowScheduleCheckMapper.RetrySource;
import com.morningtider.spk.upstream.mapper.UpstreamWorkflowScheduleMapper;
import com.morningtider.spk.upstream.scheduling.ProjectChecks;
import com.morningtider.spk.upstream.service.UpstreamProjectService;
import com.morningtider.spk.upstream.service.impl.WorkflowQueueing.EnqueuedRun;
import com.morningtider.spk.upstream.service.impl.WorkflowSnapshots.SourceSnapshot;
import jakarta.annotation.Resource;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * 入口调度、检查去重与补试。事务边界由编排服务统一管理。
 */
@Slf4j
@Component
class WorkflowScheduling {

    @Resource
    private DeliveryHealthMapper delivery;

    @Resource
    private UpstreamWorkflowMapper workflows;

    @Resource
    private PlatformSettingsService settingsService;

    @Resource
    private UpstreamWorkflowEntryMapper entries;

    @Resource
    private UpstreamWorkflowScheduleMapper calendars;

    @Resource
    private UpstreamScheduleMapper intervals;

    @Resource
    private UpstreamWorkflowRunMapper runs;

    @Resource
    private UpstreamWorkflowScheduleCheckMapper scheduleChecks;

    @Resource
    private UpstreamProjectService projects;

    @Resource
    private BuildTaskService builds;

    @Resource
    private TransactionTemplate transactions;

    @Resource
    private WorkflowDefinitions flowDefinitions;

    @Resource
    private WorkflowControls flowControls;

    @Resource
    private WorkflowQueueing flowQueueing;

    @Resource
    private WorkflowStateStore flowStateStore;

    @Resource
    private WorkflowSnapshots flowSnapshots;

    boolean enqueueScheduled(String projectId, UpstreamCheckDto check) {
        UpstreamWorkflowDo workflow = workflows.selectById(projectId);
        if (workflow == null) {
            return false;
        }
        if (workflow.isScheduled() && check.candidate().commitSha() != null) {
            if (UpstreamCandidateDto.WORKSPACE.equals(check.candidate().source())) {
                String scheduledId = flowSnapshots.runId(projectId,
                    "schedule:" + check.checkedAt());
                flowQueueing.enqueue(workflow,
                    check,
                    scheduledId,
                    null,
                    "CRON");
            } else {
                // 调用方已经完成版本查询。与日历入口共用判定和记账，避免再访问上游。
                String id = UUID.randomUUID().toString();
                long now = System.currentTimeMillis();
                if (scheduleChecks.begin(id, projectId, "", null, now, now) == 1) {
                    finishScheduleCheck(id, projectId, null, now, check, null);
                }
            }
        }
        return true;
    }

    boolean checkPlatformSchedule(String projectId, long scheduledAt) {
        UpstreamWorkflowDo workflow = workflows.selectById(projectId);
        if (workflow == null || !workflow.isScheduled()) return false;
        String id = scheduleCheckId(projectId, null, scheduledAt);
        checkSchedule(transactions.execute(status ->
                claimCheck(id, projectId, null, scheduledAt)));
        return true;
    }

    void dispatchWorkspaceSchedules(long now) {
        for (String projectId : workflows.dueWorkspaceSchedules(now)) {
            if (workflows.claimWorkspaceSchedule(projectId, now) == 1) {
                String id = scheduleCheckId(projectId, null, now);
                if (beginScheduleCheck(id, projectId, null, now)) {
                    finishScheduleCheck(id,
                        projectId,
                        null,
                        now,
                        flowQueueing.workspaceCheck(now),
                        null);
                }
            }
        }
    }

    void dispatchCalendarSchedules(long now) {
        recoverInterrupted(now);
        ProjectChecks batch = new ProjectChecks();
        dispatchEntries(now, batch);
        for (UpstreamWorkflowScheduleDo schedule : calendars.due(now)) {
            String projectId = schedule.getProjectId();
            batch.add(projectId, () -> {
                long scheduledAt = schedule.getNextCheckAt();
                String id = scheduleCheckId(projectId, null, scheduledAt);
                try {
                    long next = UpstreamWorkflowCalendar.advance(flowDefinitions.calendarRule(schedule),
                        scheduledAt,
                        now);
                    checkSchedule(transactions.execute(status ->
                            calendars.advance(schedule, next) == 1
                                ? claimCheck(id, projectId, null, scheduledAt)
                                : null));
                } catch (RuntimeException failure) {
                    log.warn("项目 {} 日历调度失败（{}）",
                        projectId,
                        failure.getClass().getSimpleName());
                }
            });
        }
        for (Pending pending : scheduleChecks.due(now)) {
            batch.add(pending.projectId(), () -> {
                try {
                    retrySchedule(pending.projectId(),
                        pending.checkId(),
                        pending);
                } catch (RuntimeException failure) {
                    log.warn("项目 {} 自动补查失败（{}）",
                        pending.projectId(),
                        failure.getClass().getSimpleName());
                }
            });
        }
        batch.run();
    }

    private void recoverInterrupted(long now) {
        long cutoff = scheduleCutoff();
        for (Pending item : scheduleChecks.interrupted(cutoff)) {
            transactions.executeWithoutResult(status -> {
                if (scheduleChecks.finish(item.checkId(),
                        "FAILED",
                        "版本查询中断，未提交运行。",
                        null,
                        null) == 1 &&
                    item.attempt() <=
                        settingsService.automation().scheduleRetries()) {
                    scheduleChecks.defer(item.checkId(),
                        now,
                        item.attempt(),
                        item.revision());
                }
            });
        }
    }

    private void dispatchEntries(long now, ProjectChecks batch) {
        for (UpstreamWorkflowEntryDo row : entries.due(now)) {
            String projectId = row.getProjectId();
            batch.add(projectId, () -> {
                try {
                    UpstreamWorkflowEntryDto entry = flowDefinitions.entryView(row);
                    long scheduledAt = row.getNextAt();
                    long next = UpstreamWorkflowCalendar.advance(entry.calendar(),
                        scheduledAt,
                        now);
                    String id = scheduleCheckId(projectId, entry, scheduledAt);
                    checkSchedule(transactions.execute(status ->
                            entries.advance(row, next, now) == 1
                                ? claimCheck(id, projectId, entry, scheduledAt)
                                : null));
                } catch (RuntimeException failure) {
                    log.warn("项目 {} 触发节点 {} 调度失败（{}）",
                        projectId,
                        row.getId(),
                        failure.getClass().getSimpleName());
                }
            });
        }
    }

    private String scheduleCheckId(String projectId,
        UpstreamWorkflowEntryDto entry,
        long scheduledAt) {
        return flowSnapshots.runId(projectId,
            "schedule-check:" +
                (entry == null ? "" : entry.id()) +
                ":" +
                scheduledAt);
    }

    private boolean beginScheduleCheck(String id,
        String projectId,
        UpstreamWorkflowEntryDto entry,
        long scheduledAt) {
        boolean started =
            scheduleChecks.begin(id,
                projectId,
                entry == null ? "" : entry.id(),
                entry == null ? null : entry.name(),
                scheduledAt,
                System.currentTimeMillis()) == 1;
        if (started) {
            scheduleChecks.supersede(projectId,
                entry == null ? "" : entry.id(),
                scheduledAt);
        }
        return started;
    }

    /** 在领取事务中固定检查输入，网络请求完成后只允许相同的配置入队。 */
    private record CheckPlan(String id,
        String projectId,
        UpstreamWorkflowEntryDto entry,
        long scheduledAt,
        boolean workspace,
        String revision,
        int attempt) {}

    private CheckPlan claimCheck(String id,
        String projectId,
        UpstreamWorkflowEntryDto entry,
        long scheduledAt) {
        if (!beginScheduleCheck(id, projectId, entry, scheduledAt)) return null;
        return prepareCheck(id,
            projectId,
            entry == null ? "" : entry.id(),
            scheduledAt,
            null);
    }

    private CheckPlan prepareCheck(String id,
        String projectId,
        String entryId,
        long scheduledAt,
        Pending pending) {
        UpstreamWorkflowDo workflow = workflows.selectById(projectId);
        UpstreamWorkflowEntryDo row = entryId.isEmpty()
            ? null
            : entries.read(projectId, entryId);
        UpstreamWorkflowEntryDto entry =
            row == null ? null : flowDefinitions.entryView(row);
        if (workflow == null ||
            (entryId.isEmpty()
                ? !workflow.isScheduled()
                : entry == null ||
                  !entry.enabled() ||
                  entry.mode() != UpstreamWorkflowEntryDto.Mode.CRON)) {
            scheduleChecks.finish(id,
                "SKIPPED",
                "触发入口已停用或移除。",
                null,
                null);
            return null;
        }
        UpstreamProjectDto project = flowSnapshots.project(projectId);
        String revision = scheduleRevision(workflow, project, row);
        if (pending != null &&
            (pending.attempt() >
                settingsService.automation().scheduleRetries() ||
                !pending.revision().equals(revision))) {
            scheduleChecks.finish(id,
                "SKIPPED",
                "补查策略或流水线配置已变更，等待下一次定时检查。",
                null,
                null);
            return null;
        }
        scheduleChecks.track(id,
            revision,
            pending == null ? 0 : pending.attempt());
        return new CheckPlan(id,
            projectId,
            entry,
            scheduledAt,
            UpstreamCandidateDto.WORKSPACE.equals(project.source()),
            revision,
            pending == null ? 0 : pending.attempt());
    }

    private String scheduleRevision(UpstreamWorkflowDo workflow,
        UpstreamProjectDto project,
        UpstreamWorkflowEntryDo rule) {
        String projectId = project.id();
        UpstreamWorkflowScheduleDo calendar =
            rule == null ? calendars.selectById(projectId) : null;
        String period = calendar == null ? "" : calendar.getRuleJson();
        if (rule == null && calendar == null) {
            UpstreamScheduleDo interval = intervals.selectById(projectId);
            if (interval != null) period = Integer.toString(interval.getIntervalMinutes());
        }
        // 默认策略保留升级前的检查标识，已有补查不会因升级而失效。
        String config = flowSnapshots.write(List.of(workflow.getRevision(),
                project,
                period,
                rule == null ? "" : rule.getRuleJson()));
        return flowSnapshots.runId(projectId,
            workflows.tagOnly(projectId) ? "tag-only:" + config : config);
    }

    private void checkSchedule(CheckPlan plan) {
        if (plan == null) return;
        boolean checking = true;
        try {
            UpstreamCheckDto check = plan.workspace()
                ? flowQueueing.workspaceCheck(plan.scheduledAt())
                : GithubRequests.scheduled(() ->
                      projects.check(plan.projectId(),
                          () ->
                              scheduleChecks.checking(plan.id()) &&
                              ((plan.entry() != null &&
                                  !Boolean.TRUE.equals(plan.entry().newVersionOnly())) ||
                                  !scheduleChecks.superseded(plan.id()))));
            checking = false;
            transactions.executeWithoutResult(status -> {
                if (scheduleChecks.checking(plan.id())) {
                    finishScheduleCheck(plan.id(),
                        plan.projectId(),
                        plan.entry(),
                        plan.scheduledAt(),
                        check,
                        plan.revision());
                }
            });
        } catch (RuntimeException failure) {
            recordFailure(plan.id(),
                plan.revision(),
                checking,
                plan.scheduledAt(),
                plan.attempt(),
                failure);
            throw failure;
        }
    }

    private void recordFailure(String id,
        String revision,
        boolean checking,
        long scheduledAt,
        int attempt,
        RuntimeException failure) {
        String reason =
            failure instanceof ServiceException expected
                ? expected.getMessage()
                : "请查看平台日志。";
        if (failure instanceof UpstreamException upstream &&
            upstream.getPhase() != null) {
            reason = upstream.getPhase() + " · " + reason;
        }
        String detail =
            (checking ? "版本检查失败 · " : "提交运行失败 · ") + reason;
        if (!checking ||
            revision == null ||
            !(failure instanceof UpstreamTransientException temporary)) {
            scheduleChecks.finish(id, "FAILED", detail, null, null);
            return;
        }
        AutomationSettings policy = settingsService.automation();
        if (attempt >= policy.scheduleRetries()) {
            scheduleChecks.finish(id,
                "FAILED",
                detail +
                    (attempt == 0
                        ? "（自动补查已关闭）"
                        : "（已达到补查上限）"),
                null,
                null);
            return;
        }
        long delay =
            Math.max(60,
                Duration.ofMinutes(policy.retryMinutes()).toSeconds()) << attempt;
        long jitter = Math.floorMod(id.hashCode(),
            Math.min(30000, delay * 100));
        long due = Math.max(Math.max(System.currentTimeMillis(), scheduledAt) +
                delay * 1000 +
                jitter,
            temporary.getRetryAfter() == null
                ? 0
                : temporary.getRetryAfter().toEpochMilli());
        transactions.executeWithoutResult(status -> {
            if (scheduleChecks.finish(id, "FAILED", detail, null, null) == 1) {
                scheduleChecks.defer(id, due, attempt + 1, revision);
            }
        });
    }

    private void finishScheduleCheck(String id,
        String projectId,
        UpstreamWorkflowEntryDto entry,
        long scheduledAt,
        UpstreamCheckDto check,
        String revision) {
        UpstreamWorkflowDo workflow = workflows.selectById(projectId);
        String ref = check.candidate().ref();
        if (workflow == null || (entry == null && !workflow.isScheduled())) {
            scheduleChecks.finish(id,
                "SKIPPED",
                "触发检查期间流水线已停用。",
                ref,
                null);
            return;
        }
        UpstreamWorkflowEntryDo current =
            entry == null ? null : entries.read(projectId, entry.id());
        if (entry != null && current == null) {
            scheduleChecks.finish(id,
                "SKIPPED",
                "触发检查期间该入口已移除。",
                ref,
                null);
            return;
        }
        if (revision != null &&
            !revision.equals(scheduleRevision(workflow,
                    flowSnapshots.project(projectId),
                    current))) {
            scheduleChecks.finish(id,
                "SKIPPED",
                "检查期间项目、流水线或触发配置已变更，等待下一次定时检查。",
                ref,
                null);
            return;
        }
        if ("SUPERSEDED".equals(check.change()) ||
            ((entry == null || Boolean.TRUE.equals(entry.newVersionOnly())) &&
                !UpstreamCandidateDto.WORKSPACE.equals(check.candidate().source()) &&
                scheduleChecks.superseded(id))) {
            scheduleChecks.finish(id,
                "SKIPPED",
                "同一入口已有更新的定时检查，忽略旧结果。",
                ref,
                null);
            return;
        }
        if (flowQueueing.withdrawn(projectId)) {
            scheduleChecks.finish(id,
                "SKIPPED",
                "上游已回退或暂无可用版本，保留原发布并等待后续检查。",
                ref,
                null);
            return;
        }
        if (check.candidate().commitSha() == null) {
            scheduleChecks.finish(id,
                "SKIPPED",
                "没有找到可构建的上游版本。",
                ref,
                null);
            return;
        }
        String execution = executionId(workflow,
            entry,
            scheduledAt,
            UpstreamCandidateDto.WORKSPACE.equals(check.candidate().source()));
        EnqueuedRun queued = flowQueueing.enqueueRun(workflow,
            check,
            execution,
            entry,
            "CRON");
        boolean started = queued.created();
        UpstreamWorkflowRunDo run = queued.run();
        String detail;
        if (started) {
            detail = "已加入运行队列。";
        } else if (runs.cancellation(run.getId()) != null) {
            detail = "原运行已请求取消，不自动补试。";
        } else if ("FAILED".equals(run.getState())) {
            if (delivery.held(projectId)) {
                detail = "上游候选等待复核，不自动补试原运行。";
            } else if (execution != null ||
                !workflow.getRevision().equals(run.getRevision())) {
                detail = "原运行已失败，执行批次或流程修订不同，不自动补试。";
            } else {
                String reason = retryFailedSchedule(run, check, entry);
                started = reason == null;
                detail = started ? "已从失败节点补试，沿用固定输入。" : reason;
            }
        } else {
            String scope = queued.tagSkipped()
                ? "仅跟踪新标签。该标签"
                : "该版本";
            detail =
                scope +
                ("SUCCEEDED".equals(run.getState())
                    ? "已有成功记录，跳过本次构建。"
                    : "已有排队、运行或等待中的任务，跳过本次构建。");
        }
        if (scheduleChecks.finish(id,
                started ? "STARTED" : "SKIPPED",
                detail,
                ref,
                run.getId()) != 1) {
            throw new UpstreamException(UpstreamErrorCode.WORKFLOW_RETRY_STATE);
        }
    }

    String executionId(UpstreamWorkflowDo workflow,
        UpstreamWorkflowEntryDto entry,
        long scheduledAt,
        boolean workspace) {
        String projectId = workflow.getProjectId();
        if (entry == null) {
            return workspace
                ? flowSnapshots.runId(projectId, "schedule:" + scheduledAt)
                : null;
        }
        if (Boolean.TRUE.equals(entry.newVersionOnly()) &&
            (!workspace || flowQueueing.followsResource(workflow, entry))) return null;
        return flowSnapshots.runId(projectId,
            "cron:" + entry.id() + ":" + scheduledAt);
    }

    private String retryFailedSchedule(UpstreamWorkflowRunDo run,
        UpstreamCheckDto check,
        UpstreamWorkflowEntryDto entry) {
        SourceSnapshot source = flowSnapshots.source(run);
        if (source.entry() == null ||
            !("MANUAL".equals(source.entry().trigger()) ||
                "CRON".equals(source.entry().trigger())) ||
            source.parentRunId() != null ||
            (source.parameters() != null && !source.parameters().isEmpty())) {
            return "原运行的触发方式或额外输入不允许自动补试。";
        }
        if (!Objects.equals(source.entry().id(),
                entry == null ? null : entry.id()) ||
            !Objects.equals(source.entry().roots(),
                entry == null ? List.of() : entry.roots()) ||
            !Objects.equals(source.repository(), check.repository()) ||
            !Objects.equals(source.credentialId(), check.credentialId()) ||
            !Objects.equals(source.candidate(),
                WorkflowQueueing.pin(check.candidate()))) {
            return "入口、仓库、凭证或固定版本与原运行不一致，不自动补试。";
        }
        if ("VERSION_DECREASED".equals(check.change()) ||
            "BRANCH_REWRITTEN".equals(check.change()) ||
            runs.hasNewerRun(run)) {
            return "上游版本回退、分支改写或已有更新运行，不自动补试旧版本。";
        }
        List<Binding> graph = UpstreamWorkflowGraph.resolve(flowSnapshots.readSteps(run.getStepsJson()));
        Map<String, Slot> nodes = flowStateStore.nodes(run, graph);
        List<Binding> failed = graph
            .stream()
            .filter(b -> "FAILED".equals(nodes.get(b.step().id()).state()))
            .toList();
        if (failed.size() != 1) return "多个节点失败或缺少失败快照，请检查运行记录。";
        Step step = failed.getFirst().step();
        Slot previous = nodes.get(step.id());
        if (previous.attempts() < 1 ||
            previous.buildId() == null ||
            !Set.of(Kind.BUILD_SPK,
                Kind.BUILD_APPLICATION,
                Kind.SCRIPT,
                Kind.PACKAGE_SPK).contains(step.kind()) ||
            graph
                .stream()
                .anyMatch(b ->
                        b.ancestors().contains(step.id()) &&
                        nodes.get(b.step().id()).attempts() > 0)) {
            return "上次失败不适合自动补试，请查看失败节点。";
        }
        BuildTaskDto task = builds.progress(previous.buildId()).task();
        boolean unstarted = builds.unstartedPreparation(task);
        // 一次定时首跑不算补试。手动首跑和节点内部的重试均不占用调度额度。
        int recoveries = scheduleChecks.recoveries(run.getId(),
            "CRON".equals(source.entry().trigger()),
            run.getCreatedAt());
        String reason = WorkflowRecovery.skipReason(task,
            unstarted,
            recoveries,
            previous.completedAt(),
            System.currentTimeMillis(),
            settingsService.automation());
        if (reason != null) return reason;
        flowControls.retry(run.getProjectId(), run.getId(), step.id());
        return null;
    }

    ListPage<ScheduleCheck> scheduleHistory(String projectId,
        String entry,
        String keyword,
        String outcome,
        int page,
        int pageSize) {
        long cutoff = scheduleCutoff();
        return ListPage.read(page,
            pageSize,
            scheduleChecks.count(projectId, entry, keyword, outcome, cutoff),
            (offset, limit) ->
                scheduleChecks.page(projectId,
                    entry,
                    keyword,
                    outcome,
                    cutoff,
                    offset,
                    limit));
    }

    private long scheduleCutoff() {
        return System.currentTimeMillis() - Duration.ofMinutes(10).toMillis();
    }

    void retrySchedule(String projectId, String checkId) {
        retrySchedule(projectId, checkId, null);
    }

    private void retrySchedule(String projectId,
        String checkId,
        Pending pending) {
        checkSchedule(transactions.execute(status -> {
                RetrySource source = scheduleChecks.retrySource(projectId,
                    checkId,
                    scheduleCutoff());
                if (source == null) throw new UpstreamException(UpstreamErrorCode.WORKFLOW_SCHEDULE_RETRY_CONFLICT);
                int removed = scheduleChecks.removePending(checkId);
                if (pending != null && removed == 0) return null;
                // 被人工补查接替的超时查询不能继续告警，也不能在迟到时再次入队。
                scheduleChecks.finish(checkId,
                    "FAILED",
                    "检查中断，未记录结果。",
                    null,
                    null);
                String id = UUID.randomUUID().toString();
                scheduleChecks.begin(id,
                    projectId,
                    source.entryId(),
                    source.entryName(),
                    source.scheduledAt(),
                    System.currentTimeMillis());
                if (scheduleChecks.attachRetry(id, checkId) != 1) {
                    throw new UpstreamException(UpstreamErrorCode.WORKFLOW_SCHEDULE_RETRY_CONFLICT);
                }
                return prepareCheck(id,
                    projectId,
                    source.entryId(),
                    source.scheduledAt(),
                    pending);
            }));
    }
}
