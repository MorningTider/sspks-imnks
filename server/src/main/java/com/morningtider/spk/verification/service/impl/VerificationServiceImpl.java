package com.morningtider.spk.verification.service.impl;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.morningtider.spk.artifact.dto.SpkFileVerification;
import com.morningtider.spk.artifact.service.PackageStore;
import com.morningtider.spk.upstream.mapper.ReleaseTrackingMapper;
import com.morningtider.spk.verification.dto.VerificationDto.Artifact;
import com.morningtider.spk.verification.dto.VerificationDto.Findings;
import com.morningtider.spk.verification.dto.VerificationDto.Overview;
import com.morningtider.spk.verification.dto.VerificationDto.Report;
import com.morningtider.spk.verification.dto.VerificationDto.Target;
import com.morningtider.spk.verification.dto.VerificationTemplateDto.Reference;
import com.morningtider.spk.verification.entity.VerificationReportDo;
import com.morningtider.spk.verification.exception.VerificationErrorCode;
import com.morningtider.spk.verification.exception.VerificationException;
import com.morningtider.spk.verification.mapper.VerificationMapper;
import com.morningtider.spk.verification.mapper.VerificationMapper.Policy;
import com.morningtider.spk.verification.mapper.VerificationTemplateMapper;
import com.morningtider.spk.verification.service.VerificationService;
import com.morningtider.spk.verification.service.VerificationTemplateService;
import jakarta.annotation.PreDestroy;
import jakarta.annotation.Resource;
import java.time.Duration;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Semaphore;
import java.util.function.Supplier;
import org.springframework.stereotype.Service;

/**
 * 按项目策略对同一份已验证制品生成和执行计划。手工验收只增加报告，不能修改发布状态。
 */
@Service
public class VerificationServiceImpl implements VerificationService {

    private static final long LEASE = Duration.ofMinutes(20).toMillis();
    private static final String FAILED =
        "验收工具执行异常，请核对安装包、运行环境与镜像准备情况。";
    private final ExecutorService jobs =
        Executors.newVirtualThreadPerTaskExecutor();
    private final Semaphore manual = new Semaphore(2);

    @Resource
    private VerificationMapper records;

    @Resource
    private ReleaseTrackingMapper releases;

    @Resource
    private VerificationTemplateService templates;

    @Resource
    private VerificationTemplateMapper history;

    @Resource
    private VerificationTool tool;

    @Resource
    private VerificationPlanner planner;

    @Resource
    private ObjectMapper mapper;

    @Resource
    private PackageStore packages;

    @PreDestroy
    void shutdown() {
        jobs.shutdownNow();
    }

    @Override
    public Overview read(String project) {
        Policy current = policy(project);
        return new Overview(current.revision(),
            settings(current),
            records.artifact(project, null),
            planner.providers(project),
            records.reports(project).stream().map(this::report).toList(),
            tool.available(),
            history.history(project));
    }

    @Override
    public Overview save(String project,
        long revision,
        JsonNode policy,
        String actor,
        Reference source) {
        check(project, revision);
        templates.capture(project,
            revision,
            validated(project, policy),
            source,
            actor);
        return read(project);
    }

    @Override
    public Report preview(String project,
        long revision,
        JsonNode policy,
        String artifact) {
        check(project, revision);
        Artifact item = artifact(project, artifact);
        ObjectNode plan = planner.workerPolicy(validated(project, policy));
        Findings findings = tool.invoke(plan, target(item), true);
        return new Report(UUID.randomUUID().toString(),
            item.id(),
            System.currentTimeMillis(),
            null,
            findings.status(),
            "PREVIEW".equals(findings.status())
                ? "预览仅分析现有安装包，尚未执行升级与业务验证。"
                : "无法生成完整验收计划，请查看诊断。",
            findings,
            "OFF",
            revision);
    }

    @Override
    public Report run(String project,
        long revision,
        String artifact,
        String actor) {
        Policy config = check(project, revision);
        Artifact item = artifact(project, artifact);
        if (!tool.available()) throw new VerificationException(VerificationErrorCode.TOOL);
        if (!manual.tryAcquire()) throw new VerificationException(VerificationErrorCode.BUSY);
        VerificationReportDo row = begin(project,
            revision,
            actor,
            null,
            item.id(),
            item.sha256());
        try {
            if (records.queue(row, row.getCreatedAt() - LEASE) != 1) throw new VerificationException(VerificationErrorCode.BUSY);
            Report started = report(row);
            jobs.submit(() -> {
                try {
                    execute(row, config, () -> target(item));
                } finally {
                    manual.release();
                }
            });
            return started;
        } catch (RuntimeException error) {
            manual.release();
            throw error;
        }
    }

    private ObjectNode importPolicy() {
        return mapper
            .createObjectNode()
            .put("mode", "REQUIRED")
            .put("ai", false);
    }

    @Override
    public String importPolicyFingerprint() {
        return tool.policyFingerprint(importPolicy());
    }

    @Override
    public Findings verifyImport(Target target) {
        if (target == null ||
            target.artifactId() == null ||
            target.artifactId().isBlank()) {
            throw new VerificationException(VerificationErrorCode.ARTIFACT);
        }
        // 与项目的手动验收共享并发额度。禁止使用预览或无本地工具时的未覆盖放行逻辑。
        if (!manual.tryAcquire()) throw new VerificationException(VerificationErrorCode.BUSY);
        try {
            return tool.invoke(importPolicy(), target, false);
        } finally {
            manual.release();
        }
    }

    @Override
    public Report verify(String project, String runId, Target target) {
        Policy config = policy(project);
        VerificationReportDo row = begin(project,
            config.revision(),
            "workflow",
            runId,
            target.artifactId(),
            target.sha256());
        records.insert(row);
        return execute(row, config, () -> target);
    }

    @Override
    public void requireEvidence(String runId, List<String> artifacts) {
        if (!artifacts.isEmpty() &&
            records.blocked(runId, artifacts, tool.externalOnly())) {
            throw new VerificationException(VerificationErrorCode.EVIDENCE);
        }
    }

    private VerificationReportDo begin(String project,
        long revision,
        String actor,
        String runId,
        String artifact,
        String digest) {
        VerificationReportDo row = new VerificationReportDo();
        row.setId(UUID.randomUUID().toString());
        row.setProjectId(project);
        row.setRevision(revision);
        row.setActor(actor);
        row.setRunId(runId);
        row.setArtifactId(artifact);
        row.setSha256(digest);
        row.setCreatedAt(System.currentTimeMillis());
        row.setStatus("RUNNING");
        row.setAiStatus("OFF");
        row.setMessage("正在校验制品和隔离验收环境。");
        return row;
    }

    private Report execute(VerificationReportDo row,
        Policy config,
        Supplier<Target> target) {
        try {
            boolean reissue =
                row.getRunId() != null && releases.reissued(row.getRunId());
            if (!reissue &&
                row.getRunId() != null &&
                config.revision() == 0 &&
                tool.externalOnly()) {
                row.setStatus("UNCOVERED");
                row.setMessage("此部署未启用本机验收工具，未验证应用启动和重启。");
            } else {
                Target verified = target.get();
                ObjectNode saved = settings(config);
                ObjectNode plan = planner.workerPolicy(saved);
                if (saved.path("ai").asBoolean()) {
                    Findings preview = tool.invoke(plan, verified, true);
                    if (!"PREVIEW".equals(preview.status())) {
                        throw new VerificationException(VerificationErrorCode.TOOL);
                    }
                    plan = planner.enhance(row,
                        plan,
                        saved.path("aiProvider").asText(),
                        preview);
                }
                if (reissue) plan.put("mode", "REQUIRED");
                VerificationTool.Execution execution = tool.run(plan,
                    verified,
                    false,
                    reissue);
                Findings findings = execution.report();
                if (execution.binding() != null) {
                    records.pinBinding(row.getId(),
                        verified.packageId(),
                        execution.binding().revision());
                }
                row.setStatus(findings.status());
                row.setMessage(summary(findings, row.getRunId() != null));
                row.setReportJson(mapper.writeValueAsString(findings));
                // AI 计划以添加检查前的分析指纹为键，检查内容不参与下一次基础指纹计算。
                if (row.getFingerprint() == null) row.setFingerprint(findings.fingerprint());
            }
            if (policy(row.getProjectId()).revision() != config.revision()) {
                row.setStatus("FAILED");
                row.setMessage(VerificationErrorCode.CHANGED.getMessage());
            }
        } catch (RuntimeException | JsonProcessingException error) {
            row.setStatus("FAILED");
            row.setMessage(FAILED);
            if (error instanceof VerificationException verification) {
                for (VerificationErrorCode reason : List.of(VerificationErrorCode.REPORT,
                    VerificationErrorCode.TOOL,
                    VerificationErrorCode.CHANGED)) {
                    if (reason.getCode().equals(verification.getErrorCode())) row.setMessage(reason.getMessage());
                }
            }
        }
        if (records.finish(row) != 1) throw new VerificationException(VerificationErrorCode.CHANGED);
        return report(row);
    }

    private String summary(Findings findings, boolean workflow) {
        String scope = switch (findings.scope()) {
            case "REPLAY" -> "同版重放，未验证跨版本升级";
            case "CROSS" -> "跨版本升级";
            default -> "静态分析";
        };
        if ("FAILED".equals(findings.status())) {
            return (scope +
                (workflow
                    ? "，自动验收未通过，已阻止后续流程。"
                    : "，手动验收未通过。"));
        }
        // VerificationTool 已核对范围及逐项证据。节点完成只表示满足策略，可能没有运行应用。
        if ("STATIC".equals(findings.scope())) return "仅完成静态校验，未启动应用，未验证实际数据读写。";
        long uncovered = findings
            .checks()
            .stream()
            .filter(check -> "UNCOVERED".equals(check.status()))
            .count();
        return (scope +
            "，已验证应用启动和重启。" +
            (uncovered == 0
                ? "验收通过。"
                : "另有 " + uncovered + " 项未覆盖，请查看自动验收报告。"));
    }

    private Report report(VerificationReportDo row) {
        try {
            Findings findings =
                row.getReportJson() == null
                    ? null
                    : mapper.readValue(row.getReportJson(), Findings.class);
            boolean expired =
                "RUNNING".equals(row.getStatus()) &&
                System.currentTimeMillis() - row.getCreatedAt() > LEASE;
            return new Report(row.getId(),
                row.getArtifactId(),
                row.getCreatedAt(),
                row.getRunId(),
                expired ? "FAILED" : row.getStatus(),
                expired ? "任务超时或服务中断，请重跑验收。" : row.getMessage(),
                findings,
                row.getAiStatus(),
                row.getRevision());
        } catch (JsonProcessingException error) {
            throw new VerificationException(VerificationErrorCode.TOOL, error);
        }
    }

    private Policy policy(String project) {
        Policy config = records.policy(project);
        if (config == null) throw new VerificationException(VerificationErrorCode.PROJECT);
        return config;
    }

    private Policy check(String project, long revision) {
        Policy found = policy(project);
        if (found.revision() != revision) throw new VerificationException(VerificationErrorCode.CHANGED);
        return found;
    }

    private ObjectNode settings(Policy config) {
        if (config.revision() == 0) return mapper
            .createObjectNode()
            .put("mode", "AUTO")
            .put("ai", false);
        try {
            return mapper.readValue(config.json(), ObjectNode.class);
        } catch (JsonProcessingException error) {
            throw new VerificationException(VerificationErrorCode.POLICY,
                error);
        }
    }

    private ObjectNode validated(String project, JsonNode policy) {
        if (!(policy instanceof ObjectNode data) ||
            data.toString().length() > 65536) throw new VerificationException(VerificationErrorCode.POLICY);
        if (data.path("ai").asBoolean()) {
            if (!data.path("aiProvider").isTextual() ||
                !planner
                    .providers(project)
                    .contains(data.path("aiProvider").asText())) throw new VerificationException(VerificationErrorCode.POLICY);
        } else {
            data.remove("aiProvider");
        }
        tool.validate(planner.workerPolicy(data));
        return data;
    }

    private Artifact artifact(String project, String id) {
        Artifact item = records.artifact(project, id);
        if (item == null) throw new VerificationException(VerificationErrorCode.ARTIFACT);
        return item;
    }

    private Target target(Artifact artifact) {
        SpkFileVerification file = packages.verifyFile(artifact.id());
        if (!artifact.sha256().equalsIgnoreCase(file.sha256())) throw new VerificationException(VerificationErrorCode.ARTIFACT);
        return new Target(file.file(),
            artifact.id(),
            file.sha256(),
            artifact.packageId(),
            artifact.version());
    }
}
