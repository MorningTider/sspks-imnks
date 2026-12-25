package com.morningtider.spk.upstream.service.impl;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.BooleanNode;
import com.morningtider.spk.upstream.component.UpstreamWorkflowGraph.Binding;
import com.morningtider.spk.upstream.dto.UpstreamWorkflowDto.Decision;
import com.morningtider.spk.upstream.dto.UpstreamWorkflowDto.Join;
import com.morningtider.spk.upstream.dto.UpstreamWorkflowDto.Kind;
import com.morningtider.spk.upstream.dto.UpstreamWorkflowDto.Outcome;
import com.morningtider.spk.upstream.dto.UpstreamWorkflowDto.Step;
import com.morningtider.spk.upstream.dto.UpstreamWorkflowDto.ValueBinding;
import com.morningtider.spk.upstream.exception.UpstreamErrorCode;
import com.morningtider.spk.upstream.exception.UpstreamException;
import jakarta.annotation.Resource;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import org.springframework.stereotype.Component;

/**
 * 图条件、汇聚、可执行节点和跳过判定。事务边界由编排服务统一管理。
 */
@Component
class WorkflowTransitions {

    @Resource
    private WorkflowAcceptance acceptance;

    @Resource
    private WorkflowSnapshots flowSnapshots;

    List<Binding> runnable(List<Binding> graph, Map<String, Slot> nodes) {
        return graph
            .stream()
            .filter(node -> {
                Slot slot = nodes.get(node.step().id());
                return (List.of("PENDING", "WAITING").contains(slot.state()) &&
                    dependenciesReady(node.step(), nodes) &&
                    !acceptance.pending(node, graph, nodes) &&
                    !publicationBlocked(graph, node, nodes) &&
                    (node.step().kind().generic() ||
                        graph
                            .stream()
                            .filter(ancestor ->
                                node.ancestors().contains(ancestor.step().id()))
                            .allMatch(ancestor ->
                                    nodes
                                        .get(ancestor.step().id())
                                        .succeeded() ||
                                    (ancestor.step().kind().generic() &&
                                        "SKIPPED".equals(nodes
                                                .get(ancestor.step().id())
                                                .state())))));
            })
            .sorted(Comparator.comparingLong(node ->
                    nodes.get(node.step().id()).readyAt()))
            .toList();
    }

    List<String> incomingFor(Step step, Map<String, Slot> nodes) {
        List<String> matched = step
            .after()
            .stream()
            .filter(id -> matches(step, id, nodes))
            .toList();
        if (configuredJoin(step) != Join.ANY) return matched;
        return matched
            .stream()
            .min(Comparator.comparingLong(id -> {
                    Long completed = nodes.get(id).completedAt();
                    return completed == null ? Long.MIN_VALUE : completed;
                }))
            .map(List::of)
            .orElseGet(List::of);
    }

    private boolean dependenciesReady(Step step, Map<String, Slot> nodes) {
        if (configuredJoin(step) == Join.ANY) {
            return step
                .after()
                .stream()
                .anyMatch(id -> matches(step, id, nodes));
        }
        if (legacyMergeAny(step)) {
            return (inputsFinished(step, nodes) &&
                step
                    .after()
                    .stream()
                    .anyMatch(id -> matches(step, id, nodes)));
        }
        if (configuredJoin(step) == Join.ALL) {
            return (inputsFinished(step, nodes) &&
                step
                    .after()
                    .stream()
                    .anyMatch(id -> matches(step, id, nodes)) &&
                step
                    .after()
                    .stream()
                    .allMatch(id ->
                            inactiveInput(step, id, nodes) ||
                            matches(step, id, nodes)));
        }
        return step
            .after()
            .stream()
            .allMatch(id -> matches(step, id, nodes));
    }

    private Join configuredJoin(Step step) {
        return step.routing() == null ? null : step.routing().join();
    }

    private boolean legacyMergeAny(Step step) {
        return step.kind() == Kind.MERGE && !"ALL".equals(step.value());
    }

    private boolean inputsFinished(Step step, Map<String, Slot> nodes) {
        return step
            .after()
            .stream()
            .allMatch(id -> nodes.get(id).terminal());
    }

    private Decision predicate(Step step, String predecessor) {
        return step.routing() == null
            ? null
            : step.routing().predicates().get(predecessor);
    }

    private boolean inactiveInput(Step step,
        String id,
        Map<String, Slot> nodes) {
        if (bindsRequiredInput(step, id)) return false;
        if ("SKIPPED".equals(nodes.get(id).state())) return true;
        Outcome outcome = step.conditions().get(id);
        return (nodes.get(id).succeeded() &&
            (predicate(step, id) != null ||
                outcome == Outcome.TRUE ||
                outcome == Outcome.FALSE) &&
            !matches(step, id, nodes));
    }

    private boolean bindsRequiredInput(Step step, String source) {
        return ((step.values() != null &&
                step
                    .values()
                    .inputs()
                    .stream()
                    .anyMatch(input ->
                            input.binding() != null &&
                            source.equals(input.binding().stepId()))) ||
            (step.files() != null &&
                step
                    .files()
                    .inputs()
                    .stream()
                    .anyMatch(input -> source.equals(input.stepId()))) ||
            (step.decision() != null &&
                source.equals(step.decision().source().stepId())) ||
            (step.action() != null &&
                step.action().input() != null &&
                source.equals(step.action().input().stepId())) ||
            (step.call() != null &&
                step.call().input() != null &&
                source.equals(step.call().input().stepId())) ||
            source.equals(step.input()));
    }

    boolean matches(Step step, String predecessor, Map<String, Slot> nodes) {
        Slot result = nodes.get(predecessor);
        Decision predicate = predicate(step, predecessor);
        if (predicate != null) {
            return result.succeeded() && compare(predicate, nodes, false);
        }
        return switch (step.conditions().getOrDefault(predecessor, Outcome.SUCCEEDED)) {
            case SUCCEEDED -> result.succeeded() &&
                (result.outputs() == null ||
                    !BooleanNode.FALSE.equals(result.outputs().get("approved")));
            case FAILED -> "FAILED".equals(result.state());
            case FINISHED -> result.succeeded() ||
                "FAILED".equals(result.state());
            case TRUE -> result.succeeded() &&
                Boolean.TRUE.equals(result.decision());
            case FALSE -> result.succeeded() &&
                Boolean.FALSE.equals(result.decision());
            case WAITING_APPROVAL -> "WAITING".equals(result.state());
        };
    }

    void skipUnmatched(List<Binding> graph, Map<String, Slot> nodes) {
        for (Binding node : graph) {
            Step step = node.step();
            Slot slot = nodes.get(step.id());
            if (!"PENDING".equals(slot.state())) continue;
            if (publicationBlocked(graph, node, nodes) &&
                inputsFinished(step, nodes)) {
                nodes.put(step.id(),
                    slot.result("SKIPPED",
                        null,
                        null,
                        "本次运行未通过安装包审批。"));
                continue;
            }
            boolean skipped =
                configuredJoin(step) != null || legacyMergeAny(step)
                    ? inputsFinished(step, nodes) &&
                      !dependenciesReady(step, nodes)
                    : step
                          .after()
                          .stream()
                          .anyMatch(id -> {
                              Slot predecessor = nodes.get(id);
                              Outcome outcome = step.conditions().get(id);
                              boolean checked =
                                  (step.kind().generic() ||
                                      outcome == Outcome.TRUE ||
                                      outcome == Outcome.FALSE ||
                                      predicate(step, id) != null) &&
                                  (predecessor.succeeded() ||
                                      "FAILED".equals(predecessor.state()));
                              return ("SKIPPED".equals(predecessor.state()) ||
                                  (checked && !matches(step, id, nodes)));
                          });
            if (skipped) {
                nodes.put(step.id(),
                    slot.result("SKIPPED",
                        null,
                        null,
                        "入线结果未满足运行条件。"));
            }
        }
    }

    private boolean publicationBlocked(List<Binding> graph,
        Binding node,
        Map<String, Slot> nodes) {
        return (node.step().kind() == Kind.PUBLISH &&
            (graph
                .stream()
                .anyMatch(before ->
                        before.step().kind() == Kind.APPROVAL &&
                        node.ancestors().contains(before.step().id()) &&
                        Objects.equals(node.draft(), before.draft()) &&
                        Boolean.FALSE.equals(nodes.get(before.step().id()).decision())) ||
                graph
                    .stream()
                    .noneMatch(before ->
                            before.step().kind() == Kind.APPROVAL &&
                            node.ancestors().contains(before.step().id()) &&
                            Objects.equals(node.draft(), before.draft()) &&
                            Boolean.TRUE.equals(nodes.get(before.step().id()).decision()))));
    }

    boolean evaluate(Decision condition, Map<String, Slot> nodes) {
        return compare(condition, nodes, true);
    }

    private boolean compare(Decision condition,
        Map<String, Slot> nodes,
        boolean required) {
        ValueBinding source = condition.source();
        JsonNode value = flowSnapshots
            .outputs(nodes.get(source.stepId()))
            .get(source.output());
        JsonNode expected = condition.expected();
        if (value == null || value.getNodeType() != expected.getNodeType()) {
            if (!required) return false;
            throw new UpstreamException(UpstreamErrorCode.WORKFLOW_DECISION_INVALID);
        }
        if (value.isNumber()) {
            int order = value.decimalValue().compareTo(expected.decimalValue());
            return switch (condition.comparison()) {
                case EQ -> order == 0;
                case NE -> order != 0;
                case GT -> order > 0;
                case GE -> order >= 0;
                case LT -> order < 0;
                case LE -> order <= 0;
                case CONTAINS -> throw new UpstreamException(UpstreamErrorCode.WORKFLOW_DECISION_INVALID);
            };
        }
        return switch (condition.comparison()) {
            case EQ -> value.equals(expected);
            case NE -> !value.equals(expected);
            case CONTAINS -> value.textValue().contains(expected.textValue());
            default -> throw new UpstreamException(UpstreamErrorCode.WORKFLOW_DECISION_INVALID);
        };
    }
}
