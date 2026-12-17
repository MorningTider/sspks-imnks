package com.morningtider.spk.upstream.service.impl;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.IntNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.morningtider.spk.upstream.component.UpstreamWorkflowHttp;
import com.morningtider.spk.upstream.component.UpstreamWorkflowHttp.Response;
import com.morningtider.spk.upstream.dto.UpstreamWorkflowActionDto;
import com.morningtider.spk.upstream.dto.UpstreamWorkflowDto.Notification;
import com.morningtider.spk.upstream.dto.UpstreamWorkflowDto.Outcome;
import com.morningtider.spk.upstream.dto.UpstreamWorkflowDto.Step;
import com.morningtider.spk.upstream.dto.WorkflowNotificationResult.Code;
import com.morningtider.spk.upstream.entity.UpstreamWorkflowRunDo;
import com.morningtider.spk.upstream.exception.UpstreamErrorCode;
import com.morningtider.spk.upstream.exception.UpstreamException;
import com.morningtider.spk.upstream.service.WorkflowNotificationService;
import com.morningtider.spk.upstream.service.impl.WorkflowSnapshots.EntrySnapshot;
import com.morningtider.spk.upstream.service.impl.WorkflowSnapshots.SourceSnapshot;
import jakarta.annotation.Resource;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.stream.Collectors;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * 消息投递与失败事件生成。事务边界由编排服务统一管理。
 */
@Component
class WorkflowMessages {

    @Resource
    private UpstreamWorkflowHttp http;

    @Resource
    private WorkflowNotificationService notifications;

    @Value("${platform.repository-base-url:}")
    private String publicBase;

    @Resource
    private ObjectMapper mapper;

    @Resource
    private WorkflowTransitions flowTransitions;

    @Resource
    private WorkflowSnapshots flowSnapshots;

    Slot notify(UpstreamWorkflowRunDo run,
        Step step,
        Map<String, Slot> nodes,
        Slot slot) {
        ObjectNode deliveries = mapper.createObjectNode();
        if (slot.outputs() != null &&
            slot.outputs().get("body") instanceof ObjectNode old) {
            deliveries.setAll(old);
        }
        List<Slot> inputs = step
            .after()
            .stream()
            .filter(id -> flowTransitions.matches(step, id, nodes))
            .map(nodes::get)
            .toList();
        String artifact = inputs
            .stream()
            .map(Slot::artifactId)
            .filter(Objects::nonNull)
            .findFirst()
            .orElse("");
        String state = inputs
            .stream()
            .map(Slot::state)
            .distinct()
            .collect(Collectors.joining(","));
        Step approval = flowSnapshots
            .readSteps(run.getStepsJson())
            .stream()
            .filter(before ->
                    step.conditions().get(before.id()) ==
                    Outcome.WAITING_APPROVAL)
            .findFirst()
            .orElse(null);
        String approver =
            approval == null
                ? null
                : flowSnapshots.approvalAssignee(approval,
                      flowSnapshots.workflowCreator(run));
        ObjectNode event = notificationEvent(run,
            approval == null ? step : approval,
            artifact,
            approval == null ? state : "WAITING_APPROVAL",
            inputs
                .stream()
                .map(Slot::message)
                .filter(Objects::nonNull)
                .findFirst()
                .orElse(null),
            approver);
        if (approval != null) event.put("state", state);
        Code firstFailure = null;
        List<Notification> items = step.settings().notifications();
        for (int index = 0; index < items.size(); index++) {
            Notification item = items.get(index);
            String resultKey = Integer.toString(index);
            if (deliveries.path(resultKey).asBoolean(false)) continue;
            Code result;
            try {
                result = notifications.sendWithResult(item,
                    event,
                    flowSnapshots.runId(run.getId(), step.id() + "/" + index));
            } catch (RuntimeException failure) {
                result = Code.DELIVERY_FAILED;
            }
            boolean sent = result == Code.ACCEPTED;
            deliveries.put(resultKey, sent);
            if (!sent && firstFailure == null) firstFailure = result;
        }
        boolean accepted = firstFailure == null;
        return slot.invocation(accepted ? "SUCCEEDED" : "FAILED",
            accepted
                ? "通知渠道已受理消息。"
                : "通知发送失败。" + firstFailure.getMessage(),
            List.of(),
            Map.of("status",
                IntNode.valueOf(accepted ? 200 : 502),
                "body",
                deliveries));
    }

    ObjectNode notificationEvent(UpstreamWorkflowRunDo run,
        Step step,
        String artifact,
        String state,
        String message,
        String approver) {
        SourceSnapshot snapshot = flowSnapshots.source(run);
        EntrySnapshot entry = snapshot.entry();
        boolean approval = "WAITING_APPROVAL".equals(state);
        String url =
            (publicBase == null || publicBase.isBlank()
                ? ""
                : publicBase.replaceFirst("/$", "")) +
            "/?project=" +
            run.getProjectId() +
            "&run=" +
            run.getId() +
            "&node=" +
            step.id() +
            (approval && approver != null && !approver.isBlank()
                ? "&approval=1"
                : "") +
            "#admin";
        String status = switch (state) {
            case "WAITING_APPROVAL" -> "待人工审批";
            case "FAILED" -> "执行失败";
            case "SUCCEEDED" -> "执行成功";
            default -> state;
        };
        return mapper
            .createObjectNode()
            .put("project", flowSnapshots.project(run.getProjectId()).name())
            .put("runId", run.getId())
            .put("version", snapshot.candidate().ref())
            .put("artifact", artifact)
            .put("node",
                step.name() == null || step.name().isBlank()
                    ? step.kind().name()
                    : step.name())
            .put("state", state)
            .put("eventType", state)
            .put("status", status)
            .put("url", url)
            .put("message", message)
            .put("approver", approver)
            .put("entry", entry == null ? null : entry.name())
            .put("trigger", entry == null ? null : entry.trigger())
            .put("time", Instant.now().toString());
    }

    Slot send(UpstreamWorkflowRunDo run,
        Step step,
        Map<String, Slot> nodes,
        Slot slot) {
        UpstreamWorkflowActionDto action = step.action();
        JsonNode body = action.body();
        if (action.input() != null) {
            body = flowSnapshots
                .outputs(nodes.get(action.input().stepId()))
                .get(action.input().output());
            if (body == null) throw new UpstreamException(UpstreamErrorCode.WORKFLOW_HTTP_INVALID);
        }
        Response response = http.send(action,
            body,
            flowSnapshots.runId(run.getId(), step.id()));
        boolean accepted = response.status() >= 200 && response.status() < 300;
        return slot.invocation(accepted ? "SUCCEEDED" : "FAILED",
            (accepted ? "外部服务已响应" : "外部服务返回错误") +
                " · HTTP " +
                response.status(),
            List.of(),
            response.outputs());
    }
}
