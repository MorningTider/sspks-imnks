package com.morningtider.spk.upstream.service.impl;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.IntNode;
import com.fasterxml.jackson.databind.node.NullNode;
import com.fasterxml.jackson.databind.node.TextNode;
import com.morningtider.spk.upstream.component.UpstreamWorkflowGraph;
import com.morningtider.spk.upstream.component.UpstreamWorkflowGraph.Binding;
import com.morningtider.spk.upstream.component.WorkflowMatrix;
import com.morningtider.spk.upstream.dto.UpstreamCandidateDto;
import com.morningtider.spk.upstream.dto.UpstreamWorkflowDto.FlowCall;
import com.morningtider.spk.upstream.dto.UpstreamWorkflowDto.Kind;
import com.morningtider.spk.upstream.dto.UpstreamWorkflowDto.Step;
import com.morningtider.spk.upstream.entity.UpstreamWorkflowRunDo;
import com.morningtider.spk.upstream.exception.UpstreamErrorCode;
import com.morningtider.spk.upstream.exception.UpstreamException;
import com.morningtider.spk.upstream.mapper.UpstreamWorkflowMapper;
import com.morningtider.spk.upstream.mapper.UpstreamWorkflowRunMapper;
import com.morningtider.spk.upstream.service.impl.WorkflowSnapshots.SourceSnapshot;
import jakarta.annotation.Resource;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.springframework.stereotype.Component;

/**
 * 子流程调用、等待和输出收集。事务边界由编排服务统一管理。
 */
@Component
class WorkflowChildren {

    private static final int MAX_ITERATIONS = 256;

    @Resource
    private WorkflowMatrix matrix;

    @Resource
    private UpstreamWorkflowMapper workflows;

    @Resource
    private UpstreamWorkflowRunMapper runs;

    @Resource
    private ObjectMapper mapper;

    @Resource
    private WorkflowDefinitions flowDefinitions;

    @Resource
    private WorkflowStateStore flowStateStore;

    @Resource
    private WorkflowSnapshots flowSnapshots;

    Slot invoke(UpstreamWorkflowRunDo run,
        Step step,
        Map<String, Slot> nodes,
        Slot slot) {
        FlowCall call = step.call();
        JsonNode argument =
            call.input() == null
                ? call.argument()
                : flowSnapshots
                      .outputs(nodes.get(call.input().stepId()))
                      .get(call.input().output());
        if (argument == null) argument = NullNode.instance;
        boolean each = step.kind() == Kind.FOR_EACH;
        if (each && (!argument.isArray() || argument.size() > MAX_ITERATIONS)) {
            throw new UpstreamException(UpstreamErrorCode.WORKFLOW_ITERATION_LIMIT);
        }
        int count = each ? argument.size() : call.times();
        List<String> prior =
            slot.children() == null ? List.of() : slot.children();
        List<String> ids = new ArrayList<>(prior);
        List<String> attempt = new ArrayList<>(count);
        Set<String> candidates = new LinkedHashSet<>(prior);
        for (int index = 0; index < count; index++) {
            String id = flowSnapshots.runId(run.getId(),
                step.id() + "/" + slot.attempts() + "/" + index);
            attempt.add(id);
            candidates.add(id);
        }
        Map<String, UpstreamWorkflowRunDo> existing = new LinkedHashMap<>();
        if (!candidates.isEmpty()) {
            for (UpstreamWorkflowRunDo child : runs.selectByIds(candidates))
                existing.put(child.getId(), child);
        }
        List<JsonNode> results = new ArrayList<>();
        List<Integer> missing = new ArrayList<>();
        int pending = 0;
        boolean failed = false;
        for (int index = 0; index < count; index++) {
            String id = attempt.get(index);
            UpstreamWorkflowRunDo child = existing.get(id);
            UpstreamWorkflowRunDo earlier =
                index < prior.size() ? existing.get(prior.get(index)) : null;
            if (child == null &&
                earlier != null &&
                !"FAILED".equals(earlier.getState())) {
                child = earlier;
            }
            if (child == null) {
                missing.add(index);
                continue;
            }
            rememberChild(ids, index, child.getId());
            switch (child.getState()) {
                case "SUCCEEDED" -> results.add(childOutput(child, call));
                case "FAILED" -> failed = true;
                default -> pending++;
            }
        }
        if (failed) {
            return slot.invocation(pending > 0 ? "WAITING" : "FAILED",
                "有子流水线执行失败。",
                ids,
                null);
        }
        boolean stop =
            call.untilTrue() &&
            !results.isEmpty() &&
            results.getLast().asBoolean(false);
        if (results.size() == count || stop) {
            if (call.projectId() == null && call.untilTrue() && !stop) {
                return slot.invocation("FAILED",
                    "循环达到次数上限，结束条件仍未满足。",
                    ids,
                    Map.of("results", mapper.valueToTree(results)));
            }
            JsonNode output =
                step.kind() == Kind.CALL
                    ? results.getFirst()
                    : mapper.valueToTree(results);
            if (flowSnapshots
                    .write(output)
                    .getBytes(StandardCharsets.UTF_8)
                    .length >
                64 * 1024) {
                return slot.invocation("FAILED",
                    UpstreamErrorCode.WORKFLOW_ITERATION_LIMIT.getMessage(),
                    ids,
                    null);
            }
            Map<String, JsonNode> values = new LinkedHashMap<>();
            values.put(step.kind() == Kind.CALL ? "result" : "results", output);
            Step verifier = step.loopVerification();
            if (verifier != null) {
                Set<String> artifacts = new LinkedHashSet<>();
                for (String id : ids) {
                    UpstreamWorkflowRunDo child = existing.get(id);
                    List<Binding> graph = UpstreamWorkflowGraph.resolve(flowSnapshots.readSteps(child.getStepsJson()));
                    Slot checked = flowStateStore
                        .nodes(child, graph)
                        .get(verifier.id());
                    if (!checked.succeeded() ||
                        checked.artifactId() == null ||
                        !artifacts.add(checked.artifactId())) {
                        throw new UpstreamException(UpstreamErrorCode.WORKFLOW_INCOMPATIBLE);
                    }
                }
                if (artifacts.size() != count || artifacts.isEmpty()) throw flowDefinitions.invalidCall();
                if (step.spkMatrix()) {
                    values.put("targets",
                        matrix.collect(run, step, ids, List.copyOf(artifacts)));
                }
                values.put("artifactIds", mapper.valueToTree(artifacts));
                values.put("artifactId",
                    TextNode.valueOf(artifacts.iterator().next()));
            }
            return slot.invocation("SUCCEEDED",
                "已完成 " + results.size() + " 次子流水线运行。",
                ids,
                values);
        }
        int limit = Math.min(missing.size(), call.concurrency() - pending);
        for (int offset = 0; offset < limit; offset++) {
            int index = missing.get(offset);
            Map<String, JsonNode> parameters = new LinkedHashMap<>();
            parameters.put("input", each ? argument.get(index) : argument);
            parameters.put("item",
                each ? argument.get(index) : NullNode.instance);
            parameters.put("index", IntNode.valueOf(index));
            parameters.put("count", IntNode.valueOf(count));
            parameters.put("previous",
                !each && !results.isEmpty()
                    ? results.getLast()
                    : NullNode.instance);
            String id = attempt.get(index);
            enqueueChild(run, call, id, parameters);
            rememberChild(ids, index, id);
        }
        return slot.invocation("WAITING",
            "已完成 " + results.size() + " / " + count + " 次。",
            ids,
            null);
    }

    private void rememberChild(List<String> ids, int index, String id) {
        if (index == ids.size()) ids.add(id);
        else ids.set(index, id);
    }

    private void enqueueChild(UpstreamWorkflowRunDo parent,
        FlowCall call,
        String id,
        Map<String, JsonNode> parameters) {
        UpstreamWorkflowRunDo child = new UpstreamWorkflowRunDo();
        child.setId(id);
        child.setProjectId(parent.getProjectId());
        child.setRevision(call.revision());
        child.setStepsJson(flowSnapshots.write(call.steps()));
        SourceSnapshot parentSource = flowSnapshots.source(parent);
        boolean inline = call.projectId() == null;
        child.setCandidateJson(flowSnapshots.write(new SourceSnapshot(inline
                        ? parentSource.candidate()
                        : UpstreamCandidateDto.workspace(),
                    inline ? parentSource.repository() : "",
                    inline ? parentSource.credentialId() : null,
                    parameters,
                    parent.getId(),
                    null,
                    null,
                    inline
                        ? flowSnapshots.workflowCreator(parent)
                        : workflows.creator(call.projectId()))));
        child.setState("QUEUED");
        child.setCreatedAt(System.currentTimeMillis());
        child.setAvailableAt(child.getCreatedAt());
        if (runs.enqueue(child) == 0 && runs.selectById(id) == null) {
            throw new UpstreamException(UpstreamErrorCode.WORKFLOW_CANCEL_CONFLICT);
        }
    }

    private JsonNode childOutput(UpstreamWorkflowRunDo child, FlowCall call) {
        if (call.output() == null) return NullNode.instance;
        List<Binding> graph = UpstreamWorkflowGraph.resolve(flowSnapshots.readSteps(child.getStepsJson()));
        Slot exporter = flowStateStore
            .nodes(child, graph)
            .get(call.output().stepId());
        return flowSnapshots
            .outputs(exporter)
            .getOrDefault(call.output().output(), NullNode.instance);
    }
}
