package com.morningtider.spk.upstream.service.impl;

import com.fasterxml.jackson.databind.JsonNode;
import com.morningtider.spk.upstream.dto.UpstreamAssetDto;
import com.morningtider.spk.upstream.dto.UpstreamCandidateDto;
import com.morningtider.spk.upstream.dto.UpstreamCheckDto;
import com.morningtider.spk.upstream.dto.UpstreamWorkflowEntryDto;
import com.morningtider.spk.upstream.entity.UpstreamWorkflowDo;
import com.morningtider.spk.upstream.entity.UpstreamWorkflowRunDo;
import com.morningtider.spk.upstream.exception.UpstreamErrorCode;
import com.morningtider.spk.upstream.exception.UpstreamException;
import com.morningtider.spk.upstream.mapper.UpstreamWorkflowMapper;
import com.morningtider.spk.upstream.mapper.UpstreamWorkflowRunMapper;
import com.morningtider.spk.upstream.service.WorkflowNotificationService;
import com.morningtider.spk.upstream.service.impl.WorkflowSnapshots.EntrySnapshot;
import com.morningtider.spk.upstream.service.impl.WorkflowSnapshots.SourceSnapshot;
import jakarta.annotation.Resource;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.stereotype.Component;

/**
 * 不可变输入与入队幂等控制。事务边界由编排服务统一管理。
 */
@Component
class WorkflowQueueing {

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
        // 只有按变更触发的调度可跳过同名标签。显式执行、分支和每次到点运行不受影响。
        if (executionId == null &&
            "CRON".equals(trigger) &&
            candidate.ref() != null &&
            List.of("RELEASE", "TAG", "LATEST_TAG").contains(candidate.source()) &&
            workflows.tagOnly(workflow.getProjectId())) {
            String previous = runs.existingTagRun(workflow.getProjectId(),
                entry == null ? null : entry.id(),
                checked.repository(),
                candidate.ref());
            if (previous != null) return new EnqueuedRun(runs.selectById(previous),
                false,
                true);
        }
        UpstreamCandidateDto pinned = new UpstreamCandidateDto(candidate.source(),
            candidate.ref(),
            candidate.commitSha(),
            candidate
                .assets()
                .stream()
                .sorted(Comparator.comparing(UpstreamAssetDto::name).thenComparing(UpstreamAssetDto::downloadUrl))
                .toList());
        String candidateJson = flowSnapshots.write(pinned);
        String id =
            executionId == null
                ? candidateRunId(workflow.getProjectId(),
                      workflow.getRevision(),
                      candidateJson,
                      entry)
                : executionId;
        // 仅变更触发的定时任务继承迁移前的运行记录。新输入仍以当前修订入队。
        if (executionId == null && "CRON".equals(trigger)) {
            for (String prior : workflows.previousToolchainRevisions(workflow.getProjectId(),
                workflow.getRevision())) {
                UpstreamWorkflowRunDo run = runs.selectById(candidateRunId(workflow.getProjectId(),
                        prior,
                        candidateJson,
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
        String steps = workflow.getStepsJson();
        if ((steps.contains("BUILD_APPLICATION") ||
                steps.contains("BUILD_SPK")) &&
            runs.selectById(id) == null) {
            steps = adaptation.adaptTools(workflow.getProjectId(),
                pinned.commitSha(),
                steps);
            if (entry == null && steps.contains("BUILD_APPLICATION")) {
                steps = adaptation.adapt(workflow.getProjectId(),
                    pinned.commitSha(),
                    steps);
            }
        }
        run.setStepsJson(steps);
        run.setCandidateJson(flowSnapshots.write(new SourceSnapshot(pinned,
                    checked.repository(),
                    checked.credentialId(),
                    parameters,
                    null,
                    entry == null
                        ? new EntrySnapshot(null, List.of(), null, trigger)
                        : new EntrySnapshot(entry.name(),
                              entry.roots(),
                              entry.id(),
                              trigger),
                    notifications.configuration(workflow.getProjectId()),
                    workflows.creator(workflow.getProjectId()))));
        run.setState("QUEUED");
        run.setNextStep(0);
        long now = System.currentTimeMillis();
        run.setCreatedAt(now);
        run.setAvailableAt(now);
        int inserted = runs.enqueue(run);
        return new EnqueuedRun(runs.selectById(id), inserted == 1, false);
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
