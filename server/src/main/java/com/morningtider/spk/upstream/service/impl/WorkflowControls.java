package com.morningtider.spk.upstream.service.impl;

import com.morningtider.spk.acceptance.service.AcceptanceService;
import com.morningtider.spk.build.service.BuildTaskService;
import com.morningtider.spk.upstream.component.UpstreamWorkflowGraph;
import com.morningtider.spk.upstream.component.UpstreamWorkflowGraph.Binding;
import com.morningtider.spk.upstream.dto.UpstreamWorkflowDto.Kind;
import com.morningtider.spk.upstream.dto.UpstreamWorkflowDto.Run;
import com.morningtider.spk.upstream.entity.UpstreamWorkflowRunDo;
import com.morningtider.spk.upstream.exception.UpstreamErrorCode;
import com.morningtider.spk.upstream.exception.UpstreamException;
import com.morningtider.spk.upstream.mapper.UpstreamWorkflowRunMapper;
import jakarta.annotation.Resource;
import java.nio.file.Files;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;
import org.springframework.stereotype.Component;

/**
 * 运行取消、恢复和节点重试。事务边界由编排服务统一管理。
 */
@Component
class WorkflowControls {

    @Resource
    private AcceptanceService acceptance;

    @Resource
    private UpstreamWorkflowRunMapper runs;

    @Resource
    private BuildTaskService builds;

    @Resource
    private WorkflowQueries flowQueries;

    @Resource
    private WorkflowStateStore flowStateStore;

    @Resource
    private WorkflowResources flowResources;

    @Resource
    private WorkflowSnapshots flowSnapshots;

    Run cancel(String projectId, String runId, String actor) {
        UpstreamWorkflowRunDo run = runs.withTiming(runId);
        if (run == null || !projectId.equals(run.getProjectId())) {
            throw new UpstreamException(UpstreamErrorCode.WORKFLOW_RUN_NOT_FOUND);
        }
        if (run.getCancelRequestedAt() != null) return flowQueries.toRun(run);
        if (!List.of("QUEUED", "RUNNING", "WAITING").contains(run.getState())) {
            throw new UpstreamException(UpstreamErrorCode.WORKFLOW_CANCEL_CONFLICT);
        }
        long now = System.currentTimeMillis();
        runs.requestCancellation(runId, actor, now);
        acceptance.cancel(runId);
        runs.dropApprovalNotifications(runId, now);
        return flowQueries.toRun(run);
    }

    void closeCancellation(UpstreamWorkflowRunDo run, long now) {
        acceptance.cancel(run.getId());
        Map<String, Slot> slots = flowStateStore.nodes(run,
            UpstreamWorkflowGraph.resolve(flowSnapshots.readSteps(run.getStepsJson())));
        Set<String> buildIds = slots
            .values()
            .stream()
            .map(Slot::buildId)
            .filter(Objects::nonNull)
            .collect(Collectors.toSet());
        if (run.getBuildId() != null) buildIds.add(run.getBuildId());
        boolean waitingForWorker = false;
        for (String buildId : buildIds) {
            if (!runs.activeBuildConsumer(run.getId(),
                    run.getProjectId(),
                    buildId)) {
                waitingForWorker |= builds.cancelIfActive(buildId);
            }
        }
        if (waitingForWorker) {
            runs.deferCancellation(run.getId(),
                now + Duration.ofSeconds(5).toMillis());
            return;
        }
        if (runs.closeCancellation(run.getId(), now) != 1) return;
        slots.replaceAll((id, slot) ->
            slot.terminal()
                ? slot
                : slot
                      .result("SKIPPED",
                          slot.artifactId(),
                          slot.buildId(),
                          "运行已取消。")
                      .withIncoming(slot.incoming()));
        runs.saveRuntime(run.getId(), flowSnapshots.write(slots));
        runs.updateTiming(run.getId(), now, false, true);
        runs.completeCancellation(run.getId(), now);
    }

    Run retry(String projectId, String runId, String nodeId) {
        UpstreamWorkflowRunDo run = runs.selectById(runId);
        if (run == null || !projectId.equals(run.getProjectId())) {
            throw new UpstreamException(UpstreamErrorCode.WORKFLOW_RUN_NOT_FOUND);
        }
        if ("RUNNING".equals(run.getState()) || runs.cancellation(runId) != null) {
            throw new UpstreamException(UpstreamErrorCode.WORKFLOW_RETRY_STATE);
        }
        List<Binding> graph = UpstreamWorkflowGraph.resolve(flowSnapshots.readSteps(run.getStepsJson()));
        Map<String, Slot> nodes = flowStateStore.nodes(run, graph);
        Binding failed = graph
            .stream()
            .filter(node ->
                    (nodeId == null || nodeId.equals(node.step().id())) &&
                    "FAILED".equals(nodes.get(node.step().id()).state()))
            .findFirst()
            .orElseThrow(() ->
                new UpstreamException(UpstreamErrorCode.WORKFLOW_RETRY_STATE));
        if (failed.step().kind() == Kind.DEVICE_ACCEPTANCE) {
            throw new UpstreamException(UpstreamErrorCode.WORKFLOW_ACCEPTANCE_RESTART);
        }
        Slot previous = nodes.get(failed.step().id());
        if (graph
                .stream()
                .anyMatch(node ->
                        node.ancestors().contains(failed.step().id()) &&
                        nodes.get(node.step().id()).attempts() > 0)) {
            throw new UpstreamException(UpstreamErrorCode.WORKFLOW_RETRY_STATE);
        }
        if ((failed.step().kind() == Kind.BUILD_SPK ||
                failed.step().kind() == Kind.BUILD_APPLICATION ||
                failed.step().kind() == Kind.PACKAGE_SPK ||
                failed.step().kind() == Kind.SCRIPT) &&
            previous.buildId() != null) {
            builds.retry(previous.buildId());
        }
        if (failed.source() != null &&
            failed.draft() == null &&
            !failed.source().equals(failed.step().id()) &&
            failed.step().kind() != Kind.DOWNLOAD_SPK &&
            graph
                .stream()
                .anyMatch(binding ->
                        binding.step().id().equals(failed.source()) &&
                        binding.step().kind() == Kind.DOWNLOAD_SPK) &&
            List.of("SUCCEEDED", "STALE").contains(nodes.get(failed.source()).state()) &&
            !Files.exists(flowResources.stagedFile(run, failed.source()))) {
            Slot download = nodes.get(failed.source());
            nodes.put(failed.source(), download.requeue());
        }
        nodes.put(failed.step().id(),
            previous.requeue(failed.step().kind() == Kind.NOTIFY));
        for (Binding dependent : graph) {
            Slot state = nodes.get(dependent.step().id());
            if (dependent.ancestors().contains(failed.step().id()) &&
                "SKIPPED".equals(state.state())) {
                nodes.put(dependent.step().id(), state.requeue());
            }
        }
        flowStateStore.persist(run,
            graph,
            nodes,
            run.getState(),
            run.getAvailableAt());
        return flowQueries.toRun(runs.selectById(runId));
    }
}
