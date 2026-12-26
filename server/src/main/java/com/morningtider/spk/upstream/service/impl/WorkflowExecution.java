package com.morningtider.spk.upstream.service.impl;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.TextNode;
import com.morningtider.spk.artifact.support.DsmCompatibility;
import com.morningtider.spk.artifact.support.DsmTarget;
import com.morningtider.spk.artifact.support.SpkInspector;
import com.morningtider.spk.common.component.ServiceException;
import com.morningtider.spk.platform.dto.AutomationSettings;
import com.morningtider.spk.platform.service.PlatformSettingsService;
import com.morningtider.spk.upstream.component.UpstreamWorkflowGraph;
import com.morningtider.spk.upstream.component.UpstreamWorkflowGraph.Binding;
import com.morningtider.spk.upstream.component.UpstreamWorkflowSpkSources;
import com.morningtider.spk.upstream.dto.UpstreamAssetDto;
import com.morningtider.spk.upstream.dto.UpstreamCandidateDto;
import com.morningtider.spk.upstream.dto.UpstreamWorkflowDto.Checks;
import com.morningtider.spk.upstream.dto.UpstreamWorkflowDto.Kind;
import com.morningtider.spk.upstream.dto.UpstreamWorkflowDto.Step;
import com.morningtider.spk.upstream.entity.UpstreamWorkflowRunDo;
import com.morningtider.spk.upstream.exception.UpstreamErrorCode;
import com.morningtider.spk.upstream.exception.UpstreamException;
import com.morningtider.spk.upstream.mapper.UpstreamWorkflowRunMapper;
import com.morningtider.spk.upstream.service.UpstreamAssetImportService;
import com.morningtider.spk.upstream.service.impl.WorkflowResources.VerifiedPackage;
import com.morningtider.spk.verification.dto.VerificationDto.Report;
import com.morningtider.spk.verification.dto.VerificationDto.Target;
import com.morningtider.spk.verification.service.VerificationService;
import jakarta.annotation.Resource;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * 运行领取和单步执行分派。事务边界由编排服务统一管理。
 */
@Slf4j
@Component
class WorkflowExecution {

    @Resource
    private WorkflowAcceptance acceptance;

    @Resource
    private PlatformSettingsService settingsService;

    @Resource
    private UpstreamWorkflowRunMapper runs;

    @Resource
    private UpstreamAssetImportService imports;

    @Resource
    private UpstreamWorkflowSpkSources spkSources;

    @Resource
    private VerificationService verification;

    @Resource
    private TransactionTemplate transactions;

    @Resource
    private WorkflowControls flowControls;

    @Resource
    private WorkflowReviews flowReviews;

    @Resource
    private WorkflowTransitions flowTransitions;

    @Resource
    private WorkflowStateStore flowStateStore;

    @Resource
    private WorkflowResources flowResources;

    @Resource
    private WorkflowMessages flowMessaging;

    @Resource
    private WorkflowChildren flowChildren;

    @Resource
    private WorkflowBuilds flowBuilding;

    @Resource
    private WorkflowSnapshots flowSnapshots;

    void executeNext() {
        long now = System.currentTimeMillis();
        UpstreamWorkflowRunDo cancelled = runs.nextCancellation(now);
        if (cancelled != null) {
            transactions.executeWithoutResult(status ->
                flowControls.closeCancellation(cancelled, now));
            return;
        }
        UpstreamWorkflowRunDo run = runs.next(now);
        long until = now + Duration.ofMinutes(20).toMillis();
        if (run == null ||
            !Boolean.TRUE.equals(transactions.execute(status -> {
                    if (runs.claim(run.getId(), now, until) != 1) return false;
                    boolean first =
                        "QUEUED".equals(run.getState()) &&
                        runs.runtime(run.getId()) == null;
                    runs.startTiming(run.getId(), now, first);
                    return true;
                }))) {
            return;
        }
        List<Binding> graph = UpstreamWorkflowGraph.resolve(flowSnapshots.readSteps(run.getStepsJson()));
        Map<String, Slot> nodes = flowStateStore.nodes(run, graph);
        Binding ready = flowTransitions
            .runnable(graph, nodes)
            .stream()
            .filter(node -> nodes.get(node.step().id()).readyAt() <= now)
            .findFirst()
            .orElse(null);
        if (ready != null) {
            String id = ready.step().id();
            Slot previous = nodes.get(id);
            Slot slot = previous.begin();
            List<String> incoming =
                previous.incoming() == null
                    ? flowTransitions.incomingFor(ready.step(), nodes)
                    : previous.incoming();
            try {
                nodes.put(id,
                    executeStep(run, graph, ready, nodes, slot).withIncoming(incoming));
            } catch (Exception failure) {
                String message =
                    failure instanceof ServiceException serviceError
                        ? serviceError.getMessage()
                        : "节点执行失败，请检查服务日志。";
                AutomationSettings policy = settingsService.automation();
                boolean resume =
                    Set.of(Kind.RELEASE_ARCHIVE,
                        Kind.RESOURCE,
                        Kind.ENVIRONMENT).contains(ready.step().kind()) &&
                    slot.attempts() < policy.transferAttempts() &&
                    failure instanceof UpstreamException upstreamFailure &&
                    UpstreamErrorCode.UPSTREAM_ASSET_TRANSFER_INTERRUPTED.getCode().equals(upstreamFailure.getErrorCode());
                Slot failed = resume
                    ? slot.retryTransfer(message, policy.transferDelaySeconds())
                    : slot.result("FAILED", null, slot.buildId(), message);
                nodes.put(id, failed.withIncoming(incoming));
                if (failure instanceof ServiceException serviceError &&
                    UpstreamErrorCode.UPSTREAM_ASSET_INTEGRITY.getCode().equals(serviceError.getErrorCode()) &&
                    ready.source() != null &&
                    !ready.source().equals(id) &&
                    !Files.exists(flowResources.stagedFile(run, ready.source()))) {
                    Slot origin = nodes.get(ready.source());
                    nodes.put(ready.source(),
                        origin.result("STALE",
                            null,
                            null,
                            "暂存附件需要重新下载。"));
                }
                log.warn("流水线运行 {} 节点 {} 失败（{}）",
                    run.getId(),
                    id,
                    failure.getClass().getSimpleName());
            }
        }
        flowTransitions.skipUnmatched(graph, nodes);
        if (!Boolean.TRUE.equals(transactions.execute(status -> {
                    if (runs.cancellation(run.getId()) != null) {
                        String artifact = nodes
                            .values()
                            .stream()
                            .map(Slot::artifactId)
                            .filter(Objects::nonNull)
                            .findFirst()
                            .orElse(null);
                        String build = nodes
                            .values()
                            .stream()
                            .map(Slot::buildId)
                            .filter(Objects::nonNull)
                            .findFirst()
                            .orElse(null);
                        if (runs.yieldCancellation(run.getId(),
                                until,
                                System.currentTimeMillis(),
                                artifact,
                                build) == 1) {
                            runs.saveRuntime(run.getId(),
                                flowSnapshots.write(nodes));
                        }
                        return false;
                    }
                    flowStateStore.persist(run, graph, nodes, "RUNNING", until);
                    return true;
                }))) return;
        if (nodes
                .values()
                .stream()
                .allMatch(slot -> slot.succeeded() || "SKIPPED".equals(slot.state()))) {
            for (Binding node : graph) {
                if (node.step().kind() == Kind.DOWNLOAD_SPK) {
                    try {
                        Files.deleteIfExists(flowResources.stagedFile(run, node.source()));
                    } catch (IOException failure) {
                        log.warn("无法清除流水线 {} 节点 {} 的暂存附件",
                            run.getId(),
                            node.step().id());
                    }
                }
            }
        }
    }

    private Slot executeStep(UpstreamWorkflowRunDo run,
        List<Binding> graph,
        Binding node,
        Map<String, Slot> nodes,
        Slot slot) throws Exception {
        Step step = node.step();
        String artifactId =
            node.draft() == null ? null : nodes.get(node.draft()).artifactId();
        if (artifactId == null &&
            node.source() != null &&
            !node.source().equals(step.id())) {
            artifactId = graph
                .stream()
                .filter(item ->
                        item.step().kind() == Kind.IMPORT_SPK &&
                        node.source().equals(item.source()))
                .map(item -> nodes.get(item.step().id()).artifactId())
                .filter(Objects::nonNull)
                .findFirst()
                .orElse(null);
        }
        Step input = graph
            .stream()
            .map(Binding::step)
            .filter(item -> item.id().equals(node.source()))
            .findFirst()
            .orElse(null);
        return switch (step.kind()) {
            case RESOURCE -> flowResources.acquireResource(run,
                step,
                nodes,
                slot);
            case ENVIRONMENT -> flowResources.prepareEnvironment(run,
                step,
                nodes,
                slot);
            case IF -> slot.evaluated(flowTransitions.evaluate(step.decision(), nodes));
            case GATE -> slot.waitForReview();
            case HTTP -> flowMessaging.send(run, step, nodes, slot);
            case NOTIFY -> step.action() == null
                ? flowMessaging.notify(run, step, nodes, slot)
                : flowMessaging.send(run, step, nodes, slot);
            case
                RESOLVE_RELEASE,
                RELEASE_ARCHIVE,
                FETCH_ARCHIVE,
                PREPARE_SOURCE -> flowResources.executeArchiveNode(run,
                step,
                nodes,
                slot);
            case READ_SOURCE_VALUE -> flowResources.readSourceValue(run,
                step,
                nodes,
                slot);
            case
                PREPARE_NPM,
                PREPARE_UV -> flowResources.prepareLockedDependencies(run,
                step,
                nodes,
                slot);
            case MERGE -> slot.result("SUCCEEDED",
                null,
                null,
                "匹配的分支已汇合。");
            case FOR_EACH, REPEAT, CALL -> flowChildren.invoke(run,
                step,
                nodes,
                slot);
            case DISCOVER_SPK -> {
                Map<String, JsonNode> inputs = flowBuilding
                    .resolveValues(step, nodes, null)
                    .inputs();
                String link = spkSources.discover(inputs.get("url").asText(),
                    inputs.get("suffix").asText());
                yield slot.invocation("SUCCEEDED",
                    "已定位 SPK 下载链接。",
                    List.of(),
                    Map.of("url", TextNode.valueOf(link)));
            }
            case DOWNLOAD_SPK -> {
                flowResources.download(run,
                    node.source(),
                    flowResources.selectAsset(flowSnapshots.candidate(run),
                        step.value()));
                yield slot.result("SUCCEEDED", null, null, "已下载发行附件。");
            }
            case USE_SPK, FETCH_SPK, CATALOG_SPK -> flowResources.acquireSpk(run,
                step,
                nodes,
                slot);
            case IMPORT_SPK -> {
                UpstreamCandidateDto candidate = flowSnapshots.candidate(run);
                UpstreamAssetDto asset = flowResources.selectAsset(candidate,
                    input.value());
                String id = imports
                    .storeDetectedAsset(run.getProjectId(),
                        run.getId(),
                        candidate,
                        asset,
                        flowResources.verifyDownload(run, node.source(), asset))
                    .getId();
                yield slot.result("SUCCEEDED", id, null, "已保存安装包草稿。");
            }
            case
                BUILD_SPK,
                BUILD_APPLICATION,
                PACKAGE_SPK,
                SCRIPT -> flowBuilding.build(run, step, nodes, slot);
            case DEVICE_ACCEPTANCE -> acceptance.tick(run, node, nodes, slot);
            case VERIFY_SPK -> {
                VerifiedPackage verified = flowResources.packageFile(run,
                    input,
                    artifactId);
                Path file = verified.file();
                SpkInspector.PackageInfo info = SpkInspector.inspectForStorage(file);
                Checks expected =
                    step.settings() == null ? null : step.settings().checks();
                if (expected != null) {
                    if (expected.packageId() != null &&
                        !expected
                            .packageId()
                            .equals(info.fields().get("package"))) {
                        throw new UpstreamException(UpstreamErrorCode.WORKFLOW_PACKAGE_MISMATCH);
                    }
                    if (expected.sha256() != null &&
                        !expected.sha256().equalsIgnoreCase(verified.sha256())) {
                        throw new UpstreamException(UpstreamErrorCode.UPSTREAM_ASSET_INTEGRITY);
                    }
                }
                String target = step.targetArchitecture();
                if (target == null &&
                    flowSnapshots.source(run).parentRunId() != null) target = flowBuilding.iterationArchitecture(run);
                DsmTarget device = DsmTarget.workflow(target,
                    expected == null ? null : expected.targetModel());
                String mismatch = DsmCompatibility.mismatch(info.fields(),
                    step.value(),
                    device);
                if (mismatch != null) {
                    yield slot.result("FAILED", null, slot.buildId(), mismatch);
                }
                if ("NATIVE_ONLY".equals(flowSnapshots
                            .project(run.getProjectId())
                            .deploymentPolicy()) &&
                    (SpkInspector.hasContainerConfiguration(file) ||
                        SpkInspector.hasContainerInfoDependency(new String(info.content(), StandardCharsets.UTF_8)))) {
                    throw new UpstreamException(UpstreamErrorCode.WORKFLOW_INCOMPATIBLE);
                }
                String summary =
                    "安装包通过摘要和兼容性校验，目标为 " +
                    (device.unique() == null
                        ? device.arch()
                        : device.unique()) +
                    " " +
                    step.value();
                Report result = verification.verify(run.getProjectId(),
                    run.getId(),
                    new Target(file,
                        artifactId,
                        verified.sha256(),
                        info.fields().get("package"),
                        info.fields().get("version")));
                boolean allowed = Set.of("PASSED", "UNCOVERED").contains(result.status());
                yield slot.result(allowed ? "SUCCEEDED" : "FAILED",
                    allowed ? artifactId : null,
                    allowed ? null : slot.buildId(),
                    summary + "。" + result.message());
            }
            case CHECK_PACKAGE -> {
                String actual = SpkInspector.inspectPackageInfo(flowResources.packageFile(run, input, artifactId).file())
                    .fields()
                    .get("package");
                if (!step.value().equals(actual)) {
                    throw new UpstreamException(UpstreamErrorCode.WORKFLOW_PACKAGE_MISMATCH);
                }
                yield slot.result("SUCCEEDED",
                    artifactId,
                    null,
                    "安装包标识匹配。");
            }
            case APPROVAL -> flowReviews.approval(run,
                graph,
                node,
                nodes,
                slot);
            case PUBLISH -> flowReviews.publish(run, graph, node, nodes, slot);
            case DETECT -> throw new UpstreamException(UpstreamErrorCode.WORKFLOW_INVALID);
        };
    }
}
