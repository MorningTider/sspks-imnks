package com.morningtider.spk.upstream.component;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.morningtider.spk.artifact.entity.SpkArtifactDo;
import com.morningtider.spk.artifact.entity.SpkOriginDo;
import com.morningtider.spk.artifact.mapper.SpkArtifactMapper;
import com.morningtider.spk.artifact.mapper.SpkMatrixMapper;
import com.morningtider.spk.artifact.mapper.SpkMatrixMapper.Scope;
import com.morningtider.spk.artifact.mapper.SpkSourceMapper;
import com.morningtider.spk.artifact.support.DsmTarget;
import com.morningtider.spk.artifact.support.SpkArchitecture;
import com.morningtider.spk.artifact.support.SpkVersion;
import com.morningtider.spk.build.dto.BuildPipelineDto;
import com.morningtider.spk.build.support.BuildPackageInfo;
import com.morningtider.spk.upstream.dto.UpstreamWorkflowDto.Kind;
import com.morningtider.spk.upstream.dto.UpstreamWorkflowDto.Step;
import com.morningtider.spk.upstream.dto.UpstreamWorkflowDto.Variant;
import com.morningtider.spk.upstream.entity.UpstreamWorkflowRunDo;
import com.morningtider.spk.upstream.exception.UpstreamErrorCode;
import com.morningtider.spk.upstream.exception.UpstreamException;
import com.morningtider.spk.upstream.mapper.UpstreamWorkflowRunMapper;
import jakarta.annotation.Resource;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * 显式多架构循环共用上游快照，按目标顺序收集通过静态验证的制品。
 * 制品入库即锁定完整目标集合，只有父运行的审批和发布事务可首次晋级。
 */
@Component
public class WorkflowMatrix {

    @Resource
    private SpkMatrixMapper matrix;

    @Resource
    private SpkSourceMapper sources;

    @Resource
    private UpstreamWorkflowRunMapper runs;

    @Resource
    private SpkArtifactMapper artifacts;

    @Resource
    private ObjectMapper json;

    /**
     * 读取多架构目标，拒绝以脚本结果在运行中缩减范围。
     *
     * @param step 显式矩阵循环
     * @return 固定目标顺序
     */
    public static List<String> targets(Step step) {
        if (!step.spkMatrix() ||
            step.call() == null ||
            step.call().input() != null ||
            step.call().argument() == null ||
            !step.call().argument().isArray() ||
            step.call().argument().size() < 2 ||
            step.call().argument().size() > 16 ||
            step.loopVerification() == null) throw invalid();
        List<String> targets = new ArrayList<>();
        for (JsonNode arg : step.call().argument()) {
            String arch = arg.asText();
            if (!arg.isTextual() ||
                !SpkArchitecture.validTarget(arch) ||
                SpkArchitecture.buildPlatform(arch) == null ||
                targets.contains(arch)) throw invalid();
            targets.add(arch);
        }
        return targets;
    }

    /**
     * 核对组包配方的包名、版本来源及目标互斥性。
     *
     * @param step 父流程矩阵
     * @param pipelines 本项目的组包修订
     */
    public static void validate(Step step, List<BuildPipelineDto> pipelines) {
        List<String> expected = targets(step);
        List<Step> packers = step
            .call()
            .steps()
            .stream()
            .filter(s -> s.kind() == Kind.PACKAGE_SPK)
            .toList();
        if (packers.size() != 1 || packers.getFirst().settings() == null) throw invalid();
        Step pack = packers.getFirst();
        String name = null;
        String version = null;
        List<String> arches = new ArrayList<>();
        for (Variant variant : pack.settings().variants()) {
            BuildPipelineDto recipe = pipelines
                .stream()
                .filter(r -> r.id().equals(variant.revision()))
                .findFirst()
                .orElseThrow(WorkflowMatrix::invalid);
            Map<String, String> fields = BuildPackageInfo.inspect(recipe.packageInfo());
            String next = fields.get("package");
            String base = fields.get("version");
            if (next == null ||
                base == null ||
                (name != null && !name.equals(next)) ||
                (!Boolean.TRUE.equals(pack.versionFromTag()) &&
                    (!SpkVersion.isNumeric(base) ||
                        (version != null && !version.equals(base))))) throw invalid();
            architecture(variant.architecture(), fields.get("arch"), arches);
            name = next;
            version = base;
        }
        if (arches.size() != expected.size()) throw invalid();
    }

    private static void architecture(String target,
        String declaration,
        List<String> others) {
        if (declaration == null ||
            !SpkArchitecture.accepts(declaration, target) ||
            !Objects.equals(SpkArchitecture.buildPlatform(target),
                SpkArchitecture.buildPlatform(declaration)) ||
            others
                .stream()
                .anyMatch(arch -> SpkArchitecture.overlaps(arch, declaration))) throw invalid();
        others.add(declaration);
    }

    /**
     * 在 Worker 首次回传时建立约束，避免尚未等到其他架构时单独发布。
     *
     * @param source 真实入库记录
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public void bind(SpkOriginDo source) {
        if (source.getRunId() == null || source.getTaskId() == null) return;
        UpstreamWorkflowRunDo parent = matrix.parent(source.getRunId());
        if (parent == null) return;
        List<Step> graph = steps(parent);
        JsonNode nodes = runtime(parent.getId());
        for (Step step : graph) {
            JsonNode children = nodes.path(step.id()).path("children");
            for (int i = 0; i < children.size(); i++) {
                if (!source.getRunId().equals(children.get(i).asText())) continue;
                if (!step.spkMatrix()) return;
                List<String> targets = targets(step);
                if (i >= targets.size()) throw incomplete();
                Scope scope = new Scope(source.getArtifactId(),
                    parent.getProjectId(),
                    targets.get(i),
                    key(targets),
                    null,
                    null);
                matrix.remember(scope);
                requireScope(source.getArtifactId(),
                    parent.getProjectId(),
                    targets,
                    i);
                if (graph
                        .stream()
                        .anyMatch(item ->
                                item.kind() == Kind.DEVICE_ACCEPTANCE &&
                                step.id().equals(item.input()))) {
                    sources.rememberAcceptance(source.getArtifactId(),
                        parent.getId());
                }
                return;
            }
        }
        throw incomplete();
    }

    private void requireScope(String id,
        String project,
        List<String> targets,
        int index) {
        Scope current = matrix.scope(id);
        if (current == null ||
            !project.equals(current.projectId()) ||
            !targets.get(index).equals(current.architecture()) ||
            !key(targets).equals(current.targetsJson())) throw incomplete();
    }

    private String key(List<String> targets) {
        return json.valueToTree(targets.stream().sorted().toList()).toString();
    }

    /**
     * 子运行全部成功后核对实际回传制品，不采用脚本声明的身份。
     *
     * @param parent 本次运行
     * @param step 多架构循环
     * @param children 每项对应的成功子运行
     * @param ids 全部通过静态验证的制品
     * @return 可直接关联架构、子运行和校验目标的有序结果
     */
    public ArrayNode collect(UpstreamWorkflowRunDo parent,
        Step step,
        List<String> children,
        List<String> ids) {
        List<String> targets = targets(step);
        if (children.size() != targets.size() ||
            ids.size() != targets.size() ||
            new HashSet<>(ids).size() != ids.size()) throw incomplete();
        Step check = step.loopVerification();
        String model =
            check.settings() == null || check.settings().checks() == null
                ? null
                : check.settings().checks().targetModel();
        String name = null;
        String version = null;
        ArrayNode output = json.createArrayNode();
        List<String> arches = new ArrayList<>();
        for (int i = 0; i < ids.size(); i++) {
            String id = ids.get(i);
            String arch = targets.get(i);
            String childId = children.get(i);
            UpstreamWorkflowRunDo child = runs.selectById(childId);
            if (child == null ||
                !parent.getProjectId().equals(child.getProjectId()) ||
                !step.call().revision().equals(child.getRevision()) ||
                !"SUCCEEDED".equals(child.getState())) throw incomplete();
            JsonNode candidate = read(child.getCandidateJson());
            JsonNode verifier = runtime(childId).path(check.id());
            if (!parent
                    .getId()
                    .equals(candidate.path("parentRunId").asText()) ||
                !arch.equals(candidate.path("parameters").path("item").asText()) ||
                !id.equals(verifier.path("artifactId").asText()) ||
                !"SUCCEEDED".equals(verifier.path("state").asText())) throw incomplete();
            requireScope(id, parent.getProjectId(), targets, i);
            SpkArtifactDo pkg = artifacts.selectById(id);
            if (pkg == null ||
                !Set.of("DRAFT", "APPROVED", "PUBLISHED").contains(pkg.getState()) ||
                !SpkVersion.isNumeric(pkg.getVersion()) ||
                (name != null &&
                    (!name.equals(pkg.getPackageId()) ||
                        !version.equals(pkg.getVersion())))) throw incomplete();
            architecture(arch, pkg.getArch(), arches);
            name = pkg.getPackageId();
            version = pkg.getVersion();
            DsmTarget device = DsmTarget.workflow(arch, model);
            if (device == null) throw incomplete();
            output
                .addObject()
                .put("architecture", arch)
                .put("artifactId", id)
                .put("childRunId", childId)
                .put("verifierId", check.id())
                .put("firmware", check.value())
                .put("model", device.unique());
        }
        return output;
    }

    /**
     * 复核本次父运行已完成的全部子运行，在审批或发布事务内授权整组操作。
     *
     * @param runId 父流程运行
     * @param ids 本次审批或发布的制品集合
     * @param release 是否为发布操作
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public void authorize(String runId, List<String> ids, boolean release) {
        if (ids
                .stream()
                .noneMatch(id -> matrix.scope(id) != null && !matrix.published(id))) return;
        UpstreamWorkflowRunDo parent = runs.selectById(runId);
        if (parent == null ||
            runs.cancellation(runId) != null ||
            !Set.of("RUNNING", "WAITING", "QUEUED").contains(parent.getState())) throw incomplete();
        JsonNode nodes = runtime(runId);
        for (Step step : steps(parent)) {
            if (!step.spkMatrix()) continue;
            JsonNode node = nodes.path(step.id());
            if (!"SUCCEEDED".equals(node.path("state").asText()) ||
                !json
                    .valueToTree(ids)
                    .equals(node.path("outputs").path("artifactIds"))) continue;
            List<String> children = json.convertValue(node.path("children"),
                new TypeReference<List<String>>() {});
            ArrayNode targets = collect(parent, step, children, ids);
            if (!targets.equals(node.path("outputs").path("targets"))) throw incomplete();
            for (String id : ids) {
                if (release && !runId.equals(matrix.scope(id).approvedRun())) throw incomplete();
                matrix.grant(id, runId, release);
            }
            return;
        }
        throw incomplete();
    }

    /**
     * 拒绝单制品按钮和未按矩阵执行的其他运行。已经公开过的包可以继续下架、回退。
     *
     * @param id 制品标识
     * @param runId 工作流调用方提供的运行标识
     * @param release 是否发布
     */
    public void requireGrant(String id, String runId, boolean release) {
        Scope scope = matrix.scope(id);
        if (scope != null &&
            !matrix.published(id) &&
            (runId == null ||
                !runId.equals(release ? scope.releasedRun() : scope.approvedRun()))) throw incomplete();
    }

    /**
     * 未公开的私有渠道候选需要保持整组已批，并逐包复核来源和实机证据。
     *
     * @param id 设备对应的候选制品
     * @return 同一批次的完整制品清单，普通包仅返回自身
     */
    public List<String> channel(String id) {
        Scope scope = matrix.scope(id);
        if (scope == null || matrix.published(id)) return List.of(id);
        if (scope.approvedRun() == null) throw incomplete();
        UpstreamWorkflowRunDo parent = runs.selectById(scope.approvedRun());
        if (parent == null ||
            !"SUCCEEDED".equals(parent.getState()) ||
            runs.cancellation(parent.getId()) != null) throw incomplete();
        JsonNode nodes = runtime(parent.getId());
        for (Step step : steps(parent)) {
            if (!step.spkMatrix()) continue;
            JsonNode node = nodes.path(step.id());
            if (!"SUCCEEDED".equals(node.path("state").asText())) continue;
            List<String> ids = json.convertValue(node.path("outputs").path("artifactIds"),
                new TypeReference<List<String>>() {});
            if (!ids.contains(id)) continue;
            for (String member : ids) {
                Scope other = matrix.scope(member);
                SpkArtifactDo pkg = artifacts.selectById(member);
                if (other == null ||
                    !scope.approvedRun().equals(other.approvedRun()) ||
                    pkg == null ||
                    !Set.of("APPROVED", "PUBLISHED").contains(pkg.getState())) throw incomplete();
            }
            return ids;
        }
        throw incomplete();
    }

    private JsonNode runtime(String runId) {
        return read(runs.runtime(runId));
    }

    private JsonNode read(String value) {
        if (value == null) throw incomplete();
        try {
            return json.readTree(value);
        } catch (JsonProcessingException e) {
            throw new UpstreamException(UpstreamErrorCode.WORKFLOW_MATRIX_INCOMPLETE,
                e);
        }
    }

    private List<Step> steps(UpstreamWorkflowRunDo run) {
        try {
            return json.readValue(run.getStepsJson(),
                new TypeReference<List<Step>>() {});
        } catch (JsonProcessingException e) {
            throw new UpstreamException(UpstreamErrorCode.WORKFLOW_MATRIX_INCOMPLETE,
                e);
        }
    }

    private static UpstreamException invalid() {
        return new UpstreamException(UpstreamErrorCode.WORKFLOW_MATRIX_INVALID);
    }

    private static UpstreamException incomplete() {
        return new UpstreamException(UpstreamErrorCode.WORKFLOW_MATRIX_INCOMPLETE);
    }
}
