package com.morningtider.spk.upstream.service.impl;

import com.fasterxml.jackson.core.type.TypeReference;
import com.morningtider.spk.common.vo.ListPage;
import com.morningtider.spk.platform.service.PlatformEventService;
import com.morningtider.spk.upstream.component.UpstreamWorkflowGraph;
import com.morningtider.spk.upstream.component.UpstreamWorkflowGraph.Binding;
import com.morningtider.spk.upstream.component.WorkflowRunReport;
import com.morningtider.spk.upstream.component.WorkflowStagedFiles;
import com.morningtider.spk.upstream.dto.UpstreamCandidateDto;
import com.morningtider.spk.upstream.dto.UpstreamWorkflowDto.ChildRun;
import com.morningtider.spk.upstream.dto.UpstreamWorkflowDto.Kind;
import com.morningtider.spk.upstream.dto.UpstreamWorkflowDto.MonitorGroup;
import com.morningtider.spk.upstream.dto.UpstreamWorkflowDto.MonitorPage;
import com.morningtider.spk.upstream.dto.UpstreamWorkflowDto.MonitoredRun;
import com.morningtider.spk.upstream.dto.UpstreamWorkflowDto.NodeRun;
import com.morningtider.spk.upstream.dto.UpstreamWorkflowDto.PendingApproval;
import com.morningtider.spk.upstream.dto.UpstreamWorkflowDto.Run;
import com.morningtider.spk.upstream.dto.UpstreamWorkflowDto.RunSummary;
import com.morningtider.spk.upstream.dto.UpstreamWorkflowDto.RunTiming;
import com.morningtider.spk.upstream.dto.UpstreamWorkflowDto.Step;
import com.morningtider.spk.upstream.entity.UpstreamWorkflowRunDo;
import com.morningtider.spk.upstream.exception.UpstreamErrorCode;
import com.morningtider.spk.upstream.exception.UpstreamException;
import com.morningtider.spk.upstream.mapper.UpstreamWorkflowRunMapper;
import com.morningtider.spk.upstream.mapper.UpstreamWorkflowRunMapper.MonitorFilter;
import com.morningtider.spk.upstream.service.impl.WorkflowSnapshots.EntrySnapshot;
import com.morningtider.spk.upstream.service.impl.WorkflowSnapshots.SourceSnapshot;
import jakarta.annotation.Resource;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.stream.Collectors;
import org.springframework.stereotype.Component;

/**
 * 运行历史、审批列表与追溯查询。事务边界由编排服务统一管理。
 */
@Component
class WorkflowQueries {

    @Resource
    private PlatformEventService platformEvents;

    @Resource
    private WorkflowStagedFiles stagedFiles;

    @Resource
    private WorkflowRunReport report;

    @Resource
    private UpstreamWorkflowRunMapper runs;

    @Resource
    private WorkflowStateStore flowStateStore;

    @Resource
    private WorkflowSnapshots flowSnapshots;

    Run readRun(String projectId, String runId) {
        UpstreamWorkflowRunDo run = runs.selectById(runId);
        if (run == null || !projectId.equals(run.getProjectId())) {
            throw new UpstreamException(UpstreamErrorCode.WORKFLOW_RUN_NOT_FOUND);
        }
        return toRun(run);
    }

    List<Run> recent(String projectId) {
        return runs.recent(projectId).stream().map(this::toRun).toList();
    }

    ListPage<RunSummary> history(String projectId,
        String keyword,
        String state,
        String trigger,
        String entry,
        int page,
        int pageSize) {
        return ListPage.read(page,
            pageSize,
            runs.countHistory(projectId, keyword, state, trigger, entry),
            (offset, limit) ->
                runs
                    .history(projectId,
                        keyword,
                        state,
                        trigger,
                        entry,
                        offset,
                        limit)
                    .stream()
                    .map(this::summary)
                    .toList());
    }

    MonitorPage monitored(MonitorFilter filter, int page, int size) {
        List<MonitorGroup> metrics = runs.monitorGroups(filter);
        ListPage<MonitoredRun> list = ListPage.read(page,
            size,
            metrics.stream().mapToLong(MonitorGroup::amount).sum(),
            (offset, limit) -> {
                List<UpstreamWorkflowRunDo> rows = runs.monitored(filter,
                    offset,
                    limit);
                if (rows.isEmpty()) return List.of();
                List<String> ids = rows
                    .stream()
                    .map(UpstreamWorkflowRunDo::getId)
                    .toList();
                Map<String, List<PendingApproval>> approvals = runs
                    .pendingForRuns(ids)
                    .stream()
                    .collect(Collectors.groupingBy(PendingApproval::runId));
                return rows
                    .stream()
                    .map(run ->
                        new MonitoredRun(run.getProjectId(),
                            run.getProjectName(),
                            summary(run),
                            approvals.getOrDefault(run.getId(), List.of())))
                    .toList();
            });
        return new MonitorPage(list.items(),
            list.total(),
            list.page(),
            list.pageSize(),
            metrics,
            runs.monitorCache(filter));
    }

    ListPage<PendingApproval> assigned(String actor,
        String keyword,
        int page,
        int size) {
        return ListPage.read(page,
            size,
            runs.countAssigned(actor, keyword),
            (offset, limit) -> runs.assigned(actor, keyword, offset, limit));
    }

    private record PreviousSource(String revision,
        UpstreamCandidateDto candidate,
        Map<String, String> resourceInputs) {}

    /** 比较同一入口最近保留的运行快照，避免被中间的定时空检查覆盖。 */
    private String triggerReason(UpstreamWorkflowRunDo run,
        SourceSnapshot source,
        PreviousSource previous) {
        if (source.entry() == null || !"CRON".equals(source.entry().trigger())) return null;
        UpstreamCandidateDto current = source.candidate();
        if (source.entry().resourceInputs() != null &&
            previous != null &&
            !Objects.equals(source.entry().resourceInputs(),
                previous.resourceInputs())) {
            return "跟随资源修订变化";
        }
        if (UpstreamCandidateDto.WORKSPACE.equals(current.source())) return "周期运行";
        if (previous == null) return "首次记录";
        UpstreamCandidateDto prior = previous.candidate();
        if (!Objects.equals(current.source(), prior.source())) return "版本来源变化";
        if (!Objects.equals(current.ref(), prior.ref())) return "BRANCH".equals(current.source())
            ? "分支变化"
            : "发现新版本";
        if (!Objects.equals(current.commitSha(), prior.commitSha())) return "BRANCH".equals(current.source())
            ? "分支有新提交"
            : "同版本源码变化";
        if (!Objects.equals(current.assets(), prior.assets())) return "同版本附件变化";
        if (!Objects.equals(run.getRevision(), previous.revision())) return "流水线修订变化";
        return "与上次输入相同";
    }

    private RunSummary summary(UpstreamWorkflowRunDo run) {
        SourceSnapshot snapshot = flowSnapshots.source(run);
        EntrySnapshot entry = snapshot.entry();
        RunTiming timing = report.timing(run);
        PreviousSource previous =
            run.getPreviousSource() == null
                ? null
                : flowSnapshots.read(run.getPreviousSource(),
                      new TypeReference<PreviousSource>() {});
        String commit = UpstreamCandidateDto.WORKSPACE.equals(snapshot.candidate().source())
            ? null
            : snapshot.candidate().commitSha();
        return new RunSummary(run.getId(),
            run.getRevision(),
            snapshot.candidate().ref(),
            report.status(run),
            run.getArtifactId(),
            run.getBuildId(),
            report.message(run.getMessage(), null, null),
            run.getCreatedAt(),
            timing.completedAt(),
            entry == null ? null : entry.name(),
            entry == null ? null : entry.trigger(),
            triggerReason(run, snapshot, previous),
            commit,
            previous == null || commit == null
                ? null
                : previous.candidate().commitSha(),
            run.getSpkVersion(),
            timing,
            report.outcome(run));
    }

    void deleteRun(String projectId, String runId) {
        UpstreamWorkflowRunDo run = runs.selectById(runId);
        if (run == null || !projectId.equals(run.getProjectId())) {
            throw new UpstreamException(UpstreamErrorCode.WORKFLOW_RUN_NOT_FOUND);
        }
        List<String> ids = runs.familyIds(projectId, runId);
        if (runs.deleteFinished(projectId, runId) == 0) {
            throw new UpstreamException(UpstreamErrorCode.WORKFLOW_RUN_DELETE_INELIGIBLE);
        }
        stagedFiles.delete(ids);
        platformEvents.record("WORKFLOW", runId, "RUN_DELETED", null);
    }

    List<ChildRun> children(String projectId, String runId, String nodeId) {
        Run parent = readRun(projectId, runId);
        List<String> ids = parent
            .nodes()
            .stream()
            .filter(node -> node.id().equals(nodeId))
            .findFirst()
            .map(NodeRun::children)
            .orElse(List.of());
        if (ids.isEmpty()) return List.of();
        Map<String, String> states = new LinkedHashMap<>();
        for (String id : ids) {
            UpstreamWorkflowRunDo child = runs.withTiming(id);
            if (child != null) states.put(id, report.status(child));
        }
        List<ChildRun> children = new ArrayList<>();
        for (int i = 0; i < ids.size(); i++) {
            String id = ids.get(i);
            String state = states.get(id);
            if (state != null) children.add(new ChildRun(id, i + 1, state));
        }
        return children;
    }

    Run toRun(UpstreamWorkflowRunDo run) {
        List<Step> steps = flowSnapshots.readSteps(run.getStepsJson());
        List<Binding> graph = UpstreamWorkflowGraph.resolve(steps);
        Map<String, Slot> nodes = flowStateStore.nodes(run, graph);
        UpstreamWorkflowRunDo detail = Objects.requireNonNullElse(runs.withTiming(run.getId()),
            run);
        String creator = flowSnapshots.workflowCreator(run);
        Map<String, Step> approvalSteps = new LinkedHashMap<>();
        for (Step step : steps) {
            if (step.kind() == Kind.APPROVAL) approvalSteps.put(step.id(),
                step);
        }
        Map<String, String> failures = new LinkedHashMap<>();
        nodes.forEach((id, node) -> {
            if ("FAILED".equals(node.state()) && node.buildId() != null) {
                String updated = report.message(node.message(),
                    node.buildId(),
                    node.completedAt());
                if (!Objects.equals(updated, node.message())) failures.put(id,
                    updated);
            }
        });
        int active = run.getNextStep();
        String message =
            active >= 0 && active < graph.size()
                ? failures.getOrDefault(graph.get(active).step().id(),
                      run.getMessage())
                : run.getMessage();
        return new Run(run.getId(),
            run.getRevision(),
            steps,
            flowSnapshots.candidate(run).ref(),
            report.status(detail),
            run.getNextStep(),
            run.getArtifactId(),
            run.getBuildId(),
            message,
            run.getCreatedAt(),
            nodes
                .entrySet()
                .stream()
                .map(entry -> {
                    Slot node = entry.getValue();
                    String state =
                        "RUNNING".equals(run.getState()) &&
                        !node.terminal() &&
                        run.getNextStep() < steps.size() &&
                        steps.get(run.getNextStep()).id().equals(entry.getKey())
                            ? "RUNNING"
                            : node.state();
                    return new NodeRun(entry.getKey(),
                        state,
                        node.artifactId(),
                        node.buildId(),
                        failures.getOrDefault(entry.getKey(), node.message()),
                        node.attempts(),
                        node.completedAt(),
                        node.log(),
                        node.children(),
                        node.outputs(),
                        node.incoming(),
                        flowSnapshots.approvalAssignee(approvalSteps.get(entry.getKey()),
                            creator));
                })
                .toList(),
            flowSnapshots.source(run).entry() == null
                ? null
                : flowSnapshots.source(run).entry().name(),
            flowSnapshots.source(run).parentRunId(),
            report.timing(detail),
            report.outcome(detail, failures));
    }
}
