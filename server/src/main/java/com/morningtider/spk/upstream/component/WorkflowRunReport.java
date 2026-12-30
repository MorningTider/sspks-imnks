package com.morningtider.spk.upstream.component;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.morningtider.spk.build.component.BuildFailureDiagnosis;
import com.morningtider.spk.upstream.dto.UpstreamWorkflowDto.RunOutcome;
import com.morningtider.spk.upstream.dto.UpstreamWorkflowDto.RunTiming;
import com.morningtider.spk.upstream.entity.UpstreamWorkflowRunDo;
import jakarta.annotation.Resource;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.springframework.stereotype.Component;

/**
 * 从本次运行的节点快照生成结论。拒绝分支执行成功时仍显示拒绝原因。
 */
@Component
public class WorkflowRunReport {

    private static final Pattern LEGACY_STEP = Pattern.compile("((?:构建|组包|脚本)失败 · )(custom-stage-(?:[1-9]|1[0-2])|build-spk)(?: 项目测试[^。]{1,20}。)?");

    @Resource
    private BuildFailureDiagnosis diagnosis;

    @Resource
    private ObjectMapper mapper;

    /**
     * 为旧节点补全诊断，不回写快照或改动审计日志。列表不传任务号，只展示阶段。
     *
     * @param message 原节点提示
     * @param buildId 原节点绑定的任务标识
     * @param completedAt 节点完成时间
     * @return 当前展示的提示
     */
    public String message(String message, String buildId, Long completedAt) {
        if (message == null) return null;
        Matcher old = LEGACY_STEP.matcher(message);
        if (old.matches()) return (old.group(1) +
            diagnosis.reason(completedAt == null ? null : buildId,
                old.group(2),
                completedAt));
        if (message.startsWith("构建失败 · ") &&
            message.endsWith(" 项目测试未配置。")) {
            return message.substring(0,
                message.length() - " 项目测试未配置。".length());
        }
        return message;
    }

    /** 计算历史跨度与累计执行时长。 */
    public RunTiming timing(UpstreamWorkflowRunDo run) {
        Long finished = List.of("SUCCEEDED", "FAILED").contains(run.getState())
            ? Objects.requireNonNullElse(run.getCompletedAt(),
                  run.getAvailableAt())
            : null;
        Long started = run.getStartedAt();
        if (started == null) return new RunTiming(null,
            finished,
            null,
            null,
            null);
        long now = System.currentTimeMillis();
        long approval =
            Objects.requireNonNullElse(run.getApprovalMs(), 0L) +
            (run.getApprovalSince() == null
                ? 0
                : Math.max(0, now - run.getApprovalSince()));
        long active =
            Objects.requireNonNullElse(run.getActiveMs(), 0L) +
            (run.getActiveSince() == null
                ? 0
                : Math.max(0, now - run.getActiveSince()));
        return new RunTiming(started,
            finished,
            Math.max(0, started - run.getCreatedAt()),
            Math.max(0, active - approval),
            approval);
    }

    /** 取消状态优先于执行状态。 */
    public String status(UpstreamWorkflowRunDo run) {
        if (run.getCancelledAt() != null) return "CANCELLED";
        if (run.getCancelRequestedAt() != null) return "CANCELLING";
        return run.getState();
    }

    /**
     * 只报告本次运行的发布结果，保留拒绝和通知失败两条独立信息。
     *
     * @param run 当前运行的轻量投影
     * @return 本次结论，旧记录没有证据时为空
     */
    public RunOutcome outcome(UpstreamWorkflowRunDo run) {
        return outcome(run, Map.of());
    }

    /**
     * 节点详情和运行结论共用本次读取的失败诊断。
     *
     * @param run 运行快照
     * @param failures 按节点标识索引的失败诊断
     * @return 运行结论
     */
    public RunOutcome outcome(UpstreamWorkflowRunDo run,
        Map<String, String> failures) {
        if (run.getOutcomeJson() == null || status(run).startsWith("CANCEL")) return null;
        try {
            JsonNode rows = mapper.readTree(run.getOutcomeJson());
            RunOutcome selected = null;
            int priority = 0;
            String notification = null;
            for (JsonNode row : rows) {
                String kind = row.path("kind").asText();
                String state = row.path("state").asText();
                String reason = row.path("reason").asText(null);
                if ("NOTIFY".equals(kind) && "FAILED".equals(state)) {
                    notification = Objects.requireNonNullElse(reason,
                        "投递失败");
                }
                int rank = switch (state) {
                    case "FAILED" -> "NOTIFY".equals(kind) ? 1 : 7;
                    case "WAITING" -> 5;
                    case "SUCCEEDED" -> switch (kind) {
                        case "APPROVAL" -> row.path("decision").asInt(1) == 0
                            ? 8
                            : 4;
                        case "PUBLISH" -> 6;
                        case "BUILD_APPLICATION" -> 2;
                        default -> 3;
                    };
                    default -> 0;
                };
                if (rank <= priority) continue;
                if (rank == 7) {
                    String detail = failures.get(row.path("id").asText());
                    reason =
                        detail != null ? detail : message(reason, null, null);
                }
                priority = rank;
                String label = switch (rank) {
                    case 8 -> "审批拒绝";
                    case 7 -> switch (kind) {
                        case "DETECT", "RESOLVE_RELEASE" -> "版本检查失败";
                        case
                            "RESOURCE",
                            "READ_SOURCE_VALUE",
                            "PREPARE_SOURCE",
                            "FETCH_ARCHIVE",
                            "RELEASE_ARCHIVE" -> "获取资源失败";
                        case
                            "PREPARE_NPM",
                            "PREPARE_UV",
                            "ENVIRONMENT" -> "准备构建环境失败";
                        case "DEVICE_ACCEPTANCE" -> "实机验收失败";
                        case "APPROVAL" -> "审批失败";
                        case "SCRIPT" -> "脚本失败";
                        case "PUBLISH" -> "发布失败";
                        case "VERIFY_SPK", "CHECK_PACKAGE" -> "校验失败";
                        case "BUILD_SPK", "BUILD_APPLICATION" -> "构建失败";
                        case "PACKAGE_SPK" -> "组包失败";
                        default -> "节点失败";
                    };
                    case 6 -> "已发布";
                    case 5 -> switch (kind) {
                        case "APPROVAL" -> "等待审批";
                        case "DEVICE_ACCEPTANCE" -> "等待实机验收";
                        default -> "节点等待中";
                    };
                    case 4 -> "审批通过";
                    case 3 -> "已生成草稿";
                    case 2 -> "已生成应用归档";
                    default -> "通知失败";
                };
                selected = new RunOutcome(label,
                    row.path("node").asText(),
                    row.path("attempts").asInt(),
                    reason,
                    null);
            }
            return selected == null
                ? null
                : new RunOutcome(selected.label(),
                      selected.node(),
                      selected.attempts(),
                      selected.reason(),
                      notification);
        } catch (JsonProcessingException error) {
            throw new IllegalStateException("运行结论解析失败", error);
        }
    }
}
