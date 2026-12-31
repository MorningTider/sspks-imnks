package com.morningtider.spk.artifact.component;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.morningtider.spk.acceptance.service.AcceptanceService;
import com.morningtider.spk.artifact.dto.SpkArtifactDto;
import com.morningtider.spk.artifact.entity.SpkOriginDo;
import com.morningtider.spk.artifact.exception.ArtifactErrorCode;
import com.morningtider.spk.artifact.exception.ArtifactException;
import com.morningtider.spk.artifact.mapper.SpkSourceMapper;
import com.morningtider.spk.common.component.ServiceException;
import com.morningtider.spk.upstream.component.UpstreamWorkflowGraph;
import com.morningtider.spk.upstream.component.UpstreamWorkflowGraph.Binding;
import com.morningtider.spk.upstream.dto.UpstreamWorkflowDto.Kind;
import com.morningtider.spk.upstream.dto.UpstreamWorkflowDto.Step;
import com.morningtider.spk.upstream.entity.UpstreamWorkflowRunDo;
import com.morningtider.spk.upstream.mapper.UpstreamWorkflowRunMapper;
import jakarta.annotation.Resource;
import java.util.List;
import org.springframework.context.annotation.Lazy;
import org.springframework.stereotype.Component;

/**
 * 保护从回传到首次发布的整个阶段。管理员按钮、自动发布和渠道分配均不能替代实机验收。
 */
@Component
public class SpkAcceptanceRelease {

    @Resource
    private SpkSourceMapper sources;

    @Resource
    private UpstreamWorkflowRunMapper runs;

    @Resource
    private ObjectMapper json;

    @Resource
    @Lazy
    private AcceptanceService acceptance;

    /**
     * 在构建回传事务内按任务绑定草稿，避免轮询尚未入队时被手动提前发布。
     *
     * @param source 首次或重复入库的实际构建来源
     */
    public void bindBuild(SpkOriginDo source) {
        if (source.getRunId() == null || source.getTaskId() == null) return;
        String runId = source.getRunId();
        UpstreamWorkflowRunDo run = runs.selectById(runId);
        if (run == null || !run.getStepsJson().contains("DEVICE_ACCEPTANCE")) return;
        JsonNode nodes = nodes(runId);
        boolean hasBinding = false;
        for (JsonNode slot : nodes) {
            if (source.getTaskId().equals(slot.path("buildId").asText(null))) hasBinding = true;
        }
        for (Binding gate : gates(run)) {
            String task = nodes.path(gate.draft()).path("buildId").asText(null);
            if (source.getTaskId().equals(task) ||
                (!hasBinding && source.getTaskId().equals(run.getBuildId()))) {
                sources.rememberAcceptance(source.getArtifactId(), runId);
                return;
            }
        }
    }

    /**
     * 首次审批或公开发布必须提供本次运行的有效验收记录。
     *
     * @param artifact 待审批或发布的制品
     * @param runId 流水线标识，其他渠道为空
     */
    public void requireWorkflow(SpkArtifactDto artifact, String runId) {
        if (restricted(artifact)) verify(artifact.getId(), runId, false);
    }

    /**
     * 显式要求实机证据时，即使没有绑定验收节点也必须拦截。
     *
     * @param id 目标制品
     * @param runId 待发布的流水线运行
     * @param preview 预览允许展示已完成运行的有效记录
     * @return 本次运行具有适用且有效的实机证据
     */
    public boolean devicePassed(String id, String runId, boolean preview) {
        if (runId == null || !runId.equals(sources.latestAcceptance(id))) return false;
        try {
            UpstreamWorkflowRunDo run = runs.selectById(runId);
            verify(id,
                runId,
                preview && run != null && "SUCCEEDED".equals(run.getState()));
            return true;
        } catch (ServiceException invalid) {
            return false;
        }
    }

    /**
     * 允许完成验收但尚未公开的制品在证据有效期内进入私有渠道。
     *
     * @param artifact 渠道候选
     */
    public void requireChannel(SpkArtifactDto artifact) {
        if (!restricted(artifact)) return;
        try {
            verify(artifact.getId(),
                sources.latestAcceptance(artifact.getId()),
                true);
        } catch (ServiceException invalid) {
            throw new ArtifactException(ArtifactErrorCode.SPK_ACCEPTANCE_REQUIRED,
                invalid);
        }
    }

    private boolean restricted(SpkArtifactDto artifact) {
        return (!"PUBLISHED".equals(artifact.getState()) &&
            sources.requiresAcceptance(artifact.getId()));
    }

    private void verify(String id, String runId, boolean completed) {
        if (runId == null) throw denied();
        UpstreamWorkflowRunDo run = runs.selectById(runId);
        if (run == null || runs.cancellation(runId) != null) throw denied();
        JsonNode nodes = nodes(runId);
        boolean found = false;
        for (Binding gate : gates(run)) {
            Step step = gate.step();
            JsonNode draft = nodes.path(gate.draft());
            if (step.targetArchitecture() != null) {
                boolean matches = false;
                for (JsonNode target : draft.path("outputs").path("targets")) {
                    if (id.equals(target.path("artifactId").asText(null)) &&
                        step
                            .targetArchitecture()
                            .equals(target.path("architecture").asText(null))) matches = true;
                }
                if (!matches) continue;
                if (!"SUCCEEDED".equals(draft.path("state").asText())) throw denied();
            } else {
                if (!id.equals(draft.path("artifactId").asText(null))) continue;
                requireSuccess(draft, id);
                requireSuccess(nodes.path(step.input()), id);
            }
            requireSuccess(nodes.path(step.id()), id);
            if (completed) acceptance.requireCompleted(runId,
                step.id(),
                id,
                step.value());
            else acceptance.requirePassed(runId, step.id(), id, step.value());
            found = true;
        }
        if (!found) throw denied();
    }

    private void requireSuccess(JsonNode node, String id) {
        if (!"SUCCEEDED".equals(node.path("state").asText()) ||
            !id.equals(node.path("artifactId").asText(null))) throw denied();
    }

    private List<Binding> gates(UpstreamWorkflowRunDo run) {
        try {
            List<Step> steps = json.readValue(run.getStepsJson(),
                new TypeReference<List<Step>>() {});
            return UpstreamWorkflowGraph.resolve(UpstreamWorkflowGraph.withDependencies(steps))
                .stream()
                .filter(binding -> binding.step().kind() == Kind.DEVICE_ACCEPTANCE)
                .toList();
        } catch (JsonProcessingException invalid) {
            throw new ArtifactException(ArtifactErrorCode.SPK_ACCEPTANCE_REQUIRED,
                invalid);
        }
    }

    private JsonNode nodes(String runId) {
        String runtime = runs.runtime(runId);
        if (runtime == null) throw denied();
        try {
            return json.readTree(runtime);
        } catch (JsonProcessingException invalid) {
            throw new ArtifactException(ArtifactErrorCode.SPK_ACCEPTANCE_REQUIRED,
                invalid);
        }
    }

    private ArtifactException denied() {
        return new ArtifactException(ArtifactErrorCode.SPK_ACCEPTANCE_REQUIRED);
    }
}
