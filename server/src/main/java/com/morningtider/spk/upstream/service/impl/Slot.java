package com.morningtider.spk.upstream.service.impl;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.BooleanNode;
import com.fasterxml.jackson.databind.node.TextNode;
import com.morningtider.spk.upstream.dto.UpstreamWorkflowDto.ApprovalDecision;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * 流水线的单个节点快照。保留历史 JSON 字段和执行次数，补试不重放其他节点。
 */
record Slot(String state,
    String artifactId,
    String buildId,
    String message,
    int attempts,
    long readyAt,
    Long completedAt,
    List<String> log,
    Boolean decision,
    Map<String, JsonNode> outputs,
    List<String> children,
    List<String> incoming) {
    Slot(String state,
        String artifactId,
        String buildId,
        String message,
        int attempts,
        long readyAt,
        Long completedAt,
        List<String> log,
        Boolean decision,
        Map<String, JsonNode> outputs,
        List<String> children) {
        this(state,
            artifactId,
            buildId,
            message,
            attempts,
            readyAt,
            completedAt,
            log,
            decision,
            outputs,
            children,
            null);
    }

    Slot withIncoming(List<String> sources) {
        return new Slot(state,
            artifactId,
            buildId,
            message,
            attempts,
            readyAt,
            completedAt,
            log,
            decision,
            outputs,
            children,
            sources);
    }

    boolean terminal() {
        return succeeded() || "FAILED".equals(state) || "SKIPPED".equals(state);
    }

    boolean succeeded() {
        return "SUCCEEDED".equals(state);
    }

    Slot begin() {
        List<String> events = log;
        if ("PENDING".equals(state)) {
            events = new ArrayList<>(log.subList(Math.max(0, log.size() - 49), log.size()));
            events.add(Instant.now() + " 节点开始执行 · 第 " + (attempts + 1) + " 次");
        }
        return new Slot(state,
            artifactId,
            buildId,
            message,
            "PENDING".equals(state) ? attempts + 1 : attempts,
            readyAt,
            completedAt,
            events,
            decision,
            outputs,
            children);
    }

    Slot requeue() {
        return requeue(false);
    }

    Slot requeue(boolean preserveOutputs) {
        return new Slot("PENDING",
            artifactId,
            buildId,
            null,
            attempts,
            0,
            null,
            log,
            null,
            preserveOutputs ? outputs : null,
            children);
    }

    Slot retryTransfer(String message, int delaySeconds) {
        Slot pending = result("PENDING",
            null,
            null,
            message + "，" + delaySeconds + " 秒后自动重试。");
        return new Slot(pending.state(),
            null,
            null,
            pending.message(),
            attempts,
            System.currentTimeMillis() +
                Duration.ofSeconds(delaySeconds).toMillis(),
            null,
            pending.log(),
            null,
            null,
            null);
    }

    Slot result(String status, String artifact, String build, String detail) {
        long now = System.currentTimeMillis();
        List<String> entries = log;
        if (!status.equals(state) || !Objects.equals(detail, message)) {
            entries = new ArrayList<>(log.subList(Math.max(0, log.size() - 49), log.size()));
            entries.add(Instant.ofEpochMilli(now) +
                    " " +
                    (detail == null ? status : detail));
        }
        return new Slot(status,
            artifact,
            build,
            detail,
            attempts,
            "WAITING".equals(status)
                ? now + Duration.ofSeconds(20).toMillis()
                : 0,
            "SUCCEEDED".equals(status) ||
                "FAILED".equals(status) ||
                "SKIPPED".equals(status)
                ? now
                : null,
            entries,
            null,
            "SUCCEEDED".equals(status) && artifact != null
                ? Map.of("artifactId", TextNode.valueOf(artifact))
                : null,
            null);
    }

    Slot evaluated(boolean matched) {
        Slot result = result("SUCCEEDED",
            null,
            null,
            matched ? "条件成立。" : "条件不成立。");
        return new Slot(result.state(),
            null,
            null,
            result.message(),
            attempts,
            0,
            result.completedAt(),
            result.log(),
            matched,
            null,
            null);
    }

    Slot waitForReview() {
        return waitForReview(null, "等待管理员审批。", Long.MAX_VALUE);
    }

    Slot waitForReview(String artifact, String detail, long readyAt) {
        Slot waiting = result("WAITING", artifact, null, detail);
        return new Slot(waiting.state(),
            artifact,
            null,
            waiting.message(),
            attempts,
            readyAt,
            null,
            waiting.log(),
            null,
            outputs,
            null);
    }

    Slot review(ApprovalDecision decision, String actor) {
        String detail =
            (decision.approved() ? "审批通过" : "审批拒绝") + " · " + actor;
        String note = decision.note() == null ? "" : decision.note().strip();
        Slot result = result("SUCCEEDED", artifactId, null, detail);
        Map<String, JsonNode> evidence = new LinkedHashMap<>();
        evidence.put("approved", BooleanNode.valueOf(decision.approved()));
        evidence.put("note", TextNode.valueOf(note));
        evidence.put("reviewer", TextNode.valueOf(actor));
        if (outputs != null && outputs.containsKey("artifactIds")) evidence.put("artifactIds",
            outputs.get("artifactIds"));
        if (artifactId != null && Boolean.TRUE.equals(decision.approved())) {
            evidence.put("artifactId", TextNode.valueOf(artifactId));
        }
        return new Slot(result.state(),
            artifactId,
            null,
            result.message(),
            attempts,
            0,
            result.completedAt(),
            result.log(),
            decision.approved(),
            Map.copyOf(evidence),
            null);
    }

    Slot invocation(String status,
        String message,
        List<String> children,
        Map<String, JsonNode> values) {
        Slot result = result(status, null, null, message);
        return new Slot(status,
            null,
            null,
            message,
            attempts,
            "WAITING".equals(status) ? System.currentTimeMillis() + 3_000 : 0,
            result.completedAt(),
            result.log(),
            null,
            values,
            List.copyOf(children));
    }
}
