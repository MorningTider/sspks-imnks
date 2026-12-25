package com.morningtider.spk.upstream.service.impl;

import com.fasterxml.jackson.databind.JsonNode;
import com.morningtider.spk.acceptance.dto.AcceptanceStatus;
import com.morningtider.spk.acceptance.service.AcceptanceService;
import com.morningtider.spk.upstream.component.UpstreamWorkflowGraph.Binding;
import com.morningtider.spk.upstream.component.WorkflowPublication.DeviceGate;
import com.morningtider.spk.upstream.dto.UpstreamWorkflowDto.ApprovalDeviceCheck;
import com.morningtider.spk.upstream.dto.UpstreamWorkflowDto.Kind;
import com.morningtider.spk.upstream.dto.UpstreamWorkflowDto.Step;
import com.morningtider.spk.upstream.entity.UpstreamWorkflowRunDo;
import com.morningtider.spk.upstream.exception.UpstreamErrorCode;
import com.morningtider.spk.upstream.exception.UpstreamException;
import com.morningtider.spk.upstream.mapper.UpstreamWorkflowRunMapper;
import jakarta.annotation.Resource;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import org.springframework.stereotype.Component;

/**
 * 将静态校验、实机任务和审批绑定到本次运行中的同一制品。
 */
@Component
class WorkflowAcceptance {

    @Resource
    private AcceptanceService service;

    @Resource
    private UpstreamWorkflowRunMapper runs;

    @Resource
    private WorkflowSnapshots snapshots;

    Slot tick(UpstreamWorkflowRunDo run,
        Binding gate,
        Map<String, Slot> nodes,
        Slot slot) {
        Step step = gate.step();
        String id = verified(gate, nodes);
        if (slot.artifactId() != null && !id.equals(slot.artifactId())) throw missing();
        if (runs.cancellation(run.getId()) != null) {
            throw new UpstreamException(UpstreamErrorCode.WORKFLOW_CANCEL_CONFLICT);
        }
        AcceptanceStatus status = service.tick(run.getProjectId(),
            run.getId(),
            step.id(),
            id,
            step.value());
        return switch (status.state()) {
            case "WAITING" -> slot.result("WAITING",
                id,
                null,
                status.message());
            case "PASSED" -> slot.result("SUCCEEDED",
                id,
                null,
                status.message());
            case "FAILED" -> slot.result("FAILED", id, null, status.message());
            default -> throw missing();
        };
    }

    private String verified(Binding gate, Map<String, Slot> nodes) {
        Slot draft = nodes.get(gate.draft());
        Slot check = nodes.get(gate.step().input());
        if (draft == null ||
            check == null ||
            !draft.succeeded() ||
            !check.succeeded()) throw missing();
        if (gate.step().targetArchitecture() != null) {
            String id = matrixProduct(gate, draft);
            if (id == null || !snapshots.artifactIds(draft).contains(id)) throw missing();
            return id;
        }
        if (draft.artifactId() == null ||
            !List.of(draft.artifactId()).equals(snapshots.artifactIds(draft)) ||
            !draft.artifactId().equals(check.artifactId())) throw missing();
        return draft.artifactId();
    }

    private String matrixProduct(Binding gate, Slot draft) {
        JsonNode targets =
            draft.outputs() == null ? null : draft.outputs().get("targets");
        if (targets == null) return null;
        for (JsonNode item : targets) {
            if (item
                    .path("architecture")
                    .asText()
                    .equals(gate.step().targetArchitecture())) {
                return item.path("artifactId").asText(null);
            }
        }
        return null;
    }

    // 同一个 SPK 可能由多条分支重复入库。另一条分支的制品身份未确定时不可提前审批。
    boolean pending(Binding review,
        List<Binding> graph,
        Map<String, Slot> nodes) {
        if (!approvalOrPublish(review)) return false;
        List<String> ids = snapshots.artifactIds(nodes.get(review.draft()));
        for (Binding gate : graph) {
            if (gate.step().kind() != Kind.DEVICE_ACCEPTANCE ||
                review.ancestors().contains(gate.step().id())) continue;
            Binding supplier = draft(graph, gate);
            Slot product = nodes.get(gate.draft());
            String known =
                gate.step().targetArchitecture() == null
                    ? knownProduct(supplier, product)
                    : matrixProduct(gate, product);
            if (known != null && !ids.contains(known)) continue;
            if (!product.terminal() && independent(supplier, graph)) return true;
            if (known != null &&
                ids.contains(known) &&
                !nodes.get(gate.step().id()).terminal() &&
                independent(gate, graph)) return true;
        }
        return false;
    }

    // 不等待依赖下游审批才能启动的任务。不能排除制品重叠时，由 required 拒绝放行。
    private boolean independent(Binding step, List<Binding> graph) {
        return graph
            .stream()
            .noneMatch(prior ->
                    step.ancestors().contains(prior.step().id()) &&
                    approvalOrPublish(prior));
    }

    private boolean approvalOrPublish(Binding node) {
        return (node.draft() != null &&
            (node.step().kind() == Kind.APPROVAL ||
                node.step().kind() == Kind.PUBLISH));
    }

    private String knownProduct(Binding supplier, Slot product) {
        if (product.artifactId() != null) return product.artifactId();
        Step step = supplier.step();
        if (step.kind() == Kind.USE_SPK) return step.value();
        if (step.kind() != Kind.RESOURCE ||
            !"UPLOAD".equals(step.value()) ||
            step.values() == null) return null;
        return step
            .values()
            .inputs()
            .stream()
            .filter(input ->
                    "artifactId".equals(input.name()) &&
                    input.literal() != null &&
                    input.literal().isTextual())
            .map(input -> input.literal().asText())
            .findFirst()
            .orElse(null);
    }

    private Binding draft(List<Binding> graph, Binding gate) {
        return graph
            .stream()
            .filter(row -> row.step().id().equals(gate.draft()))
            .findFirst()
            .orElseThrow(this::missing);
    }

    List<DeviceGate> required(List<Binding> graph,
        Binding review,
        Map<String, Slot> nodes,
        List<String> ids) {
        if (!approvalOrPublish(review)) return List.of();
        List<DeviceGate> result = new ArrayList<>();
        for (Binding gate : graph) {
            if (gate.step().kind() != Kind.DEVICE_ACCEPTANCE) continue;
            Slot product = nodes.get(gate.draft());
            if (product == null ||
                !ids.equals(snapshots.artifactIds(nodes.get(review.draft())))) throw missing();
            String known =
                gate.step().targetArchitecture() == null
                    ? knownProduct(draft(graph, gate), product)
                    : matrixProduct(gate, product);
            if (!product.terminal() && known == null) throw missing();
            boolean bound = Objects.equals(review.draft(), gate.draft());
            if (!bound && (known == null || !ids.contains(known))) continue;
            String id = verified(gate, nodes);
            Slot tested = nodes.get(gate.step().id());
            if (tested == null ||
                !tested.succeeded() ||
                !id.equals(tested.artifactId()) ||
                !ids.contains(id) ||
                (bound && !review.ancestors().contains(gate.step().id()))) throw missing();
            result.add(new DeviceGate(gate.step().id(), id, gate.step().value()));
        }
        return result;
    }

    List<ApprovalDeviceCheck> summaries(String artifactId,
        List<Binding> graph,
        Map<String, Slot> nodes) {
        List<ApprovalDeviceCheck> result = new ArrayList<>();
        for (Binding gate : graph) {
            Step step = gate.step();
            if (step.kind() != Kind.DEVICE_ACCEPTANCE) continue;
            Slot slot = nodes.get(step.id());
            if (!artifactId.equals(slot.artifactId())) continue;
            result.add(new ApprovalDeviceCheck(step.id(),
                    step.name() == null ? step.id() : step.name(),
                    slot.state(),
                    slot.completedAt(),
                    slot.message()));
        }
        return result;
    }

    private UpstreamException missing() {
        return new UpstreamException(UpstreamErrorCode.WORKFLOW_ACCEPTANCE_MISSING);
    }
}
