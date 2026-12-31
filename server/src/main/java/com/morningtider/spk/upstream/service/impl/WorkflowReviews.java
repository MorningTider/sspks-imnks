package com.morningtider.spk.upstream.service.impl;

import com.fasterxml.jackson.databind.node.TextNode;
import com.morningtider.spk.artifact.dto.SpkArtifactDto;
import com.morningtider.spk.artifact.dto.SpkCompatibilityDto;
import com.morningtider.spk.artifact.dto.SpkFileVerification;
import com.morningtider.spk.artifact.exception.ArtifactErrorCode;
import com.morningtider.spk.artifact.exception.ArtifactException;
import com.morningtider.spk.artifact.service.PackageStore;
import com.morningtider.spk.artifact.service.SpkRuntimeCheckService;
import com.morningtider.spk.artifact.service.SpkSourceService;
import com.morningtider.spk.projectaccess.mapper.MemberAccessMapper;
import com.morningtider.spk.upstream.component.UpstreamWorkflowApproval;
import com.morningtider.spk.upstream.component.UpstreamWorkflowGraph;
import com.morningtider.spk.upstream.component.UpstreamWorkflowGraph.Binding;
import com.morningtider.spk.upstream.component.WorkflowMatrix;
import com.morningtider.spk.upstream.component.WorkflowPublication;
import com.morningtider.spk.upstream.component.WorkflowPublication.DeviceGate;
import com.morningtider.spk.upstream.dto.UpstreamWorkflowDto.Approval;
import com.morningtider.spk.upstream.dto.UpstreamWorkflowDto.ApprovalArtifact;
import com.morningtider.spk.upstream.dto.UpstreamWorkflowDto.ApprovalDecision;
import com.morningtider.spk.upstream.dto.UpstreamWorkflowDto.ApprovalRuntimeCheck;
import com.morningtider.spk.upstream.dto.UpstreamWorkflowDto.ApprovalStaticCheck;
import com.morningtider.spk.upstream.dto.UpstreamWorkflowDto.ApprovalTask;
import com.morningtider.spk.upstream.dto.UpstreamWorkflowDto.Kind;
import com.morningtider.spk.upstream.dto.UpstreamWorkflowDto.Run;
import com.morningtider.spk.upstream.dto.UpstreamWorkflowDto.Step;
import com.morningtider.spk.upstream.dto.UpstreamWorkflowEntryDto.Mode;
import com.morningtider.spk.upstream.entity.UpstreamWorkflowRunDo;
import com.morningtider.spk.upstream.exception.UpstreamErrorCode;
import com.morningtider.spk.upstream.exception.UpstreamException;
import com.morningtider.spk.upstream.mapper.UpstreamWorkflowRunMapper;
import com.morningtider.spk.verification.service.VerificationService;
import jakarta.annotation.Resource;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * 审批分派、审批处理与发布复核。事务边界由编排服务统一管理。
 */
@Component
class WorkflowReviews {

    @Resource
    private VerificationService verification;

    @Resource
    private WorkflowMatrix matrix;

    @Resource
    private MemberAccessMapper members;

    @Resource
    private WorkflowAcceptance acceptance;

    @Resource
    private WorkflowPublication publication;

    @Resource
    private UpstreamWorkflowApproval approvalRules;

    @Resource
    private UpstreamWorkflowRunMapper runs;

    @Resource
    private SpkSourceService sourcePolicy;

    @Resource
    private PackageStore packages;

    @Resource
    private SpkRuntimeCheckService runtimeChecks;

    @Resource
    private TransactionTemplate transactions;

    @Resource
    private WorkflowQueries flowQueries;

    @Resource
    private WorkflowTransitions flowTransitions;

    @Resource
    private WorkflowStateStore flowStateStore;

    @Resource
    private WorkflowSnapshots flowSnapshots;

    Run decide(String projectId,
        String runId,
        String nodeId,
        String actor,
        ApprovalDecision decision) {
        if (decision == null ||
            decision.approved() == null ||
            (decision.note() != null &&
                (decision.note().length() > 500 ||
                    decision.note().chars().anyMatch(Character::isISOControl)))) {
            throw new UpstreamException(UpstreamErrorCode.WORKFLOW_APPROVAL_INPUT);
        }
        UpstreamWorkflowRunDo run = runs.selectById(runId);
        if (run == null || !projectId.equals(run.getProjectId())) {
            throw new UpstreamException(UpstreamErrorCode.WORKFLOW_RUN_NOT_FOUND);
        }
        if ("RUNNING".equals(run.getState()) ||
            runs.cancellation(runId) != null ||
            !List.of("WAITING", "QUEUED").contains(run.getState())) {
            throw new UpstreamException(UpstreamErrorCode.WORKFLOW_APPROVAL_STATE);
        }
        List<Binding> graph = UpstreamWorkflowGraph.resolve(flowSnapshots.readSteps(run.getStepsJson()));
        Map<String, Slot> nodes = flowStateStore.nodes(run, graph);
        Slot slot = nodes.get(nodeId);
        if (slot == null ||
            !"WAITING".equals(slot.state()) ||
            graph
                .stream()
                .noneMatch(node ->
                        node.step().id().equals(nodeId) &&
                        List.of(Kind.GATE, Kind.APPROVAL).contains(node.step().kind()))) {
            throw new UpstreamException(UpstreamErrorCode.WORKFLOW_APPROVAL_STATE);
        }
        String assignee = flowSnapshots.approvalAssignee(approvalStep(graph, nodeId),
            flowSnapshots.workflowCreator(run));
        if (assignee != null && !assignee.equals(actor)) {
            throw new UpstreamException(UpstreamErrorCode.WORKFLOW_APPROVAL_FORBIDDEN);
        }
        if (Boolean.TRUE.equals(decision.approved())) {
            Approval policy = flowSnapshots.approvalConfiguration(approvalStep(graph, nodeId));
            for (String id : flowSnapshots.artifactIds(slot)) {
                ApprovalDecision check = approvalRules.verifyRules(policy,
                    packages.find(id, false));
                if (check == null || !check.approved()) {
                    throw new UpstreamException(UpstreamErrorCode.WORKFLOW_APPROVAL_STATE);
                }
            }
            Binding approval = graph
                .stream()
                .filter(node -> node.step().id().equals(nodeId))
                .findFirst()
                .orElseThrow();
            List<String> ids = flowSnapshots.artifactIds(slot);
            approveArtifacts(run.getId(),
                ids,
                actor,
                acceptance.required(graph, approval, nodes, ids),
                policy);
        }
        nodes.put(nodeId,
            slot.review(decision, actor).withIncoming(slot.incoming()));
        flowTransitions.skipUnmatched(graph, nodes);
        flowStateStore.persist(run,
            graph,
            nodes,
            run.getState(),
            run.getAvailableAt());
        return flowQueries.toRun(runs.selectById(runId));
    }

    private Step approvalStep(List<Binding> graph, String nodeId) {
        return graph
            .stream()
            .map(Binding::step)
            .filter(step -> step.id().equals(nodeId) && step.kind() == Kind.APPROVAL)
            .findFirst()
            .orElse(null);
    }

    ApprovalTask approvalTask(String projectId,
        String runId,
        String nodeId,
        String actor) {
        UpstreamWorkflowRunDo run = runs.selectById(runId);
        if (run == null || !projectId.equals(run.getProjectId())) {
            throw new UpstreamException(UpstreamErrorCode.WORKFLOW_RUN_NOT_FOUND);
        }
        if (!members.canReviewAssigned(actor, projectId, run.getRevision())) {
            throw new UpstreamException(UpstreamErrorCode.WORKFLOW_APPROVAL_FORBIDDEN);
        }
        List<Binding> graph = UpstreamWorkflowGraph.resolve(flowSnapshots.readSteps(run.getStepsJson()));
        if (runs.cancellation(runId) != null) throw new UpstreamException(UpstreamErrorCode.WORKFLOW_APPROVAL_STATE);
        Map<String, Slot> results = flowStateStore.nodes(run, graph);
        Slot slot = results.get(nodeId);
        Step assignedStep = approvalStep(graph, nodeId);
        if (assignedStep == null ||
            slot == null ||
            (!actor.equals(flowSnapshots.approvalAssignee(assignedStep,
                    flowSnapshots.workflowCreator(run))) &&
                (slot.decision() == null ||
                    !actor.equals(flowSnapshots
                            .outputs(slot)
                            .getOrDefault("reviewer", TextNode.valueOf(""))
                            .asText())))) {
            throw new UpstreamException(UpstreamErrorCode.WORKFLOW_APPROVAL_FORBIDDEN);
        }
        Approval approval = flowSnapshots.approvalConfiguration(assignedStep);
        if (slot.decision() == null && !"WAITING".equals(slot.state())) {
            throw new UpstreamException(UpstreamErrorCode.WORKFLOW_APPROVAL_STATE);
        }
        Binding approvalNode = graph
            .stream()
            .filter(item -> item.step().id().equals(nodeId))
            .findFirst()
            .orElseThrow();
        Set<String> reached = reachedPredecessors(nodeId, graph, results);
        List<ApprovalArtifact> artifacts = flowSnapshots
            .artifactIds(slot)
            .stream()
            .map(id ->
                approvalArtifact(id, approvalNode, graph, results, reached))
            .toList();
        Step step = approvalNode.step();
        return new ApprovalTask(flowSnapshots.project(projectId).name(),
            step.name(),
            flowSnapshots.candidate(run).ref(),
            slot.artifactId(),
            approval == null ? null : approval.instructions(),
            slot.decision() == null
                ? "WAITING"
                : slot.decision()
                  ? "APPROVED"
                  : "REJECTED",
            flowSnapshots
                .outputs(slot)
                .getOrDefault("reviewer", TextNode.valueOf(""))
                .asText(),
            slot.completedAt(),
            flowSnapshots
                .outputs(slot)
                .getOrDefault("note", TextNode.valueOf(""))
                .asText(),
            artifacts);
    }

    private Set<String> reachedPredecessors(String id,
        List<Binding> graph,
        Map<String, Slot> results) {
        Set<String> reached = new HashSet<>();
        reached.add(id);
        for (Binding binding : graph.reversed()) {
            String key = binding.step().id();
            if (!reached.contains(key)) continue;
            Slot result = results.get(key);
            reached.addAll(result.incoming() == null
                    ? binding.step().after()
                    : result.incoming());
        }
        return reached;
    }

    private ApprovalArtifact approvalArtifact(String id,
        Binding approval,
        List<Binding> graph,
        Map<String, Slot> results,
        Set<String> reached) {
        try {
            SpkArtifactDto artifact = packages.find(id, false);
            SpkCompatibilityDto compatibility = packages.compatibility(id);
            List<ApprovalStaticCheck> staticChecks = new ArrayList<>();
            for (Binding candidate : graph) {
                Step step = candidate.step();
                Slot result = results.get(step.id());
                if (!reached.contains(step.id()) ||
                    result.completedAt() == null ||
                    "SKIPPED".equals(result.state())) continue;
                boolean sameArtifact = id.equals(result.artifactId());
                boolean sameSource =
                    result.artifactId() == null &&
                    approval.source() != null &&
                    approval.source().equals(candidate.source());
                if (step.kind() == Kind.VERIFY_SPK &&
                    (sameArtifact || sameSource)) {
                    staticChecks.add(new ApprovalStaticCheck(step.name(),
                            step.value(),
                            result.state(),
                            result.completedAt()));
                } else if (step.loopVerification() != null &&
                    result.succeeded() &&
                    flowSnapshots.artifactIds(result).contains(id)) {
                    Step verifier = step.loopVerification();
                    staticChecks.add(new ApprovalStaticCheck(verifier.name(),
                            verifier.value(),
                            "SUCCEEDED",
                            result.completedAt()));
                }
            }
            List<ApprovalRuntimeCheck> physical = runtimeChecks
                .list(id)
                .stream()
                .filter(check ->
                    artifact.getSha256().equalsIgnoreCase(check.sha256()))
                .map(check ->
                    new ApprovalRuntimeCheck(check.firmware(),
                        check.result(),
                        check.checkedAt(),
                        check.model(),
                        check.architecture()))
                .toList();
            return new ApprovalArtifact(id,
                artifact.getPackageId(),
                artifact.getDisplayName(),
                artifact.getVersion(),
                artifact.getArch(),
                compatibility.minimumDsm(),
                compatibility.maximumDsm(),
                artifact.getSha256(),
                true,
                staticChecks,
                physical,
                acceptance.summaries(id, graph, results));
        } catch (ArtifactException missing) {
            if (!ArtifactErrorCode.SPK_NOT_FOUND.getCode().equals(missing.getErrorCode())) throw missing;
            return new ApprovalArtifact(id,
                null,
                null,
                null,
                null,
                null,
                null,
                null,
                false,
                List.of(),
                List.of(),
                List.of());
        }
    }

    void decideAssigned(String projectId,
        String runId,
        String nodeId,
        String actor,
        ApprovalDecision decision) {
        UpstreamWorkflowRunDo run = runs.selectById(runId);
        if (run == null || !projectId.equals(run.getProjectId())) {
            throw new UpstreamException(UpstreamErrorCode.WORKFLOW_RUN_NOT_FOUND);
        }
        if (!members.canReviewAssigned(actor, projectId, run.getRevision())) {
            throw new UpstreamException(UpstreamErrorCode.WORKFLOW_APPROVAL_FORBIDDEN);
        }
        requireAssignedApproval(run,
            UpstreamWorkflowGraph.resolve(flowSnapshots.readSteps(run.getStepsJson())),
            nodeId,
            actor);
        decide(projectId, runId, nodeId, actor, decision);
    }

    private void requireAssignedApproval(UpstreamWorkflowRunDo run,
        List<Binding> graph,
        String nodeId,
        String actor) {
        Step step = approvalStep(graph, nodeId);
        if (!actor.equals(flowSnapshots.approvalAssignee(step,
                    flowSnapshots.workflowCreator(run)))) {
            throw new UpstreamException(UpstreamErrorCode.WORKFLOW_APPROVAL_FORBIDDEN);
        }
    }

    Slot approval(UpstreamWorkflowRunDo run,
        List<Binding> graph,
        Binding node,
        Map<String, Slot> nodes,
        Slot slot) {
        Step step = node.step();
        if (step.workflowApproval()) return slot.waitForReview();
        List<String> artifacts = flowSnapshots.artifactIds(nodes.get(node.draft()));
        if (artifacts.isEmpty()) throw new UpstreamException(UpstreamErrorCode.WORKFLOW_APPROVAL_STATE);
        List<DeviceGate> gates = acceptance.required(graph,
            node,
            nodes,
            artifacts);
        publication.requireEvidence(run.getId(), gates);
        Slot review = flowSnapshots.withArtifacts(slot.waitForReview(artifacts.getFirst(),
                "等待该安装包通过发布审批。",
                System.currentTimeMillis() + Duration.ofSeconds(20).toMillis()),
            artifacts);
        Approval config =
            step.settings() == null ? null : step.settings().approval();
        if (config != null &&
            config.mode() == Approval.Mode.MANUAL &&
            config.approver() != null &&
            !config.approver().isBlank()) return review;
        List<SpkArtifactDto> records = artifacts
            .stream()
            .map(id -> packages.find(id, false))
            .toList();
        if (config == null &&
            records
                .stream()
                .allMatch(item ->
                    List.of("APPROVED", "PUBLISHED").contains(item.getState()))) {
            approveArtifacts(run.getId(), artifacts, "发布审批", gates, null);
            return review.review(new ApprovalDecision(true, "安装包审批记录已存在。"),
                "发布审批");
        }
        if (config == null ||
            config.mode() == Approval.Mode.MANUAL ||
            (config.mode() == Approval.Mode.AI &&
                "WAITING".equals(slot.state()))) {
            return review;
        }
        List<String> decisions = new ArrayList<>();
        String actor =
            config.mode() == Approval.Mode.AUTO
                ? "workflow:rules"
                : "workflow:" + config.provider() + "/" + config.model();
        for (SpkArtifactDto artifact : records) {
            ApprovalDecision outcome = approvalRules.decide(run.getProjectId(),
                config,
                artifact);
            if (outcome == null) {
                return flowSnapshots.withArtifacts(slot.waitForReview(artifacts.getFirst(),
                        "需要人工审批，请核对产物和验证证据。",
                        System.currentTimeMillis() +
                            Duration.ofSeconds(20).toMillis()),
                    artifacts);
            }
            if (!outcome.approved()) return review.review(outcome, actor);
            decisions.add(artifact.getArch() + " · " + outcome.note());
        }
        approveArtifacts(run.getId(), artifacts, actor, gates, config);
        String evidence = String.join("\n", decisions);
        return review.review(new ApprovalDecision(true,
                evidence.substring(0, Math.min(1500, evidence.length()))),
            actor);
    }

    private void approveArtifacts(String runId,
        List<String> artifacts,
        String actor,
        List<DeviceGate> gates,
        Approval policy) {
        Map<String, SpkFileVerification> files = new HashMap<>();
        for (String id : artifacts) {
            if (!"PUBLISHED".equals(packages.find(id, false).getState())) files.put(id, packages.verifyForRelease(id));
        }
        transactions.executeWithoutResult(status -> {
            if (runs.cancellation(runId) != null) throw new UpstreamException(UpstreamErrorCode.WORKFLOW_CANCEL_CONFLICT);
            verification.requireEvidence(runId, artifacts);
            matrix.authorize(runId, artifacts, false);
            publication.requireEvidence(runId, gates);
            for (String id : artifacts) {
                SpkArtifactDto item = packages.find(id, false);
                sourcePolicy.requireAllowed(item, runId);
                if (policy != null && policy.publishTarget() != null) {
                    ApprovalDecision check = approvalRules.verifyRules(policy,
                        item);
                    if (check == null || !check.approved()) throw new UpstreamException(UpstreamErrorCode.WORKFLOW_APPROVAL_STATE);
                }
                if (!"PUBLISHED".equals(item.getState())) {
                    SpkFileVerification file = files.get(id);
                    if (file == null) throw new UpstreamException(UpstreamErrorCode.WORKFLOW_APPROVAL_STATE);
                    packages.approveFromWorkflow(file, actor, runId);
                }
            }
        });
    }

    Slot publish(UpstreamWorkflowRunDo run,
        List<Binding> graph,
        Binding node,
        Map<String, Slot> nodes,
        Slot slot) {
        List<String> artifacts = flowSnapshots.artifactIds(nodes.get(node.draft()));
        List<Approval> policies = graph
            .stream()
            .filter(before ->
                    before.step().kind() == Kind.APPROVAL &&
                    node.ancestors().contains(before.step().id()) &&
                    Objects.equals(node.draft(), before.draft()) &&
                    Boolean.TRUE.equals(nodes.get(before.step().id()).decision()))
            .map(binding -> flowSnapshots.approvalConfiguration(binding.step()))
            .toList();
        String failure = publication.publish(run.getId(),
            node.step().id(),
            artifacts,
            policies,
            acceptance.required(graph, node, nodes, artifacts));
        return flowSnapshots.withArtifacts(slot.result(failure == null ? "SUCCEEDED" : "FAILED",
                artifacts.getFirst(),
                null,
                failure == null ? "安装包已发布。" : "发布失败 · " + failure),
            artifacts);
    }
}
