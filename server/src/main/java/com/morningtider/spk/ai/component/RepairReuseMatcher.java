package com.morningtider.spk.ai.component;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.morningtider.spk.ai.dto.AiReusableRepairDto;
import com.morningtider.spk.ai.mapper.AiRecipeRepairMapper;
import com.morningtider.spk.build.dto.BuildAttemptLogDetailDto;
import com.morningtider.spk.build.dto.BuildAttemptLogDetailDto.ImageEvidence;
import com.morningtider.spk.build.dto.BuildAttemptLogDto;
import com.morningtider.spk.build.entity.BuildTaskDo;
import com.morningtider.spk.build.mapper.BuildTaskMapper;
import com.morningtider.spk.build.support.BuildAttemptLogCodec;
import com.morningtider.spk.common.util.SensitiveText;
import jakarta.annotation.Resource;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.springframework.stereotype.Component;

/**
 * 只在本机比较最后一次失败的阶段输出和执行镜像。日志与凭据均不进入建议。
 */
@Component
public class RepairReuseMatcher {

    private static final Set<String> FIELDS = Set.of("template",
        "workDirectory",
        "artifactPath",
        "packageInfo",
        "serviceScript");

    @Resource
    private BuildTaskMapper tasks;

    @Resource
    private AiRecipeRepairMapper repairs;

    @Resource
    private BuildAttemptLogCodec codec;

    @Resource
    private ObjectMapper json;

    /**
     * 先查固定输入相同的已审批原始记录，再逐条复核错误和有效证据。
     *
     * @param project 当前项目
     * @param taskId 失败任务
     * @return 不包含日志正文的候选列表
     */
    public List<AiReusableRepairDto> match(String project, String taskId) {
        BuildTaskDo task = tasks.findSnapshot(taskId);
        if (task == null ||
            !project.equals(task.getProjectId()) ||
            !"FAILED".equals(task.getState()) ||
            task.isReplay() ||
            task.getFailureStage() == null ||
            !task.getCommitSha().matches("[0-9a-f]{40}") ||
            !task
                .getImage()
                .matches("(?:[a-zA-Z0-9./:_-]+@)?sha256:[0-9a-f]{64}")) return List.of();
        Failure failure = failure(taskId, task.getFailureStage());
        if (failure == null) return List.of();
        return repairs
            .candidates(project, taskId)
            .stream()
            .filter(this::approved)
            .filter(row ->
                failure.equals(failure(row.failedTask(), row.stage())))
            .toList();
    }

    private boolean approved(AiReusableRepairDto row) {
        if (row.digest() == null ||
            !row.digest().matches("[0-9a-f]{64}") ||
            row.approvedBy() == null ||
            row.approvedBy().isBlank() ||
            SensitiveText.containsCredentials(row.changes())) return false;
        try {
            JsonNode changes = json.readTree(row.changes());
            return (changes.isObject() &&
                !changes.isEmpty() &&
                changes
                    .properties()
                    .stream()
                    .allMatch(field ->
                            FIELDS.contains(field.getKey()) &&
                            field.getValue().path("after").isTextual() &&
                            field.getValue().has("before")));
        } catch (JsonProcessingException invalid) {
            return false;
        }
    }

    private Failure failure(String task, String stage) {
        BuildAttemptLogDto log = tasks.failurePreview(task, stage, null);
        if (log == null || log.output() == null) return null;
        BuildAttemptLogDetailDto detail = codec.decode(log);
        String error = detail.phaseOutputs().get(stage);
        if (error == null ||
            error.isBlank() ||
            SensitiveText.containsCredentials(error)) return null;
        return new Failure(error, detail.phaseImages());
    }

    private record Failure(String error, Map<String, ImageEvidence> images) {}
}
