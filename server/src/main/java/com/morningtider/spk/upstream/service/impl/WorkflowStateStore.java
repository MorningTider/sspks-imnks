package com.morningtider.spk.upstream.service.impl;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.fasterxml.jackson.core.type.TypeReference;
import com.morningtider.spk.upstream.component.UpstreamWorkflowGraph.Binding;
import com.morningtider.spk.upstream.dto.UpstreamWorkflowDto.Approval;
import com.morningtider.spk.upstream.dto.UpstreamWorkflowDto.Kind;
import com.morningtider.spk.upstream.dto.UpstreamWorkflowDto.Notification;
import com.morningtider.spk.upstream.dto.UpstreamWorkflowDto.Step;
import com.morningtider.spk.upstream.entity.UpstreamWorkflowRunDo;
import com.morningtider.spk.upstream.exception.UpstreamErrorCode;
import com.morningtider.spk.upstream.exception.UpstreamException;
import com.morningtider.spk.upstream.mapper.UpstreamWorkflowRunMapper;
import com.morningtider.spk.upstream.service.WorkflowNotificationService;
import com.morningtider.spk.upstream.service.impl.WorkflowSnapshots.EntrySnapshot;
import com.morningtider.spk.upstream.service.impl.WorkflowSnapshots.SourceSnapshot;
import jakarta.annotation.Resource;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import org.springframework.stereotype.Component;

/**
 * 节点状态的读取、推进和持久化。事务边界由编排服务统一管理。
 */
@Component
class WorkflowStateStore {

    @Resource
    private WorkflowNotificationService notifications;

    @Resource
    private UpstreamWorkflowRunMapper runs;

    @Resource
    private WorkflowTransitions flowTransitions;

    @Resource
    private WorkflowResources flowResources;

    @Resource
    private WorkflowMessages flowMessaging;

    @Resource
    private WorkflowSnapshots flowSnapshots;

    void persist(UpstreamWorkflowRunDo run,
        List<Binding> graph,
        Map<String, Slot> nodes,
        String expectedState,
        long expectedAt) {
        long now = System.currentTimeMillis();
        List<Binding> ready = flowTransitions.runnable(graph, nodes);
        Binding active = ready.isEmpty()
            ? graph
                  .stream()
                  .filter(node ->
                      "FAILED".equals(nodes.get(node.step().id()).state()))
                  .findFirst()
                  .orElse(null)
            : ready.getFirst();
        Slot slot = active == null ? null : nodes.get(active.step().id());
        long due = ready.isEmpty() ? now : Math.max(now, slot.readyAt());
        String state =
            active == null
                ? "SUCCEEDED"
                : ready.isEmpty()
                  ? "FAILED"
                  : due > now
                    ? "WAITING"
                    : "QUEUED";
        String artifact = nodes
            .values()
            .stream()
            .map(Slot::artifactId)
            .filter(Objects::nonNull)
            .findFirst()
            .orElse(null);
        String build = nodes
            .values()
            .stream()
            .map(Slot::buildId)
            .filter(Objects::nonNull)
            .findFirst()
            .orElse(null);
        int updated = runs.update(null,
            Wrappers.lambdaUpdate(UpstreamWorkflowRunDo.class)
                .eq(UpstreamWorkflowRunDo::getId, run.getId())
                .eq(UpstreamWorkflowRunDo::getState, expectedState)
                .eq(UpstreamWorkflowRunDo::getAvailableAt, expectedAt)
                .set(UpstreamWorkflowRunDo::getState, state)
                .set(UpstreamWorkflowRunDo::getAvailableAt, due)
                .set(UpstreamWorkflowRunDo::getNextStep,
                    active == null ? graph.size() : graph.indexOf(active))
                .set(UpstreamWorkflowRunDo::getArtifactId, artifact)
                .set(UpstreamWorkflowRunDo::getBuildId, build)
                .set(UpstreamWorkflowRunDo::getMessage,
                    slot == null ? null : slot.message()));
        if (updated != 1) {
            throw new UpstreamException(UpstreamErrorCode.WORKFLOW_RETRY_STATE);
        }
        runs.saveRuntime(run.getId(), flowSnapshots.write(nodes));
        boolean finished = "FAILED".equals(state) || "SUCCEEDED".equals(state);
        boolean awaitingApproval =
            !finished &&
            graph
                .stream()
                .anyMatch(binding ->
                        (binding.step().kind() == Kind.APPROVAL ||
                            binding.step().kind() == Kind.GATE) &&
                        "WAITING".equals(nodes.get(binding.step().id()).state()));
        runs.updateTiming(run.getId(), now, awaitingApproval, finished);
        if ("FAILED".equals(state) && active != null) {
            SourceSnapshot snapshot = flowSnapshots.source(run);
            List<Notification> configured = snapshot.failureNotifications();
            if (configured != null && !configured.isEmpty()) {
                Step failed = active.step();
                notifications.enqueue(run.getId(),
                    "FAILED",
                    "failure/" + failed.id() + "/" + slot.attempts(),
                    configured,
                    flowMessaging.notificationEvent(run,
                        failed,
                        slot.artifactId(),
                        "FAILED",
                        slot.message(),
                        null));
            }
        }
        for (Binding binding : graph) {
            Step step = binding.step();
            Slot node = nodes.get(step.id());
            Approval approval =
                step.kind() == Kind.APPROVAL && step.settings() != null
                    ? step.settings().approval()
                    : null;
            if (approval != null &&
                approval.notification() != null &&
                "WAITING".equals(node.state())) {
                notifications.enqueue(run.getId(),
                    "WAITING_APPROVAL",
                    "approval/" + step.id() + "/" + node.attempts(),
                    List.of(approval.notification()),
                    flowMessaging.notificationEvent(run,
                        step,
                        node.artifactId(),
                        "WAITING_APPROVAL",
                        node.message(),
                        approval.approver()));
            }
        }
    }

    Map<String, Slot> nodes(UpstreamWorkflowRunDo run, List<Binding> graph) {
        String json = runs.runtime(run.getId());
        if (json != null) {
            return flowSnapshots.read(json,
                new TypeReference<LinkedHashMap<String, Slot>>() {});
        }
        Map<String, Slot> nodes = new LinkedHashMap<>();
        EntrySnapshot entry = flowSnapshots.source(run).entry();
        Set<String> selected =
            entry == null || entry.roots() == null
                ? Set.of()
                : new HashSet<>(entry.roots());
        for (int index = 0; index < graph.size(); index++) {
            Binding node = graph.get(index);
            String id = node.step().id();
            if (entry != null &&
                entry.roots() != null &&
                !entry.roots().isEmpty() &&
                !selected.contains(id) &&
                node.step().after().stream().noneMatch(selected::contains)) {
                nodes.put(id,
                    new Slot("SKIPPED",
                        null,
                        null,
                        "未由该触发节点启动。",
                        0,
                        0,
                        null,
                        List.of(),
                        null,
                        null,
                        null));
                continue;
            }
            if (entry != null) selected.add(id);
            Kind kind = node.step().kind();
            boolean complete =
                node.step().detectsSource() || index < run.getNextStep();
            boolean active = index == run.getNextStep();
            String state = complete
                ? "SUCCEEDED"
                : active && "FAILED".equals(run.getState())
                  ? "FAILED"
                  : active && "WAITING".equals(run.getState())
                    ? "WAITING"
                    : "PENDING";
            nodes.put(node.step().id(),
                new Slot(state,
                    complete &&
                        (kind == Kind.BUILD_SPK || kind == Kind.IMPORT_SPK)
                        ? run.getArtifactId()
                        : null,
                    kind == Kind.BUILD_SPK &&
                        (active || complete) &&
                        graph
                            .stream()
                            .filter(item -> item.step().kind() == Kind.BUILD_SPK)
                            .count() == 1
                        ? run.getBuildId()
                        : null,
                    active ? run.getMessage() : null,
                    0,
                    active && "WAITING".equals(state)
                        ? run.getAvailableAt()
                        : 0,
                    null,
                    List.of(),
                    null,
                    node.step().detectsSource()
                        ? flowResources.detectionOutputs(flowSnapshots.source(run))
                        : null,
                    null));
        }
        return nodes;
    }
}
