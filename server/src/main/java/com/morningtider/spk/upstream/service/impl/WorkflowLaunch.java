package com.morningtider.spk.upstream.service.impl;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.TextNode;
import com.morningtider.spk.build.dto.BuildDependencyArchiveDto;
import com.morningtider.spk.build.service.BuildDependencyArchiveService;
import com.morningtider.spk.upstream.component.UpstreamWorkflowGraph;
import com.morningtider.spk.upstream.component.UpstreamWorkflowGraph.Binding;
import com.morningtider.spk.upstream.dto.UpstreamCandidateDto;
import com.morningtider.spk.upstream.dto.UpstreamCheckDto;
import com.morningtider.spk.upstream.dto.UpstreamWorkflowDto.Kind;
import com.morningtider.spk.upstream.dto.UpstreamWorkflowDto.Run;
import com.morningtider.spk.upstream.dto.UpstreamWorkflowDto.Step;
import com.morningtider.spk.upstream.dto.UpstreamWorkflowEntryDto;
import com.morningtider.spk.upstream.dto.UpstreamWorkflowEntryDto.Mode;
import com.morningtider.spk.upstream.entity.UpstreamWorkflowDo;
import com.morningtider.spk.upstream.entity.UpstreamWorkflowEntryDo;
import com.morningtider.spk.upstream.entity.UpstreamWorkflowRunDo;
import com.morningtider.spk.upstream.exception.UpstreamErrorCode;
import com.morningtider.spk.upstream.exception.UpstreamException;
import com.morningtider.spk.upstream.mapper.UpstreamWorkflowEntryMapper;
import com.morningtider.spk.upstream.mapper.UpstreamWorkflowMapper;
import com.morningtider.spk.upstream.mapper.UpstreamWorkflowRunMapper;
import com.morningtider.spk.upstream.service.UpstreamProjectService;
import jakarta.annotation.Resource;
import java.io.InputStream;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * 用户和集成触发及归档绑定。事务边界由编排服务统一管理。
 */
@Component
class WorkflowLaunch {

    @Resource
    private UpstreamWorkflowMapper workflows;

    @Resource
    private BuildDependencyArchiveService dependencyArchives;

    @Resource
    private UpstreamWorkflowEntryMapper entries;

    @Resource
    private UpstreamWorkflowRunMapper runs;

    @Resource
    private UpstreamProjectService projects;

    @Resource
    private ObjectMapper mapper;

    @Resource
    private WorkflowDefinitions flowDefinitions;

    @Resource
    private WorkflowVerificationServiceImpl verification;

    @Resource
    private WorkflowQueries flowQueries;

    @Resource
    private WorkflowQueueing flowQueueing;

    @Resource
    private WorkflowSnapshots flowSnapshots;

    @Resource
    private TransactionTemplate transactions;

    Run start(String projectId) {
        return startForEvent(projectId,
            UUID.randomUUID().toString(),
            "MANUAL",
            false);
    }

    Run startVerification(String projectId, String revision, UUID requestId) {
        UpstreamWorkflowDo workflow = workflows.selectById(projectId);
        if (workflow == null || !workflow.getRevision().equals(revision)) {
            throw new UpstreamException(UpstreamErrorCode.UPSTREAM_PROJECT_CHANGED);
        }
        String id = flowSnapshots.runId(projectId,
            "verify-only:" + revision + ":" + requestId);
        UpstreamWorkflowRunDo previous = runs.selectById(id);
        if (previous != null) return flowQueries.toRun(previous);
        List<Step> steps = verificationSteps(flowSnapshots.readSteps(workflow.getStepsJson()));
        if (steps.stream().anyMatch(flowDefinitions::localApplication)) {
            throw new UpstreamException(UpstreamErrorCode.WORKFLOW_LOCAL_APPLICATION_INPUT);
        }
        UpstreamCheckDto check = projects.check(projectId);
        if (check.candidate().commitSha() == null) {
            throw new UpstreamException(UpstreamErrorCode.WORKFLOW_NO_CANDIDATE);
        }
        // 独立入口隔离定时去重，独立运行修订隔离版本预约。已批准的配方标识保持不变。
        UpstreamWorkflowDo snapshot = new UpstreamWorkflowDo();
        snapshot.setProjectId(projectId);
        snapshot.setRevision(id);
        snapshot.setStepsJson(flowSnapshots.write(steps));
        UpstreamWorkflowEntryDto entry = new UpstreamWorkflowEntryDto(id,
            "仅构建与验收",
            Mode.MANUAL,
            true,
            List.of(),
            false,
            null,
            null,
            null);
        return transactions.execute(status -> {
            if (!workflow.equals(workflows.selectById(projectId))) {
                throw new UpstreamException(UpstreamErrorCode.UPSTREAM_PROJECT_CHANGED);
            }
            return flowQueries.toRun(flowQueueing.enqueue(snapshot, check, id, entry, "MANUAL"));
        });
    }

    static List<Step> verificationSteps(List<Step> steps) {
        List<Binding> graph = UpstreamWorkflowGraph.resolve(UpstreamWorkflowGraph.withDependencies(steps));
        List<Binding> checks = graph
            .stream()
            .filter(node -> node.step().kind() == Kind.VERIFY_SPK)
            .toList();
        if (checks.size() != 1) throw new UpstreamException(UpstreamErrorCode.WORKFLOW_INVALID);
        Binding check = checks.getFirst();
        List<Step> selected = graph
            .stream()
            .map(Binding::step)
            .filter(step ->
                    step == check.step() ||
                    check.ancestors().contains(step.id()))
            .toList();
        for (Step step : selected) {
            switch (step.kind()) {
                case
                    RESOURCE,
                    ENVIRONMENT,
                    DETECT,
                    READ_SOURCE_VALUE,
                    PREPARE_NPM,
                    PREPARE_UV,
                    PREPARE_SOURCE,
                    BUILD_APPLICATION,
                    BUILD_SPK,
                    PACKAGE_SPK,
                    VERIFY_SPK -> {
                }
                default -> throw new UpstreamException(UpstreamErrorCode.WORKFLOW_INVALID);
            }
        }
        if (selected
                .stream()
                .noneMatch(step ->
                        step.id().equals(check.source()) &&
                        (step.kind() == Kind.BUILD_SPK ||
                            step.kind() == Kind.PACKAGE_SPK))) {
            throw new UpstreamException(UpstreamErrorCode.WORKFLOW_INVALID);
        }
        return UpstreamWorkflowGraph.compile(selected);
    }

    Run startIntegration(String projectId, String event) {
        return startForEvent(projectId, event, "MANUAL", true);
    }

    Run startApplication(String projectId,
        String packageVersion,
        String expectedSha256,
        InputStream content,
        long size) {
        UpstreamWorkflowDo workflow = workflows.selectById(projectId);
        if (workflow == null ||
            !UpstreamCandidateDto.WORKSPACE.equals(flowSnapshots.project(projectId).source()) ||
            packageVersion == null ||
            packageVersion.length() > 64 ||
            !packageVersion.matches("[0-9]+(?:[._-][0-9]+)+")) {
            throw new UpstreamException(UpstreamErrorCode.WORKFLOW_LOCAL_APPLICATION_INPUT);
        }
        List<Step> steps = flowSnapshots.readSteps(workflow.getStepsJson());
        if (steps.stream().noneMatch(flowDefinitions::localApplication) ||
            steps.stream().noneMatch(step -> step.kind() == Kind.PACKAGE_SPK)) {
            throw new UpstreamException(UpstreamErrorCode.WORKFLOW_LOCAL_APPLICATION_INPUT);
        }
        BuildDependencyArchiveDto archive =
            dependencyArchives.uploadApplication(content, size, expectedSha256);
        Map<String, JsonNode> parameters = Map.of("localApplication",
            mapper.valueToTree(archive),
            "localPackageVersion",
            TextNode.valueOf(packageVersion));
        return flowQueries.toRun(flowQueueing
                .enqueueRun(workflow,
                    flowQueueing.workspaceCheck(System.currentTimeMillis()),
                    UUID.randomUUID().toString(),
                    null,
                    "MANUAL",
                    parameters)
                .run());
    }

    Run startForEvent(String projectId, String event) {
        return startForEvent(projectId, event, "WEBHOOK", false);
    }

    private Run startForEvent(String projectId,
        String event,
        String trigger,
        boolean fixedRunId) {
        UpstreamWorkflowDo workflow = workflows.selectById(projectId);
        if (workflow == null) {
            throw new UpstreamException(UpstreamErrorCode.WORKFLOW_INVALID);
        }
        List<Step> steps = flowSnapshots.readSteps(workflow.getStepsJson());
        if (steps.stream().anyMatch(flowDefinitions::localApplication)) {
            throw new UpstreamException(UpstreamErrorCode.WORKFLOW_LOCAL_APPLICATION_INPUT);
        }
        boolean scriptsOnly = steps
            .stream()
            .allMatch(step -> step.kind().generic() || step.detectsSource());
        boolean verify = flowDefinitions.verification(projectId, steps);
        String executionId =
            fixedRunId ||
            verify ||
            scriptsOnly ||
            UpstreamCandidateDto.WORKSPACE.equals(flowSnapshots.project(projectId).source())
                ? flowSnapshots.runId(projectId, event)
                : null;
        if (executionId != null) {
            UpstreamWorkflowRunDo previous = runs.selectById(executionId);
            if (previous != null) {
                return flowQueries.toRun(previous);
            }
        }
        if (verify) return verification.restart(workflow, executionId, trigger);
        UpstreamCheckDto check = projects.check(projectId);
        if (check.candidate().commitSha() == null) {
            throw new UpstreamException(UpstreamErrorCode.WORKFLOW_NO_CANDIDATE);
        }
        return flowQueries.toRun(flowQueueing.enqueue(workflow, check, executionId, null, trigger));
    }

    Run startEntry(String projectId,
        String entryId,
        String event,
        boolean webhook) {
        UpstreamWorkflowEntryDo row = entries.read(projectId, entryId);
        if (row == null) throw flowDefinitions.invalidEntry();
        UpstreamWorkflowEntryDto entry = flowDefinitions.entryView(row);
        if (webhook && (!entry.enabled() || entry.mode() != Mode.WEBHOOK)) throw flowDefinitions.invalidEntry();
        String runId = flowSnapshots.runId(projectId,
            "entry:" + entryId + ":" + event);
        UpstreamWorkflowRunDo existing = runs.selectById(runId);
        if (existing != null) return flowQueries.toRun(existing);
        UpstreamCheckDto check = projects.check(projectId);
        if (check.candidate().commitSha() == null) {
            throw new UpstreamException(UpstreamErrorCode.WORKFLOW_NO_CANDIDATE);
        }
        return flowQueries.toRun(flowQueueing.enqueue(workflows.selectById(projectId),
                check,
                runId,
                entry,
                webhook ? "WEBHOOK" : "MANUAL"));
    }
}
