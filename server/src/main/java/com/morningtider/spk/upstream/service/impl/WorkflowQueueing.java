package com.morningtider.spk.upstream.service.impl;

import com.fasterxml.jackson.databind.JsonNode;
import com.morningtider.spk.platform.mapper.DeliveryHealthMapper;
import com.morningtider.spk.upstream.dto.UpstreamAssetDto;
import com.morningtider.spk.upstream.dto.UpstreamCandidateDto;
import com.morningtider.spk.upstream.dto.UpstreamCheckDto;
import com.morningtider.spk.upstream.dto.UpstreamWorkflowDto.Kind;
import com.morningtider.spk.upstream.dto.UpstreamWorkflowDto.Step;
import com.morningtider.spk.upstream.dto.UpstreamWorkflowDto.ValueInput;
import com.morningtider.spk.upstream.dto.UpstreamWorkflowEntryDto;
import com.morningtider.spk.upstream.entity.ReleaseStatusDo;
import com.morningtider.spk.upstream.entity.UpstreamWorkflowDo;
import com.morningtider.spk.upstream.entity.UpstreamWorkflowRunDo;
import com.morningtider.spk.upstream.exception.UpstreamErrorCode;
import com.morningtider.spk.upstream.exception.UpstreamException;
import com.morningtider.spk.upstream.mapper.ReleaseTrackingMapper;
import com.morningtider.spk.upstream.mapper.UpstreamWorkflowMapper;
import com.morningtider.spk.upstream.mapper.UpstreamWorkflowRunMapper;
import com.morningtider.spk.upstream.service.UpstreamResourceService;
import com.morningtider.spk.upstream.service.WorkflowNotificationService;
import com.morningtider.spk.upstream.service.impl.WorkflowSnapshots.EntrySnapshot;
import com.morningtider.spk.upstream.service.impl.WorkflowSnapshots.SourceSnapshot;
import jakarta.annotation.Resource;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.UUID;
import org.springframework.stereotype.Component;

/**
 * 不可变输入与入队幂等控制。事务边界由编排服务统一管理。
 */
@Component
class WorkflowQueueing {

    @Resource
    private DeliveryHealthMapper delivery;

    @Resource
    private ReleaseTrackingMapper tracking;

    boolean withdrawn(String project) {
        ReleaseStatusDo state = tracking.find(project);
        return state != null && "WITHDRAWN".equals(state.status());
    }

    @Resource
    private UpstreamWorkflowMapper workflows;

    @Resource
    private WorkflowNotificationService notifications;

    @Resource
    private UpstreamWorkflowRunMapper runs;

    @Resource
    private WorkflowAdaptation adaptation;

    @Resource
    private WorkflowSnapshots flowSnapshots;

    @Resource
    private UpstreamResourceService reusableResources;

    private record Inputs(String steps, Map<String, String> parameters) {}

    // 已编译步骤按依赖排序，沿用运行时的入口可达规则。未选中的分支不查资源库。
    static Set<String> reachable(List<Step> steps,
        UpstreamWorkflowEntryDto entry) {
        Set<String> selected = new HashSet<>();
        boolean scoped = entry != null && !entry.roots().isEmpty();
        if (scoped) selected.addAll(entry.roots());
        for (Step step : steps) {
            if (scoped &&
                !selected.contains(step.id()) &&
                step.after().stream().noneMatch(selected::contains)) continue;
            selected.add(step.id());
        }
        return selected;
    }

    private Set<String> following(List<Step> steps,
        UpstreamWorkflowEntryDto entry) {
        Set<String> selected = reachable(steps, entry);
        Set<String> following = new HashSet<>();
        for (Step step : steps) {
            if (!selected.contains(step.id())) continue;
            if (step.kind() == Kind.RESOURCE &&
                step.settings() != null &&
                step.settings().resource() != null &&
                Boolean.TRUE.equals(step.settings().resource().followLatest())) {
                following.add(step.id());
            }
        }
        return following;
    }

    boolean followsResource(UpstreamWorkflowDo workflow,
        UpstreamWorkflowEntryDto entry) {
        return !following(flowSnapshots.readSteps(workflow.getStepsJson()),
            entry).isEmpty();
    }

    // 仅在顶层新运行入队时固定输入。执行、补试和子流程都读取该次运行的快照。
    private Inputs resolveInputs(UpstreamWorkflowDo workflow,
        UpstreamWorkflowEntryDto entry) {
        List<Step> steps = flowSnapshots.readSteps(workflow.getStepsJson());
        Set<String> selected = following(steps, entry);
        if (selected.isEmpty()) return new Inputs(workflow.getStepsJson(),
            null);
        Map<String, String> parameters = new TreeMap<>();
        List<Step> fixed = steps
            .stream()
            .map(step -> {
                if (!selected.contains(step.id())) return step;
                Step resolved = reusableResources.resolveFollowing(step);
                // 节点标识不含点号。只比较实际取件参数与文件摘要，资源改名不会触发下载。
                for (ValueInput input : resolved.values().inputs()) {
                    parameters.put(step.id() + "." + input.name(),
                        input.literal().asText());
                }
                parameters.put(step.id() + ".sha256",
                    resolved.settings().resource().sha256());
                return resolved;
            })
            .toList();
        return new Inputs(flowSnapshots.write(fixed), parameters);
    }

    UpstreamWorkflowRunDo enqueue(UpstreamWorkflowDo workflow,
        UpstreamCheckDto checked,
        String executionId,
        UpstreamWorkflowEntryDto entry,
        String trigger) {
        return enqueueRun(workflow, checked, executionId, entry, trigger).run();
    }

    record EnqueuedRun(UpstreamWorkflowRunDo run,
        boolean created,
        boolean tagSkipped) {}

    EnqueuedRun enqueueRun(UpstreamWorkflowDo workflow,
        UpstreamCheckDto checked,
        String executionId,
        UpstreamWorkflowEntryDto entry,
        String trigger) {
        return enqueueRun(workflow, checked, executionId, entry, trigger, null);
    }

    EnqueuedRun enqueueRun(UpstreamWorkflowDo workflow,
        UpstreamCheckDto checked,
        String executionId,
        UpstreamWorkflowEntryDto entry,
        String trigger,
        Map<String, JsonNode> parameters) {
        UpstreamCandidateDto candidate = checked.candidate();
        if (executionId != null) {
            UpstreamWorkflowRunDo prior = runs.selectById(executionId);
            if (prior != null) return new EnqueuedRun(prior, false, false);
        }
        ReleaseStatusDo state = ReleaseTracking.tracks(candidate.source())
            ? tracking.find(workflow.getProjectId())
            : null;
        if (state != null && state.checkedAt() == null) state = null;
        if (state != null &&
            (candidate.commitSha() == null ||
                !ReleaseTracking.identity(candidate).equals(state.identityKey()) ||
                "WITHDRAWN".equals(state.status()))) {
            throw new UpstreamException(UpstreamErrorCode.WORKFLOW_CANDIDATE_HELD);
        }
        boolean reissue = state != null && state.reissue();
        boolean rebuild = false;
        if (reissue) {
            List<Step> steps = flowSnapshots.readSteps(workflow.getStepsJson());
            Set<String> reachable = reachable(steps, entry);
            rebuild = ReleaseTracking.verifiedBuild(steps
                    .stream()
                    .filter(step -> reachable.contains(step.id()))
                    .toList());
        }
        Inputs inputs = resolveInputs(workflow, entry);
        String resourceInputs =
            inputs.parameters() == null
                ? null
                : flowSnapshots.write(inputs.parameters());
        // 先按仓库和入口查已处理版本，避免仅编辑流程就重复适配工具链和下载源码。
        if (executionId == null &&
            "CRON".equals(trigger) &&
            candidate.ref() != null) {
            boolean tag = List.of("RELEASE", "TAG", "LATEST_TAG").contains(candidate.source());
            if (!tag || workflows.tagOnly(workflow.getProjectId())) {
                String previous = rebuild
                    ? tracking.matched(state,
                          entry == null ? null : entry.id(),
                          resourceInputs)
                    : runs.existingVersionRun(workflow.getProjectId(),
                          entry == null ? null : entry.id(),
                          checked.repository(),
                          candidate.ref(),
                          tag ? null : candidate.commitSha(),
                          candidate.source(),
                          resourceInputs);
                if (previous != null) return new EnqueuedRun(runs.selectById(previous),
                    false,
                    tag);
            }
        }
        if (delivery.held(workflow.getProjectId())) throw new UpstreamException(UpstreamErrorCode.WORKFLOW_CANDIDATE_HELD);
        UpstreamCandidateDto pinned = pin(candidate);
        String candidateJson = flowSnapshots.write(pinned);
        String identity =
            resourceInputs == null
                ? candidateJson
                : candidateJson + "\n" + resourceInputs;
        if (rebuild) identity =
            "reissue:" +
            state.generation() +
            "\n" +
            state.identityKey() +
            "\n" +
            (resourceInputs == null ? "" : resourceInputs);
        String id =
            executionId == null
                ? candidateRunId(workflow.getProjectId(),
                      workflow.getRevision(),
                      identity,
                      entry)
                : executionId;
        // 仅变更触发的定时任务继承迁移前的运行记录。新输入仍以当前修订入队。
        if (executionId == null && "CRON".equals(trigger)) {
            UpstreamWorkflowRunDo current = runs.selectById(id);
            if (current != null) return new EnqueuedRun(current, false, false);
            // 指定入口和纯脚本手动首跑使用事件 ID。补试后仍要识别该运行，避免另建重复批次。
            String manual = rebuild
                ? null
                : runs.matchingManualRun(workflow.getProjectId(),
                      workflow.getRevision(),
                      entry == null ? null : entry.id(),
                      checked.repository(),
                      candidateJson,
                      resourceInputs);
            if (manual != null) return new EnqueuedRun(runs.selectById(manual),
                false,
                false);
            for (String prior : workflows.previousToolchainRevisions(workflow.getProjectId(),
                workflow.getRevision())) {
                UpstreamWorkflowRunDo run = runs.selectById(candidateRunId(workflow.getProjectId(),
                        prior,
                        identity,
                        entry));
                if (run != null) return new EnqueuedRun(run, false, false);
            }
        }
        if (executionId != null && runs.wasDeleted(id)) {
            throw new UpstreamException(UpstreamErrorCode.WORKFLOW_RUN_NOT_FOUND);
        }
        UpstreamWorkflowRunDo run = new UpstreamWorkflowRunDo();
        run.setId(id);
        run.setProjectId(workflow.getProjectId());
        run.setRevision(workflow.getRevision());
        String steps = inputs.steps();
        if ((steps.contains("BUILD_APPLICATION") ||
                steps.contains("BUILD_SPK")) &&
            runs.selectById(id) == null) {
            Set<String> scope =
                entry == null
                    ? null
                    : reachable(flowSnapshots.readSteps(steps), entry);
            steps = adaptation.adaptTools(workflow.getProjectId(),
                pinned.commitSha(),
                steps,
                scope);
            if (steps.contains("BUILD_APPLICATION")) {
                steps = adaptation.adapt(workflow.getProjectId(),
                    pinned.commitSha(),
                    steps,
                    scope);
            }
        }
        run.setStepsJson(steps);
        run.setCandidateJson(flowSnapshots.write(new SourceSnapshot(pinned,
                    checked.repository(),
                    checked.credentialId(),
                    parameters,
                    null,
                    entry == null
                        ? new EntrySnapshot(null,
                              List.of(),
                              null,
                              trigger,
                              inputs.parameters())
                        : new EntrySnapshot(entry.name(),
                              entry.roots(),
                              entry.id(),
                              trigger,
                              inputs.parameters()),
                    notifications.configuration(workflow.getProjectId()),
                    workflows.creator(workflow.getProjectId()))));
        run.setState("QUEUED");
        run.setNextStep(0);
        long now = System.currentTimeMillis();
        run.setCreatedAt(now);
        run.setAvailableAt(now);
        int inserted = runs.enqueue(run);
        if (inserted == 1 && state != null) tracking.bind(id, state);
        return new EnqueuedRun(runs.selectById(id), inserted == 1, false);
    }

    static UpstreamCandidateDto pin(UpstreamCandidateDto candidate) {
        return new UpstreamCandidateDto(candidate.source(),
            candidate.ref(),
            candidate.commitSha(),
            candidate
                .assets()
                .stream()
                .sorted(Comparator.comparing(UpstreamAssetDto::name).thenComparing(UpstreamAssetDto::downloadUrl))
                .toList());
    }

    private String candidateRunId(String projectId,
        String revision,
        String candidateJson,
        UpstreamWorkflowEntryDto entry) {
        String key = String.join("\n", projectId, revision, candidateJson);
        if (entry != null) key += "\n" + entry.id();
        return UUID.nameUUIDFromBytes(key.getBytes(StandardCharsets.UTF_8)).toString();
    }

    UpstreamCheckDto workspaceCheck(long time) {
        return new UpstreamCheckDto(UpstreamCandidateDto.workspace(),
            "UNCHANGED",
            Instant.ofEpochMilli(time).toString(),
            "",
            null);
    }
}
