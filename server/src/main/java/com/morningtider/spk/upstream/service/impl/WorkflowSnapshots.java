package com.morningtider.spk.upstream.service.impl;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.morningtider.spk.build.service.BuildScriptValuesService;
import com.morningtider.spk.upstream.component.UpstreamWorkflowGraph;
import com.morningtider.spk.upstream.dto.UpstreamCandidateDto;
import com.morningtider.spk.upstream.dto.UpstreamProjectDto;
import com.morningtider.spk.upstream.dto.UpstreamWorkflowDto.Approval;
import com.morningtider.spk.upstream.dto.UpstreamWorkflowDto.Kind;
import com.morningtider.spk.upstream.dto.UpstreamWorkflowDto.Notification;
import com.morningtider.spk.upstream.dto.UpstreamWorkflowDto.Step;
import com.morningtider.spk.upstream.entity.UpstreamWorkflowDo;
import com.morningtider.spk.upstream.entity.UpstreamWorkflowRunDo;
import com.morningtider.spk.upstream.mapper.UpstreamWorkflowMapper;
import com.morningtider.spk.upstream.service.UpstreamProjectService;
import jakarta.annotation.Resource;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.stereotype.Component;

/**
 * 运行快照兼容读取和序列化。事务边界由编排服务统一管理。
 */
@Component
class WorkflowSnapshots {

    @Resource
    private UpstreamWorkflowMapper workflows;

    @Resource
    private UpstreamProjectService projects;

    @Resource
    private BuildScriptValuesService scriptValues;

    @Resource
    private ObjectMapper mapper;

    Map<String, JsonNode> outputs(Slot slot) {
        if (slot.outputs() != null) return slot.outputs();
        return slot.buildId() == null
            ? Map.of()
            : mapper.convertValue(scriptValues.outputs(slot.buildId()),
                  new TypeReference<Map<String, JsonNode>>() {});
    }

    List<String> artifactIds(Slot source) {
        if (source == null) return List.of();
        JsonNode group =
            source.outputs() == null
                ? null
                : source.outputs().get("artifactIds");
        if (group instanceof ArrayNode array) {
            List<String> ids = new ArrayList<>();
            for (JsonNode value : array) ids.add(value.asText());
            return List.copyOf(ids);
        }
        return source.artifactId() == null
            ? List.of()
            : List.of(source.artifactId());
    }

    Slot withArtifacts(Slot slot, List<String> artifacts) {
        if (artifacts.size() <= 1) return slot;
        Map<String, JsonNode> outputs = new LinkedHashMap<>(slot.outputs() == null ? Map.of() : slot.outputs());
        outputs.put("artifactIds", mapper.valueToTree(artifacts));
        return new Slot(slot.state(),
            artifacts.getFirst(),
            slot.buildId(),
            slot.message(),
            slot.attempts(),
            slot.readyAt(),
            slot.completedAt(),
            slot.log(),
            slot.decision(),
            outputs,
            slot.children());
    }

    UpstreamProjectDto project(String id) {
        return projects.read(id);
    }

    record EntrySnapshot(String name,
        List<String> roots,
        String id,
        String trigger,
        @JsonInclude(JsonInclude.Include.NON_NULL)
        Map<String, String> resourceInputs) {}

    record SourceSnapshot(UpstreamCandidateDto candidate,
        String repository,
        String credentialId,
        Map<String, JsonNode> parameters,
        String parentRunId,
        EntrySnapshot entry,
        List<Notification> failureNotifications,
        String workflowCreator) {}

    UpstreamCandidateDto candidate(UpstreamWorkflowRunDo run) {
        return source(run).candidate();
    }

    SourceSnapshot source(UpstreamWorkflowRunDo run) {
        JsonNode json = read(run.getCandidateJson(),
            new TypeReference<JsonNode>() {});
        if (!json.has("candidate")) {
            return new SourceSnapshot(mapper.convertValue(json, UpstreamCandidateDto.class),
                null,
                null,
                null,
                null,
                null,
                null,
                null);
        }
        return mapper.convertValue(json, SourceSnapshot.class);
    }

    List<Step> readSteps(String json) {
        return UpstreamWorkflowGraph.withDependencies(read(json, new TypeReference<List<Step>>() {}));
    }

    Step savedStep(String projectId, String stepId) {
        UpstreamWorkflowDo workflow = workflows.selectById(projectId);
        if (workflow == null || stepId == null) return null;
        return readSteps(workflow.getStepsJson())
            .stream()
            .filter(step -> stepId.equals(step.id()))
            .findFirst()
            .orElse(null);
    }

    String write(Object input) {
        try {
            return mapper.writeValueAsString(input);
        } catch (JsonProcessingException failure) {
            throw new IllegalStateException("无法序列化更新流程", failure);
        }
    }

    <T> T read(String json, TypeReference<T> type) {
        try {
            return mapper.readValue(json, type);
        } catch (JsonProcessingException failure) {
            throw new IllegalStateException("无法读取更新流程", failure);
        }
    }

    String runId(String projectId, String event) {
        return UUID.nameUUIDFromBytes((projectId + "\n" + event).getBytes(StandardCharsets.UTF_8)).toString();
    }

    Approval approvalConfiguration(Step step) {
        return step == null || step.settings() == null
            ? null
            : step.settings().approval();
    }

    String approvalAssignee(Step step, String creator) {
        if (step == null || step.kind() != Kind.APPROVAL) return null;
        Approval approval = approvalConfiguration(step);
        return approval != null &&
            approval.approver() != null &&
            !approval.approver().isBlank()
            ? approval.approver()
            : creator;
    }

    String workflowCreator(UpstreamWorkflowRunDo run) {
        SourceSnapshot snapshot = source(run);
        if (snapshot.workflowCreator() != null) return snapshot.workflowCreator();
        if (snapshot.parentRunId() != null ||
            !List.of("QUEUED", "RUNNING", "WAITING").contains(run.getState())) {
            return null;
        }
        return workflows.creator(run.getProjectId());
    }
}
