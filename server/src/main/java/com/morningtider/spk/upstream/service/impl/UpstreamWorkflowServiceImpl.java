package com.morningtider.spk.upstream.service.impl;

import com.morningtider.spk.common.vo.ListPage;
import com.morningtider.spk.upstream.component.UpstreamWorkflowCalendar;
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
import com.morningtider.spk.upstream.dto.UpstreamWorkflowDto.ResourcePreview;
import com.morningtider.spk.upstream.dto.UpstreamWorkflowDto.Run;
import com.morningtider.spk.upstream.dto.UpstreamWorkflowDto.RunSummary;
import com.morningtider.spk.upstream.dto.UpstreamWorkflowDto.ScheduleCheck;
import com.morningtider.spk.upstream.dto.UpstreamWorkflowDto.Step;
import com.morningtider.spk.upstream.dto.UpstreamWorkflowSetupDto;
import com.morningtider.spk.upstream.mapper.UpstreamWorkflowRunMapper.MonitorFilter;
import com.morningtider.spk.upstream.service.UpstreamWorkflowService;
import jakarta.annotation.Resource;
import java.io.InputStream;
import java.util.List;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 维持既有工作流接口与事务边界，各组件按职责处理运行和查询。
 */
@Service
public class UpstreamWorkflowServiceImpl implements UpstreamWorkflowService {

    @Resource
    private WorkflowAdaptation adaptation;

    @Override
    @Transactional(readOnly = true)
    public List<AdaptationScope> adaptationCoverage(String projectId,
        UpstreamWorkflowDto draft) {
        return adaptation.coverage(projectId, draft.steps());
    }

    @Resource
    private WorkflowDefinitions flowDefinitions;

    @Resource
    private WorkflowToolchainMigration toolchainMigration;

    @Override
    @Transactional
    public UpstreamWorkflowDto migrateToolchain(String projectId,
        String expectedRevision,
        String fromRevision,
        String toRevision,
        String actor) {
        toolchainMigration.replace(projectId,
            expectedRevision,
            fromRevision,
            toRevision,
            actor);
        return flowDefinitions.configuration(projectId);
    }

    @Resource
    private WorkflowScheduling flowScheduler;

    @Resource
    private WorkflowLaunch flowLaunch;

    @Resource
    private WorkflowQueries flowQueries;

    @Resource
    private WorkflowControls flowControls;

    @Resource
    private WorkflowReviews flowReviews;

    @Resource
    private WorkflowExecution flowEngine;

    @Resource
    private WorkflowResources flowResources;

    @Override
    @Transactional
    public UpstreamProjectDto monitor(UpstreamMonitorDto request,
        String actor) {
        return flowDefinitions.monitor(request, actor);
    }

    @Override
    @Transactional
    public UpstreamWorkflowDto initialize(String projectId,
        UpstreamWorkflowSetupDto setup,
        String actor) {
        return flowDefinitions.initialize(projectId, setup, actor);
    }

    @Override
    public List<Long> previewSchedule(UpstreamWorkflowCalendarDto draft) {
        UpstreamWorkflowCalendarDto rule = UpstreamWorkflowCalendar.compile(draft);
        long now = System.currentTimeMillis();
        long anchor = draft.nextCheckAt() == null ? now : draft.nextCheckAt();
        long first = UpstreamWorkflowCalendar.advance(rule, anchor, now);
        long second = UpstreamWorkflowCalendar.next(rule, first);
        return List.of(first,
            second,
            UpstreamWorkflowCalendar.next(rule, second));
    }

    @Override
    public UpstreamWorkflowDto configuration(String projectId) {
        return flowDefinitions.configuration(projectId);
    }

    @Override
    @Transactional(readOnly = true)
    public UpstreamWorkflowDto completionTemplate(String projectId) {
        return flowDefinitions.completionTemplate(projectId);
    }

    @Override
    @Transactional
    public void deleteConfiguration(String projectId) {
        flowDefinitions.deleteConfiguration(projectId);
    }

    @Override
    @Transactional
    public UpstreamWorkflowDto save(String projectId,
        UpstreamWorkflowDto draft,
        String actor) {
        return flowDefinitions.save(projectId, draft, actor);
    }

    @Override
    public UpstreamWorkflowDto previewDraft(String projectId,
        UpstreamWorkflowDto draft) {
        return flowDefinitions.previewDraft(projectId, draft);
    }

    @Override
    @Transactional
    public boolean enqueueScheduled(String projectId, UpstreamCheckDto check) {
        return flowScheduler.enqueueScheduled(projectId, check);
    }

    @Override
    public boolean checkPlatformSchedule(String projectId, long scheduledAt) {
        return flowScheduler.checkPlatformSchedule(projectId, scheduledAt);
    }

    @Override
    @Transactional
    public void dispatchWorkspaceSchedules(long now) {
        flowScheduler.dispatchWorkspaceSchedules(now);
    }

    @Override
    public void dispatchCalendarSchedules(long now) {
        flowScheduler.dispatchCalendarSchedules(now);
    }

    @Override
    @Transactional(readOnly = true)
    public ListPage<ScheduleCheck> scheduleHistory(String projectId,
        String entry,
        String keyword,
        String outcome,
        int page,
        int pageSize) {
        return flowScheduler.scheduleHistory(projectId,
            entry,
            keyword,
            outcome,
            page,
            pageSize);
    }

    @Override
    public void retrySchedule(String projectId, String checkId) {
        flowScheduler.retrySchedule(projectId, checkId);
    }

    @Override
    public Run start(String projectId) {
        return flowLaunch.start(projectId);
    }

    @Override
    public Run startVerification(String projectId,
        String revision,
        UUID requestId) {
        return flowLaunch.startVerification(projectId, revision, requestId);
    }

    @Override
    public Run startIntegration(String projectId, String event) {
        return flowLaunch.startIntegration(projectId, event);
    }

    @Override
    public Run startApplication(String projectId,
        String packageVersion,
        String expectedSha256,
        InputStream content,
        long size) {
        return flowLaunch.startApplication(projectId,
            packageVersion,
            expectedSha256,
            content,
            size);
    }

    @Override
    public Run startForEvent(String projectId, String event) {
        return flowLaunch.startForEvent(projectId, event);
    }

    @Override
    public Run startEntry(String projectId,
        String entryId,
        String event,
        boolean webhook) {
        return flowLaunch.startEntry(projectId, entryId, event, webhook);
    }

    @Override
    public Run readRun(String projectId, String runId) {
        return flowQueries.readRun(projectId, runId);
    }

    @Override
    public List<Run> recent(String projectId) {
        return flowQueries.recent(projectId);
    }

    @Override
    @Transactional(readOnly = true)
    public ListPage<RunSummary> history(String projectId,
        String keyword,
        String state,
        String trigger,
        String entry,
        int page,
        int pageSize) {
        return flowQueries.history(projectId,
            keyword,
            state,
            trigger,
            entry,
            page,
            pageSize);
    }

    @Override
    @Transactional(readOnly = true)
    public MonitorPage monitored(MonitorFilter filter, int page, int size) {
        return flowQueries.monitored(filter, page, size);
    }

    @Override
    @Transactional(readOnly = true)
    public ListPage<PendingApproval> assigned(String actor,
        String keyword,
        int page,
        int size) {
        return flowQueries.assigned(actor, keyword, page, size);
    }

    @Override
    @Transactional
    public void deleteRun(String projectId, String runId) {
        flowQueries.deleteRun(projectId, runId);
    }

    @Override
    @Transactional
    public Run cancel(String projectId, String runId, String actor) {
        return flowControls.cancel(projectId, runId, actor);
    }

    @Override
    @Transactional
    public Run retry(String projectId, String runId, String nodeId) {
        return flowControls.retry(projectId, runId, nodeId);
    }

    @Override
    public List<ChildRun> children(String projectId,
        String runId,
        String nodeId) {
        return flowQueries.children(projectId, runId, nodeId);
    }

    @Override
    @Transactional
    public Run decide(String projectId,
        String runId,
        String nodeId,
        String actor,
        ApprovalDecision decision) {
        return flowReviews.decide(projectId, runId, nodeId, actor, decision);
    }

    @Override
    public ApprovalTask approvalTask(String projectId,
        String runId,
        String nodeId,
        String actor) {
        return flowReviews.approvalTask(projectId, runId, nodeId, actor);
    }

    @Override
    @Transactional
    public void decideAssigned(String projectId,
        String runId,
        String nodeId,
        String actor,
        ApprovalDecision decision) {
        flowReviews.decideAssigned(projectId, runId, nodeId, actor, decision);
    }

    @Override
    public void executeNext() {
        flowEngine.executeNext();
    }

    @Override
    public ResourcePreview previewResource(String projectId, Step step) {
        return flowResources.previewResource(projectId, step);
    }
}
