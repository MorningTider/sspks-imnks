package com.morningtider.spk.upstream.component;

import com.morningtider.spk.build.dto.BuildClaimDto;
import com.morningtider.spk.build.dto.BuildScriptValuesDto.Port;
import com.morningtider.spk.build.dto.BuildScriptValuesDto.ValueType;
import com.morningtider.spk.upstream.dto.UpstreamWorkflowDto;
import com.morningtider.spk.upstream.dto.UpstreamWorkflowDto.Decision;
import com.morningtider.spk.upstream.dto.UpstreamWorkflowDto.FileInput;
import com.morningtider.spk.upstream.dto.UpstreamWorkflowDto.Join;
import com.morningtider.spk.upstream.dto.UpstreamWorkflowDto.Kind;
import com.morningtider.spk.upstream.dto.UpstreamWorkflowDto.Outcome;
import com.morningtider.spk.upstream.dto.UpstreamWorkflowDto.Position;
import com.morningtider.spk.upstream.dto.UpstreamWorkflowDto.Step;
import com.morningtider.spk.upstream.dto.UpstreamWorkflowDto.ValueBinding;
import com.morningtider.spk.upstream.dto.UpstreamWorkflowDto.ValueInput;
import com.morningtider.spk.upstream.exception.UpstreamErrorCode;
import com.morningtider.spk.upstream.exception.UpstreamException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * 将保存的节点依赖编译为执行顺序，并验证关键产物的前置步骤。
 */
public final class UpstreamWorkflowGraph {

    private static final int MAX_NODES = 24;

    private UpstreamWorkflowGraph() {}

    /**
     * 旧版仅检测预设保存的资源节点。
     *
     * @return 带固定节点标识的检测步骤
     */
    public static List<Step> monitorSteps() {
        return withDependencies(List.of(new Step(Kind.RESOURCE, "GIT")));
    }

    /**
     * 只允许转换尚未编排的定时检测预设，布局变化不影响判断。
     *
     * @param workflow 已读取的项目流程
     * @return 是否可在核对修订后转换
     */
    public static boolean isMonitorOnly(UpstreamWorkflowDto workflow) {
        return (workflow.revision() != null &&
            workflow.calendar() != null &&
            (workflow.entries() == null || workflow.entries().isEmpty()) &&
            workflow.steps().size() == 1 &&
            workflow
                .steps()
                .getFirst()
                .withoutPosition()
                .equals(monitorSteps().getFirst()));
    }

    /**
     * 为旧版顺序配置补齐节点标识和前置任务。
     *
     * @param steps 已保存的节点
     * @return 带标识和依赖的节点
     */
    public static List<Step> withDependencies(List<Step> steps) {
        if (steps
                .stream()
                .anyMatch(step -> step.id() != null || step.after() != null)) {
            return steps;
        }
        List<Step> nodes = new ArrayList<>();
        for (Step step : steps) {
            List<String> after = nodes.isEmpty()
                ? List.of()
                : List.of(nodes.getLast().id());
            nodes.add(new Step(step.kind(),
                    step.value(),
                    step.versionFromTag(),
                    step.kind().name().toLowerCase(Locale.ROOT),
                    step.name(),
                    after,
                    step.input(),
                    step.targetArchitecture(),
                    step.script(),
                    step.position(),
                    step.conditions(),
                    step.files(),
                    step.values(),
                    step.decision(),
                    step.call(),
                    step.action(),
                    step.routing(),
                    step.settings()));
        }
        return nodes;
    }

    /**
     * 检查依赖、环及发布门槛，返回可持久化的执行顺序。
     *
     * @param steps 待保存的节点
     * @return 前置节点先执行的顺序
     */
    public static List<Step> compile(List<Step> steps) {
        if (steps.isEmpty() || steps.size() > MAX_NODES) {
            throw invalid();
        }
        List<Step> nodes = withDependencies(steps);
        Set<String> ids = new HashSet<>();
        for (Step step : nodes) {
            if (step.id() == null ||
                !step.id().matches("[a-zA-Z0-9_-]{1,64}") ||
                !ids.add(step.id()) ||
                !validPosition(step.position()) ||
                step.after() == null ||
                step.after().size() > MAX_NODES ||
                !validConditions(step) ||
                (step.name() != null &&
                    (step.name().length() > 80 ||
                        step.name().chars().anyMatch(Character::isISOControl)))) {
                throw invalid();
            }
        }
        long detections = nodes.stream().filter(Step::detectsSource).count();
        if (detections > 1) {
            throw invalid();
        }
        return resolve(nodes).stream().map(Binding::step).toList();
    }

    /**
     * 解析前置关系并标记每个节点所使用的套件产物。
     *
     * @param steps 已保存或正在验证的节点
     * @return 节点与产物来源，按依赖顺序排列
     */
    public static List<Binding> resolve(List<Step> steps) {
        Map<String, Binding> graph = new HashMap<>();
        Set<String> imported = new HashSet<>();
        List<Step> remaining = new ArrayList<>(steps);
        List<Binding> ordered = new ArrayList<>();
        while (!remaining.isEmpty()) {
            Step step = remaining
                .stream()
                .filter(node -> graph.keySet().containsAll(node.after()))
                .findFirst()
                .orElseThrow(UpstreamWorkflowGraph::invalid);
            Set<String> before = new HashSet<>(step.after());
            for (String id : step.after()) {
                before.addAll(graph.get(id).ancestors());
            }
            validateFiles(step, graph);
            validateValues(step, graph);
            validateDecision(step, graph);
            validateCallInput(step, graph);
            validateActionInput(step, graph);
            List<Binding> predecessors = ordered
                .stream()
                .filter(node -> before.contains(node.step().id()))
                .toList();
            if (step.kind() == Kind.DEVICE_ACCEPTANCE &&
                (step.input() == null || !step.after().contains(step.input()))) {
                throw new UpstreamException(UpstreamErrorCode.WORKFLOW_ACCEPTANCE_GRAPH);
            }
            String source = chooseSource(step, predecessors);
            List<Binding> sameProduct = predecessors
                .stream()
                .filter(node -> source != null && source.equals(node.source()))
                .toList();
            String draft = sameProduct
                .stream()
                .filter(node ->
                        node.step().kind().providesDraft() ||
                        node.step().resourceProvidesDraft() ||
                        node.step().loopVerification() != null)
                .map(node -> node.step().id())
                .findFirst()
                .orElse(null);
            boolean verified = sameProduct
                .stream()
                .anyMatch(node ->
                        node.step().kind() == Kind.VERIFY_SPK ||
                        node.step().loopVerification() != null);
            boolean valid = switch (step.kind()) {
                case DETECT -> before.isEmpty() && step.input() == null;
                case RESOURCE -> step.input() == null &&
                    (!step.detectsSource() || before.isEmpty());
                case ENVIRONMENT -> step.input() == null;
                case
                    SCRIPT,
                    DISCOVER_SPK,
                    RESOLVE_RELEASE,
                    RELEASE_ARCHIVE,
                    FETCH_ARCHIVE,
                    READ_SOURCE_VALUE,
                    PREPARE_NPM,
                    PREPARE_UV,
                    PREPARE_SOURCE,
                    IF,
                    FOR_EACH,
                    REPEAT,
                    CALL,
                    GATE,
                    HTTP,
                    NOTIFY -> step.input() == null;
                case MERGE -> step.input() == null && step.after().size() >= 2;
                case
                    USE_SPK,
                    FETCH_SPK,
                    CATALOG_SPK,
                    BUILD_SPK,
                    BUILD_APPLICATION,
                    PACKAGE_SPK -> step.input() == null;
                case DOWNLOAD_SPK -> step.input() == null &&
                    predecessors
                        .stream()
                        .anyMatch(node -> node.step().kind() == Kind.DETECT);
                case DEVICE_ACCEPTANCE -> {
                    Binding verifiedInput = graph.get(step.input());
                    if (draft == null ||
                        verifiedInput == null ||
                        !step.after().contains(step.input()) ||
                        !acceptanceInput(step, verifiedInput, draft) ||
                        step
                            .conditions()
                            .getOrDefault(step.input(), Outcome.SUCCEEDED) !=
                            Outcome.SUCCEEDED ||
                        (step.routing() != null &&
                            step
                                .routing()
                                .predicates()
                                .containsKey(step.input()))) {
                        throw new UpstreamException(UpstreamErrorCode.WORKFLOW_ACCEPTANCE_GRAPH);
                    }
                    yield true;
                }
                case VERIFY_SPK, CHECK_PACKAGE -> source != null &&
                    graph.get(source).step().loopVerification() == null;
                case IMPORT_SPK -> verified &&
                    source != null &&
                    graph.get(source).step().kind() == Kind.DOWNLOAD_SPK &&
                    imported.add(source);
                case APPROVAL -> step.workflowApproval()
                    ? step.input() == null
                    : draft != null && verified;
                case PUBLISH -> draft != null &&
                    verified &&
                    sameProduct
                        .stream()
                        .anyMatch(node -> node.step().kind() == Kind.APPROVAL);
            };
            if (!valid) {
                throw invalid();
            }
            Binding node = new Binding(step, source, draft, Set.copyOf(before));
            graph.put(step.id(), node);
            ordered.add(node);
            remaining.remove(step);
        }
        validateAcceptance(ordered, graph);
        return List.copyOf(ordered);
    }

    private static boolean acceptanceInput(Step step,
        Binding input,
        String draft) {
        if (input.step().spkMatrix()) {
            return (draft.equals(input.step().id()) &&
                step.targetArchitecture() != null &&
                WorkflowMatrix.targets(input.step()).contains(step.targetArchitecture()));
        }
        return (step.targetArchitecture() == null &&
            input.step().kind() == Kind.VERIFY_SPK &&
            draft.equals(input.draft()));
    }

    private static void validateAcceptance(List<Binding> ordered,
        Map<String, Binding> graph) {
        for (Binding source : ordered) {
            if (!source.step().spkMatrix()) continue;
            Set<String> devices = new HashSet<>();
            for (Binding gate : ordered) {
                if (gate.step().kind() == Kind.DEVICE_ACCEPTANCE &&
                    source.step().id().equals(gate.draft())) {
                    devices.add(gate.step().targetArchitecture());
                }
            }
            if (!devices.isEmpty() &&
                !devices.equals(new HashSet<>(WorkflowMatrix.targets(source.step())))) {
                throw new UpstreamException(UpstreamErrorCode.WORKFLOW_MATRIX_INVALID);
            }
        }
        for (Binding gate : ordered) {
            if (gate.step().kind() != Kind.DEVICE_ACCEPTANCE) continue;
            Step draft = graph.get(gate.draft()).step();
            for (Binding review : ordered) {
                if (review.draft() == null ||
                    (review.step().kind() != Kind.APPROVAL &&
                        review.step().kind() != Kind.PUBLISH)) continue;
                Step other = graph.get(review.draft()).step();
                boolean same =
                    gate.draft().equals(review.draft()) ||
                    (draft.kind() == Kind.USE_SPK &&
                        other.kind() == Kind.USE_SPK &&
                        Objects.equals(draft.value(), other.value()));
                if (same && !review.ancestors().contains(gate.step().id())) {
                    throw new UpstreamException(UpstreamErrorCode.WORKFLOW_ACCEPTANCE_GRAPH);
                }
            }
        }
    }

    private static String chooseSource(Step step, List<Binding> predecessors) {
        if (step.workflowApproval()) return null;
        if (step.loopVerification() != null) return step.id();
        return switch (step.kind()) {
            case RESOURCE -> step.resourceProvidesDraft() ? step.id() : null;
            case
                ENVIRONMENT,
                DETECT,
                DISCOVER_SPK,
                SCRIPT,
                RESOLVE_RELEASE,
                RELEASE_ARCHIVE,
                FETCH_ARCHIVE,
                READ_SOURCE_VALUE,
                PREPARE_NPM,
                PREPARE_UV,
                PREPARE_SOURCE,
                BUILD_APPLICATION,
                IF,
                MERGE,
                FOR_EACH,
                REPEAT,
                CALL,
                GATE,
                HTTP,
                NOTIFY -> null;
            case
                DOWNLOAD_SPK,
                USE_SPK,
                FETCH_SPK,
                CATALOG_SPK,
                BUILD_SPK,
                PACKAGE_SPK -> step.id();
            default -> {
                List<String> candidates = predecessors
                    .stream()
                    .filter(node ->
                            step.input() == null ||
                            step.input().equals(node.step().id()))
                    .map(Binding::source)
                    .filter(Objects::nonNull)
                    .distinct()
                    .toList();
                if (candidates.size() != 1) {
                    throw invalid();
                }
                yield candidates.getFirst();
            }
        };
    }

    /** 节点的上游依赖及其唯一套件来源。 */
    public record Binding(Step step,
        String source,
        String draft,
        Set<String> ancestors) {}

    private static void validateFiles(Step step, Map<String, Binding> graph) {
        if (step.files() == null) {
            return;
        }
        if (step.kind() != Kind.SCRIPT || step.files().inputs().size() > 4) {
            throw new UpstreamException(UpstreamErrorCode.WORKFLOW_SCRIPT_INPUT_INVALID);
        }
        Set<String> names = new HashSet<>();
        for (FileInput input : step.files().inputs()) {
            if (input == null ||
                input.name() == null ||
                !input.name().matches("[a-z][a-z0-9-]{0,31}") ||
                !names.add(input.name()) ||
                input.stepId() == null ||
                !step.after().contains(input.stepId()) ||
                step
                    .conditions()
                    .getOrDefault(input.stepId(), Outcome.SUCCEEDED) !=
                    Outcome.SUCCEEDED) {
                throw new UpstreamException(UpstreamErrorCode.WORKFLOW_SCRIPT_INPUT_INVALID);
            }
            Step source = graph.get(input.stepId()).step();
            if (source.kind() != Kind.SCRIPT ||
                source.files() == null ||
                !source.files().output()) {
                throw new UpstreamException(UpstreamErrorCode.WORKFLOW_SCRIPT_INPUT_INVALID);
            }
        }
    }

    private static void validateValues(Step step, Map<String, Binding> graph) {
        List<Port> declared = UpstreamWorkflowPorts.inputs(step);
        if (step.values() == null) {
            if (!declared.isEmpty()) throw invalidValues();
            return;
        }
        List<ValueInput> inputs = step.values().inputs();
        List<Port> outputs = step.values().outputs();
        boolean script = step.kind() == Kind.SCRIPT;
        boolean build =
            step.kind() == Kind.BUILD_SPK ||
            step.kind() == Kind.BUILD_APPLICATION;
        if ((!script && !outputs.isEmpty()) ||
            (!script &&
                !build &&
                (declared.isEmpty() || inputs.size() != declared.size())) ||
            inputs.size() > (step.kind() == Kind.ENVIRONMENT ? 36 : 16) ||
            outputs.size() > 16) {
            throw invalidValues();
        }
        Set<String> names = new HashSet<>();
        for (Port output : outputs) {
            if (output == null ||
                output.type() == null ||
                output.type().reference() ||
                !validPort(output.name()) ||
                !names.add(output.name())) {
                throw invalidValues();
            }
        }
        names.clear();
        for (ValueInput input : inputs) {
            if (input == null ||
                input.type() == null ||
                !validPort(input.name()) ||
                !names.add(input.name())) {
                throw invalidValues();
            }
            ValueType buildType = BuildClaimDto.SOURCE_ARCHIVE_INPUT.equals(input.name())
                ? ValueType.SOURCE_ARCHIVE
                : ValueType.ARCHIVE;
            if ((build && input.type() != buildType) ||
                (!script &&
                    !build &&
                    !declared.contains(new Port(input.name(), input.type())))) {
                throw invalidValues();
            }
            ValueBinding binding = input.binding();
            if (binding == null) {
                if (input.type().reference() ||
                    !input.type().accepts(input.literal()) ||
                    (!script &&
                        input.type() == ValueType.STRING &&
                        input.literal().asText().isBlank())) {
                    throw invalidValues();
                }
            } else {
                if ((input.literal() != null && !input.literal().isNull()) ||
                    !validPort(binding.output()) ||
                    binding.stepId() == null ||
                    !step.after().contains(binding.stepId()) ||
                    !readsOutputs(step, graph.get(binding.stepId()).step())) {
                    throw invalidValues();
                }
                Step source = graph.get(binding.stepId()).step();
                if (outputPorts(source)
                        .stream()
                        .noneMatch(port ->
                                port.name().equals(binding.output()) &&
                                (port.type() == input.type() ||
                                    input.type() == ValueType.JSON))) {
                    throw invalidValues();
                }
            }
        }
    }

    private static boolean validPort(String name) {
        return name != null && name.matches("[a-zA-Z][a-zA-Z0-9_-]{0,31}");
    }

    private static UpstreamException invalidValues() {
        return new UpstreamException(UpstreamErrorCode.WORKFLOW_SCRIPT_VALUES_INVALID);
    }

    private static void validateDecision(Step step,
        Map<String, Binding> graph) {
        for (Map.Entry<String, Outcome> condition : step
            .conditions()
            .entrySet()) {
            if (condition.getValue() == Outcome.WAITING_APPROVAL &&
                (step.kind() != Kind.NOTIFY ||
                    !List.of(Kind.APPROVAL, Kind.GATE).contains(graph.get(condition.getKey()).step().kind()))) {
                throw invalid();
            }
            if ((condition.getValue() == Outcome.TRUE ||
                    condition.getValue() == Outcome.FALSE) &&
                !graph.get(condition.getKey()).step().kind().branches()) {
                throw invalid();
            }
        }
        if (step.routing() != null) {
            if (!step
                    .after()
                    .containsAll(step.routing().predicates().keySet()) ||
                !step
                    .after()
                    .containsAll(step.routing().waypoints().keySet()) ||
                step
                    .routing()
                    .waypoints()
                    .values()
                    .stream()
                    .anyMatch(point -> !validPosition(point)) ||
                (step.routing().join() != null && step.after().size() < 2)) {
                throw invalidDecision();
            }
            if (step.routing().join() == Join.ANY &&
                (!step.kind().generic() ||
                    step.decision() != null ||
                    (step.values() != null &&
                        step
                            .values()
                            .inputs()
                            .stream()
                            .anyMatch(input -> input.binding() != null)) ||
                    (step.files() != null &&
                        !step.files().inputs().isEmpty()) ||
                    (step.call() != null && step.call().input() != null) ||
                    (step.action() != null && step.action().input() != null))) {
                throw invalidDecision();
            }
            for (Map.Entry<String, Decision> predicate : step
                .routing()
                .predicates()
                .entrySet()) {
                Decision decision = predicate.getValue();
                Step source = graph.get(predicate.getKey()).step();
                if (decision.source() == null ||
                    !source.id().equals(decision.source().stepId()) ||
                    step.conditions().containsKey(source.id())) {
                    throw invalidDecision();
                }
                validateComparison(decision, source);
            }
        }
        Decision decision = step.decision();
        if (step.kind() != Kind.IF && decision == null) {
            return;
        }
        if (step.kind() != Kind.IF ||
            decision == null ||
            decision.source() == null ||
            decision.source().stepId() == null ||
            !step.after().contains(decision.source().stepId()) ||
            !readsOutputs(step, graph.get(decision.source().stepId()).step())) {
            throw invalidDecision();
        }
        validateComparison(decision,
            graph.get(decision.source().stepId()).step());
    }

    private static void validateComparison(Decision decision, Step source) {
        ValueType type = outputPorts(source)
            .stream()
            .filter(port -> port.name().equals(decision.source().output()))
            .map(Port::type)
            .findFirst()
            .orElse(null);
        if (type == null ||
            type == ValueType.JSON ||
            type.reference() ||
            !type.accepts(decision.expected()) ||
            decision.comparison() == null) {
            throw invalidDecision();
        }
        boolean valid = switch (decision.comparison()) {
            case EQ, NE -> true;
            case GT, GE, LT, LE -> type == ValueType.NUMBER;
            case CONTAINS -> type == ValueType.STRING;
        };
        if (!valid) {
            throw invalidDecision();
        }
    }

    /** 运行时可供其他节点绑定的输出。 */
    public static List<Port> outputPorts(Step step) {
        return UpstreamWorkflowPorts.outputs(step);
    }

    private static void validateCallInput(Step step,
        Map<String, Binding> graph) {
        if (!step.kind().invokesWorkflow()) {
            if (step.call() != null) throw invalidCall();
            return;
        }
        if (step.call() == null ||
            step.call().steps() == null ||
            step.call().steps().isEmpty()) {
            throw invalidCall();
        }
        ValueBinding input = step.call().input();
        if (input != null &&
            (input.stepId() == null ||
                !step.after().contains(input.stepId()) ||
                !readsOutputs(step, graph.get(input.stepId()).step()) ||
                outputPorts(graph.get(input.stepId()).step())
                    .stream()
                    .noneMatch(port ->
                            port.name().equals(input.output()) &&
                            (step.kind() != Kind.FOR_EACH ||
                                port.type() == ValueType.JSON)))) {
            throw invalidCall();
        }
    }

    private static void validateActionInput(Step step,
        Map<String, Binding> graph) {
        if (!step.kind().callsService()) {
            if (step.action() != null) {
                throw new UpstreamException(UpstreamErrorCode.WORKFLOW_HTTP_INVALID);
            }
            return;
        }
        if (step.kind() == Kind.NOTIFY &&
            step.settings() != null &&
            !step.settings().notifications().isEmpty()) {
            if (step.action() != null) throw new UpstreamException(UpstreamErrorCode.WORKFLOW_HTTP_INVALID);
            return;
        }
        if (step.action() == null) {
            throw new UpstreamException(UpstreamErrorCode.WORKFLOW_HTTP_INVALID);
        }
        ValueBinding input = step.action().input();
        if (input != null &&
            (input.stepId() == null ||
                !step.after().contains(input.stepId()) ||
                !readsOutputs(step, graph.get(input.stepId()).step()) ||
                outputPorts(graph.get(input.stepId()).step())
                    .stream()
                    .noneMatch(port -> port.name().equals(input.output())))) {
            throw new UpstreamException(UpstreamErrorCode.WORKFLOW_HTTP_INVALID);
        }
    }

    private static boolean readsOutputs(Step target, Step source) {
        Outcome condition = target
            .conditions()
            .getOrDefault(source.id(), Outcome.SUCCEEDED);
        return (condition == Outcome.SUCCEEDED ||
            ((source.kind() == Kind.GATE || source.kind() == Kind.APPROVAL) &&
                (condition == Outcome.TRUE || condition == Outcome.FALSE)) ||
            (source.kind().callsService() && condition == Outcome.FAILED));
    }

    private static UpstreamException invalidCall() {
        return new UpstreamException(UpstreamErrorCode.WORKFLOW_CALL_INVALID);
    }

    private static UpstreamException invalidDecision() {
        return new UpstreamException(UpstreamErrorCode.WORKFLOW_DECISION_INVALID);
    }

    private static boolean validConditions(Step step) {
        Map<String, Outcome> conditions = step.conditions();
        return (step.after().containsAll(conditions.keySet()) &&
            conditions
                .values()
                .stream()
                .allMatch(outcome ->
                        outcome != null &&
                        (step.kind().generic() ||
                            outcome == Outcome.SUCCEEDED ||
                            outcome == Outcome.TRUE ||
                            outcome == Outcome.FALSE)));
    }

    private static boolean validPosition(Position position) {
        return (position == null ||
            (withinCanvas(position.x()) && withinCanvas(position.y())));
    }

    private static boolean withinCanvas(Integer coordinate) {
        return coordinate != null && coordinate >= 0 && coordinate <= 12000;
    }

    private static UpstreamException invalid() {
        return new UpstreamException(UpstreamErrorCode.WORKFLOW_DEPENDENCY);
    }
}
